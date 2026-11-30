package com.kamiclip.kaminarich

import android.content.Context
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.VideoStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.math.max

/**
 * YouTube extraction via NewPipeExtractor v0.27.x.
 *
 * YouTube serves video-only DASH streams now, so video + audio are downloaded
 * separately and muxed. Stream choice is size-aware: a 10 minute 1080p60 stream
 * is ~500 MB, which looks "stuck" on a phone, so big picks step down a height.
 */
object YouTubeExtractor {

    private const val UA =
        "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

    /**
     * Hard ceiling for the requested height. If the exact height is missing the
     * next one DOWN is used, and the log says so; nothing is skipped silently.
     */
    private const val MAX_HEIGHT = 1080

    private val http = object : Downloader() {
        override fun execute(request: Request): Response {
            val conn = URL(request.url()).openConnection() as HttpURLConnection
            conn.connectTimeout = 20000
            conn.readTimeout = 60000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", UA)
            request.headers().forEach { (k, v) -> conn.setRequestProperty(k, v.joinToString(", ")) }
            if (request.httpMethod() == "POST") {
                conn.requestMethod = "POST"
                conn.doOutput = true
                request.dataToSend()?.let { data -> conn.outputStream.use { it.write(data) } }
            }
            val code = conn.responseCode
            val body = try {
                conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            } catch (e: Exception) {
                try {
                    conn.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
                } catch (e2: Exception) {
                    ""
                }
            }
            if (code == 429 || (code == 403 && body.contains("captcha", true))) {
                throw ReCaptchaException("reCaptcha Challenge Received", request.url())
            }
            return Response(code, conn.responseMessage, conn.headerFields, body, conn.url.toString())
        }
    }

    private var initialized = false

    private fun init() {
        if (initialized) return
        NewPipe.init(http, Localization.fromLocale(Locale.forLanguageTag("id")))
        initialized = true
    }

    data class Result(
        val source: VideoSource?,
        val transcript: String,
        val error: String?
    )

    suspend fun fetch(
        ctx: Context,
        url: String,
        requestedHeight: Int,
        onLog: (String) -> Unit,
        onProgress: (Int, String) -> Unit
    ): Result = withContext(Dispatchers.IO) {
        try {
            init()
            onLog(Lang.s(R.string.log_yt_info))
            val info = StreamInfo.getInfo(ServiceList.YouTube, url)
            val title = info.name
            val duration = info.duration.toDouble()
            onLog(Lang.s(R.string.log_yt_title, title, VttParser.fmtT(duration)))

            val transcript = buildTranscript(info, onLog)

            val video = pickVideo(
                info.videoStreams, info.videoOnlyStreams, duration, requestedHeight, onLog
            ) ?: return@withContext Result(null, transcript, noStreamMessage(info))

            val audio = if (video.isVideoOnly) pickAudio(info.audioStreams) else null
            onLog(
                Lang.s(
                    R.string.log_yt_streams,
                    video.getResolution(),
                    video.getFormat()?.suffix ?: "",
                    if (audio != null) Lang.s(R.string.log_yt_audio, audio.getAverageBitrate())
                    else Lang.s(R.string.log_yt_audio_builtin)
                )
            )

            val dir = ctx.getExternalFilesDir(null) ?: ctx.filesDir
            val safeTitle = title.replace(Regex("[^A-Za-z0-9._-]"), "_").take(60)
                .ifBlank { "video_${System.currentTimeMillis() / 1000}" }
            val vidFile = File(dir, "${safeTitle}_v.mp4")
            val audioFile = File(dir, "${safeTitle}_a.m4a")
            val mergedFile = File(dir, "$safeTitle.mp4")

            onLog(Lang.s(R.string.log_yt_download, video.getResolution()))
            val audioUrl = audio?.content
            if (audioUrl != null) {
                // Video and audio are independent files: fetch both at once.
                onLog(Lang.s(R.string.log_yt_parallel))
                coroutineScope {
                    val vJob = async(Dispatchers.IO) {
                        download(
                            video.content!!, vidFile, "Video", onLog,
                            onProgress = { p -> onProgress(p, Lang.s(R.string.stage_downloading)) }
                        )
                    }
                    val aJob = async(Dispatchers.IO) {
                        download(audioUrl, audioFile, "Audio", onLog) { }
                    }
                    vJob.await()
                    aJob.await()
                }
            } else {
                download(
                    video.content!!, vidFile, "Video", onLog,
                    onProgress = { p -> onProgress(p, Lang.s(R.string.stage_downloading)) }
                )
            }

            if (audio != null && audioFile.exists() && audioFile.length() > 0) {
                onLog(Lang.s(R.string.log_yt_mux))
                onProgress(99, Lang.s(R.string.stage_muxing))
                val merged = mux(vidFile, audioFile, mergedFile, onLog)
                if (merged != null) {
                    vidFile.delete()
                    audioFile.delete()
                    onProgress(100, Lang.s(R.string.stage_ready))
                    return@withContext Result(
                        VideoSource(merged.absolutePath, title, duration), transcript, null
                    )
                }
                onLog(Lang.s(R.string.log_yt_mux_failed))
                audioFile.delete()
            }

            onProgress(100, Lang.s(R.string.stage_ready))
            Result(VideoSource(vidFile.absolutePath, title, duration), transcript, null)
        } catch (e: Throwable) {
            Result(null, "", describe(e))
        }
    }

    /**
     * Transcript only, no video download. The editor uses this to attach a
     * YouTube video's subtitles to a video already in the media bin.
     */
    suspend fun fetchTranscript(
        url: String,
        onLog: (String) -> Unit
    ): String = withContext(Dispatchers.IO) {
        try {
            init()
            val info = StreamInfo.getInfo(ServiceList.YouTube, url)
            buildTranscript(info, onLog)
        } catch (e: Throwable) {
            onLog(describe(e))
            ""
        }
    }

    private fun mux(video: File, audio: File, out: File, onLog: (String) -> Unit): File? {
        if (out.exists()) out.delete()
        // Copy the AAC track when possible: no re-encode, so it is quick even for long clips.
        var session = FFmpegKit.execute(
            "-y -i \"${video.absolutePath}\" -i \"${audio.absolutePath}\" " +
                    "-c:v copy -c:a copy -shortest -movflags +faststart \"${out.absolutePath}\""
        )
        if (ReturnCode.isSuccess(session.returnCode) && out.length() > 0) return out
        onLog(Lang.s(R.string.log_yt_audio_retry))
        if (out.exists()) out.delete()
        session = FFmpegKit.execute(
            "-y -i \"${video.absolutePath}\" -i \"${audio.absolutePath}\" " +
                    "-c:v copy -c:a aac -b:a 128k -shortest -movflags +faststart \"${out.absolutePath}\""
        )
        if (ReturnCode.isSuccess(session.returnCode) && out.length() > 0) return out
        onLog(Lang.s(R.string.log_yt_ffmpeg, session.failStackTrace?.take(300) ?: session.returnCode.toString()))
        return null
    }

    private fun noStreamMessage(info: StreamInfo): String {
        val counts = Lang.s(
            R.string.err_yt_no_stream_counts,
            info.videoStreams.size, info.videoOnlyStreams.size, info.audioStreams.size
        )
        val hint = if (info.videoOnlyStreams.isEmpty() && info.audioStreams.isEmpty()) {
            " " + Lang.s(R.string.err_yt_no_stream_hint)
        } else {
            ""
        }
        return Lang.s(R.string.err_yt_no_stream) + " " + counts + hint
    }

    private fun describe(e: Throwable): String {
        val chain = mutableListOf<String>()
        var cur: Throwable? = e
        var guard = 0
        while (cur != null && guard < 5) {
            val msg = cur.message?.take(220) ?: cur.javaClass.simpleName
            chain.add(msg)
            cur = cur.cause
            guard++
        }
        return Lang.s(R.string.err_yt_extract, chain.joinToString(" <- "))
    }

    private fun buildTranscript(info: StreamInfo, onLog: (String) -> Unit): String {
        val subs = info.subtitles
        if (subs.isEmpty()) {
            onLog(Lang.s(R.string.log_yt_no_subs))
            return ""
        }
        val ordered = subs.sortedBy { s ->
            when {
                s.languageTag.startsWith("id") -> 0
                s.languageTag.startsWith("en") -> 1
                s.isAutoGenerated -> 3
                else -> 2
            }
        }
        for (s in ordered.take(5)) {
            val subUrl = s.content ?: continue
            try {
                val raw = VttParser.readUrlText(subUrl)
                if (raw.isBlank()) continue
                val parsed = VttParser.parse(raw)
                if (parsed.isNotBlank()) {
                    onLog(
                        Lang.s(
                            R.string.log_yt_transcript,
                            s.languageTag,
                            if (s.isAutoGenerated) Lang.s(R.string.log_yt_auto) else "",
                            parsed.length
                        )
                    )
                    return parsed
                }
            } catch (_: Exception) {
            }
        }
        onLog(Lang.s(R.string.log_yt_subs_failed))
        return ""
    }

    /**
     * Picks the stream the user asked for.
     *
     * The requested height is a rule, not a suggestion: take exactly that height
     * when YouTube offers it. If it does not, step DOWN once and say so in the
     * log. Nothing is skipped silently and no size guess overrides the choice.
     */
    private fun pickVideo(
        progressive: List<VideoStream>,
        videoOnly: List<VideoStream>,
        duration: Double,
        requestedHeight: Int,
        onLog: (String) -> Unit
    ): VideoStream? {
        val all = (progressive + videoOnly).filter { it.content != null }
        if (all.isEmpty()) return null
        val mp4 = all.filter { it.getFormat()?.suffix == "mp4" }
        val pool = if (mp4.isNotEmpty()) mp4 else all

        val target = requestedHeight.coerceIn(240, MAX_HEIGHT)
        // Lowest bitrate per height: avoids the 60 fps variant of the same size.
        val cheapestPerHeight = pool
            .filter { it.getHeight() > 0 }
            .groupBy { it.getHeight() }
            .mapValues { (_, list) -> list.minByOrNull { bitrateOf(it) }!! }

        val exact = cheapestPerHeight[target]
        if (exact != null) {
            val est = estimateBytes(exact, duration)
            onLog(
                "Resolusi ${exact.getResolution()} sesuai pilihan (${target}p), " +
                        "${bitrateOf(exact) / 1000} kbps, ~${mb(est)}"
            )
            return exact
        }

        // Only the closest lower height: one clear step down, logged.
        val lower = cheapestPerHeight.keys.filter { it < target }.maxOrNull()
        if (lower != null) {
            val stream = cheapestPerHeight[lower]!!
            onLog(
                "YouTube tidak menyediakan ${target}p untuk video ini. Turun ke " +
                        "${stream.getResolution()}, ${bitrateOf(stream) / 1000} kbps"
            )
            return stream
        }

        val smallest = cheapestPerHeight.minByOrNull { it.key }?.value
        if (smallest != null) {
            onLog(Lang.s(R.string.log_yt_smallest, target, smallest.getResolution()))
            return smallest
        }
        onLog(Lang.s(R.string.log_yt_unknown_height))
        return pool.minByOrNull { bitrateOf(it) }
    }

    private fun bitrateOf(s: VideoStream): Int = if (s.getBitrate() > 0) s.getBitrate() else 1_500_000

    private fun estimateBytes(s: VideoStream, duration: Double): Long {
        val secs = if (duration > 0) duration else 60.0
        return (bitrateOf(s) * secs / 8).toLong()
    }

    private fun pickAudio(streams: List<AudioStream>): AudioStream? {
        val m4a = streams.filter { it.getFormat()?.suffix == "m4a" && it.content != null }
        return m4a.maxByOrNull { it.getAverageBitrate() }
            ?: streams.filter { it.content != null }.maxByOrNull { it.getAverageBitrate() }
    }

    private fun mb(bytes: Long): String =
        if (bytes < 1048576L) String.format(Locale.US, "%.0f KB", bytes / 1024.0)
        else String.format(Locale.US, "%.1f MB", bytes / 1048576.0)

    /**
     * Blocking download. Stops at Content-Length so a keep-alive socket cannot
     * leave the loop waiting, and reports progress at most every 200 ms.
     */
    private fun download(
        url: String,
        dest: File,
        label: String,
        onLog: (String) -> Unit,
        onProgress: (Int) -> Unit
    ) {
        val tmp = File(dest.absolutePath + ".part")
        if (tmp.exists()) tmp.delete()
        if (dest.exists()) dest.delete()

        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 20000
        conn.readTimeout = 30000
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("User-Agent", UA)
        conn.setRequestProperty("Accept-Encoding", "identity")

        val code = conn.responseCode
        if (code !in 200..299) {
            conn.disconnect()
            throw RuntimeException(Lang.s(R.string.err_download_http, label, code))
        }
        val total = conn.contentLengthLong
        if (total > 0) onLog(Lang.s(R.string.log_yt_size, label, mb(total)))

        var done = 0L
        var lastEmit = 0L
        var lastLogPct = -10
        val start = System.currentTimeMillis()

        conn.inputStream.use { input ->
            FileOutputStream(tmp).use { out ->
                val buf = ByteArray(1 shl 16)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    if (n == 0) continue
                    out.write(buf, 0, n)
                    done += n
                    if (total > 0 && done >= total) break

                    val now = System.currentTimeMillis()
                    if (now - lastEmit < 200) continue
                    lastEmit = now
                    val pct = if (total > 0) ((done * 100) / total).toInt().coerceIn(0, 99) else -1
                    onProgress(pct)
                    if (pct >= 0 && pct >= lastLogPct + 10) {
                        lastLogPct = pct
                        val kbps = done / 1024.0 / max(1.0, (now - start) / 1000.0)
                        onLog(
                            Lang.s(
                                R.string.log_yt_progress,
                                label, pct, mb(done), mb(total), "%.0f".format(kbps)
                            )
                        )
                    }
                }
            }
        }
        conn.disconnect()

        if (tmp.length() == 0L) {
            tmp.delete()
            throw RuntimeException(Lang.s(R.string.err_download_empty))
        }
        if (!tmp.renameTo(dest)) {
            tmp.copyTo(dest, overwrite = true)
            tmp.delete()
        }
        val secs = (System.currentTimeMillis() - start) / 1000.0
        onLog(Lang.s(R.string.log_yt_done, label, mb(dest.length()), "%.0f".format(secs)))
    }
}
