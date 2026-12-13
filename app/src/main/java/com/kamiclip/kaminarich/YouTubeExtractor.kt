package com.kamiclip.kaminarich

import android.content.Context
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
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
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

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

    /** Extraction rounds: each round gets fresh googlevideo URLs and resumes .part files. */
    private const val MAX_ROUNDS = 3

    /** Retries for one Range chunk on the same URL before asking for a fresh URL. */
    private const val MAX_CHUNK_TRIES = 5

    /**
     * Range chunk size. One long googlevideo connection gets throttled to a
     * crawl (seen live: 8-89 KB/s, then the host stops resolving mid-file),
     * so the file is pulled in bounded Range chunks like yt-dlp/IDM do; every
     * chunk is a fresh connection that can resume from the last byte.
     */
    private const val CHUNK_BYTES = 8L * 1024 * 1024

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

    /** Download broke mid-stream; [freshUrl] means re-extract for a new googlevideo URL. */
    private class DownloadFailed(message: String, val freshUrl: Boolean) : Exception(message)

    suspend fun fetch(
        ctx: Context,
        url: String,
        requestedHeight: Int,
        onLog: (String) -> Unit,
        onProgress: (Int, String) -> Unit
    ): Result = withContext(Dispatchers.IO) {
        var transcript = ""
        var lastError: Throwable? = null
        // Resume contract (like 1DM/IDM): partial .part files are kept on disk.
        // A broken round re-extracts for a FRESH googlevideo URL (the old host
        // may be expired or unresolvable, e.g. EAI_NODATA) and the download
        // continues from the last byte via Range requests, never from zero.
        for (round in 1..MAX_ROUNDS) {
            try {
                init()
                if (round == 1) onLog(Lang.s(R.string.log_yt_info))
                else onLog(Lang.s(R.string.log_yt_fresh_url, round, MAX_ROUNDS))
                val info = StreamInfo.getInfo(ServiceList.YouTube, url)
                val title = info.name
                val duration = info.duration.toDouble()
                if (round == 1) {
                    onLog(Lang.s(R.string.log_yt_title, title, VttParser.fmtT(duration)))
                    transcript = buildTranscript(info, onLog)
                }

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
                val videoKey = "v:${video.getResolution()}:${bitrateOf(video)}:${video.getFormat()?.suffix}"
                val audioUrl = audio?.content
                if (audioUrl != null) {
                    // Video and audio are independent files: fetch both at once.
                    // Both jobs are always awaited, so a failure in one never
                    // leaves the other writing its .part while a retry round
                    // resumes the same file.
                    onLog(Lang.s(R.string.log_yt_parallel))
                    val audioKey = "a:${audio.getAverageBitrate()}:${audio.getFormat()?.suffix}"
                    coroutineScope {
                        val vJob = async(Dispatchers.IO) {
                            runCatching {
                                download(
                                    video.content!!, vidFile, "Video", videoKey, onLog,
                                    onProgress = { p -> onProgress(p, Lang.s(R.string.stage_downloading)) }
                                )
                            }
                        }
                        val aJob = async(Dispatchers.IO) {
                            runCatching { download(audioUrl, audioFile, "Audio", audioKey, onLog) { } }
                        }
                        val vRes = vJob.await()
                        val aRes = aJob.await()
                        vRes.exceptionOrNull()?.let { throw it }
                        aRes.exceptionOrNull()?.let { throw it }
                    }
                } else {
                    download(
                        video.content!!, vidFile, "Video", videoKey, onLog,
                        onProgress = { p -> onProgress(p, Lang.s(R.string.stage_downloading)) }
                    )
                }

                if (audio != null && audioFile.exists() && audioFile.length() > 0) {
                    onLog(Lang.s(R.string.log_yt_mux))
                    onProgress(99, Lang.s(R.string.stage_muxing))
                    val merged = mux(vidFile, audioFile, mergedFile, onLog)
                    if (merged != null) {
                        vidFile.delete(); File(vidFile.absolutePath + ".meta").delete()
                        audioFile.delete(); File(audioFile.absolutePath + ".meta").delete()
                        onProgress(100, Lang.s(R.string.stage_ready))
                        return@withContext Result(
                            VideoSource(merged.absolutePath, title, duration), transcript, null
                        )
                    }
                    onLog(Lang.s(R.string.log_yt_mux_failed))
                    audioFile.delete(); File(audioFile.absolutePath + ".meta").delete()
                }

                onProgress(100, Lang.s(R.string.stage_ready))
                return@withContext Result(VideoSource(vidFile.absolutePath, title, duration), transcript, null)
            } catch (e: Throwable) {
                lastError = e
                val retryable = (e is DownloadFailed && e.freshUrl) || isNetworkError(e)
                if (!retryable || round == MAX_ROUNDS) break
                onLog(Lang.s(R.string.log_yt_round_retry, describeShort(e)))
                delay(2000L * round)
            }
        }
        val e = lastError ?: RuntimeException("unknown")
        // A broken download is not an extraction failure; say what happened
        // and that the partial file is kept for resume.
        if (e is DownloadFailed) Result(null, transcript, e.message)
        else Result(null, transcript, describe(e))
    }

    private fun isNetworkError(e: Throwable): Boolean {
        var cur: Throwable? = e
        var guard = 0
        while (cur != null && guard < 6) {
            if (cur is IOException) return true
            cur = cur.cause; guard++
        }
        return false
    }

    private fun describeShort(e: Throwable): String {
        var cur: Throwable? = e
        var guard = 0
        while (cur?.cause != null && guard < 5) { cur = cur.cause; guard++ }
        return (cur?.message ?: e.message ?: e.javaClass.simpleName).take(160)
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
     * Resumable chunked download, IDM-style.
     *
     * Bytes land in `<dest>.part` and are NEVER thrown away on failure: the
     * next attempt (same URL, fresh URL after re-extraction, or the next app
     * run) sends `Range: bytes=<partSize>-...` and appends. A sidecar
     * `<dest>.part.meta` records which stream the partial belongs to and its
     * total size; a partial from a different stream/size is discarded rather
     * than resumed into a corrupt file. A completed `<dest>` with matching
     * meta is reused as-is.
     */
    private fun download(
        url: String,
        dest: File,
        label: String,
        streamKey: String,
        onLog: (String) -> Unit,
        onProgress: (Int) -> Unit
    ) {
        val tmp = File(dest.absolutePath + ".part")
        val tmpMeta = File(dest.absolutePath + ".part.meta")
        val destMeta = File(dest.absolutePath + ".meta")

        fun readMeta(f: File): Pair<String, Long>? {
            if (!f.exists()) return null
            val lines = try { f.readLines() } catch (_: Exception) { return null }
            if (lines.isEmpty()) return null
            return lines[0] to (lines.getOrNull(1)?.toLongOrNull() ?: -1L)
        }
        fun writeMeta(f: File, total: Long) {
            try { f.writeText("$streamKey\n$total\n") } catch (_: Exception) { }
        }

        // Already fully downloaded in an earlier round/run: reuse, do not refetch.
        val doneMeta = readMeta(destMeta)
        if (dest.exists() && dest.length() > 0 && doneMeta?.first == streamKey &&
            (doneMeta.second <= 0 || doneMeta.second == dest.length())
        ) {
            onLog(Lang.s(R.string.log_yt_already, label, mb(dest.length())))
            onProgress(99)
            return
        }
        if (dest.exists()) { dest.delete(); destMeta.delete() }

        var knownTotal = -1L
        val partMeta = readMeta(tmpMeta)
        if (tmp.exists() && tmp.length() > 0) {
            if (partMeta?.first == streamKey) {
                knownTotal = partMeta.second
            } else {
                // Partial belongs to another stream/quality: resuming it would corrupt.
                tmp.delete(); tmpMeta.delete()
            }
        }
        if (!tmp.exists()) writeMeta(tmpMeta, knownTotal)

        var offset = if (tmp.exists()) tmp.length() else 0L
        val resumedFrom = offset
        if (offset > 0) {
            val pct = if (knownTotal > 0) " (${offset * 100 / knownTotal}%)" else ""
            onLog(Lang.s(R.string.log_yt_resume, label, mb(offset), pct))
        }

        val start = System.currentTimeMillis()
        var lastEmit = 0L
        var lastLogPct = -10
        var loggedSize = false

        fun emitProgress() {
            val now = System.currentTimeMillis()
            if (now - lastEmit < 200) return
            lastEmit = now
            val pct = if (knownTotal > 0) ((offset * 100) / knownTotal).toInt().coerceIn(0, 99) else -1
            onProgress(pct)
            if (pct >= 0 && pct >= lastLogPct + 10) {
                lastLogPct = pct
                val kbps = (offset - resumedFrom) / 1024.0 / max(1.0, (now - start) / 1000.0)
                onLog(Lang.s(R.string.log_yt_progress, label, pct, mb(offset), mb(knownTotal), "%.0f".format(kbps)))
            }
        }

        fun fail(cause: String): Nothing {
            val where = if (knownTotal > 0) "${offset * 100 / knownTotal}% (${mb(offset)} / ${mb(knownTotal)})"
            else mb(offset)
            throw DownloadFailed(
                Lang.s(R.string.err_download_failed, label, where, cause), freshUrl = true
            )
        }

        while (knownTotal < 0 || offset < knownTotal) {
            val chunkEnd = if (knownTotal > 0) min(offset + CHUNK_BYTES - 1, knownTotal - 1)
            else offset + CHUNK_BYTES - 1
            var tries = 0
            var chunkDone = false
            while (!chunkDone) {
                tries++
                var conn: HttpURLConnection? = null
                try {
                    conn = URL(url).openConnection() as HttpURLConnection
                    conn.connectTimeout = 15000
                    conn.readTimeout = 30000
                    conn.instanceFollowRedirects = true
                    conn.setRequestProperty("User-Agent", UA)
                    conn.setRequestProperty("Accept-Encoding", "identity")
                    conn.setRequestProperty("Range", "bytes=$offset-$chunkEnd")
                    val code = conn.responseCode
                    when {
                        code == 206 -> {
                            val total = parseRangeTotal(conn.getHeaderField("Content-Range"))
                            if (total > 0) {
                                if (knownTotal > 0 && total != knownTotal) {
                                    // Fresh URL serves a different file than the partial:
                                    // restart this file cleanly instead of corrupting it.
                                    conn.disconnect()
                                    tmp.delete(); offset = 0; knownTotal = total
                                    writeMeta(tmpMeta, knownTotal)
                                    onLog(Lang.s(R.string.log_yt_restart_changed, label))
                                    chunkDone = true
                                    continue
                                }
                                if (knownTotal < 0) { knownTotal = total; writeMeta(tmpMeta, total) }
                            }
                            if (!loggedSize && knownTotal > 0) {
                                loggedSize = true
                                onLog(Lang.s(R.string.log_yt_size, label, mb(knownTotal)))
                            }
                            val before = offset
                            conn.inputStream.use { input ->
                                FileOutputStream(tmp, true).use { out ->
                                    val buf = ByteArray(1 shl 16)
                                    while (true) {
                                        val n = input.read(buf)
                                        if (n < 0) break
                                        if (n == 0) continue
                                        out.write(buf, 0, n)
                                        offset += n
                                        emitProgress()
                                        if (knownTotal > 0 && offset >= knownTotal) break
                                    }
                                }
                            }
                            if (offset == before && (knownTotal < 0 || offset < knownTotal)) {
                                throw IOException("server closed chunk with no data")
                            }
                            // Short chunk (server closed early) is fine: the outer
                            // loop requests the next Range from the new offset.
                            chunkDone = true
                        }
                        code == 200 -> {
                            // Server ignored Range. Only safe to take the whole body
                            // from byte zero; discard any partial and stream it all.
                            if (offset > 0) { tmp.delete(); offset = 0 }
                            val total = conn.contentLengthLong
                            if (total > 0) { knownTotal = total; writeMeta(tmpMeta, total) }
                            if (!loggedSize && knownTotal > 0) {
                                loggedSize = true
                                onLog(Lang.s(R.string.log_yt_size, label, mb(knownTotal)))
                            }
                            conn.inputStream.use { input ->
                                FileOutputStream(tmp, false).use { out ->
                                    val buf = ByteArray(1 shl 16)
                                    while (true) {
                                        val n = input.read(buf)
                                        if (n < 0) break
                                        if (n == 0) continue
                                        out.write(buf, 0, n)
                                        offset += n
                                        emitProgress()
                                        if (knownTotal > 0 && offset >= knownTotal) break
                                    }
                                }
                            }
                            chunkDone = true
                            if (knownTotal < 0) knownTotal = offset
                        }
                        code == 416 -> {
                            val total = parseRangeTotal(conn.getHeaderField("Content-Range"))
                            if (total > 0 && offset >= total) {
                                knownTotal = total
                                chunkDone = true
                            } else if (total > 0 && offset > total) {
                                tmp.delete(); offset = 0; knownTotal = total
                                writeMeta(tmpMeta, total)
                                chunkDone = true
                            } else {
                                throw IOException("HTTP 416 at $offset")
                            }
                        }
                        code == 403 || code == 410 || code == 429 || code >= 500 -> {
                            throw IOException("HTTP $code")
                        }
                        else -> fail(Lang.s(R.string.err_download_http, label, code))
                    }
                } catch (e: DownloadFailed) {
                    throw e
                } catch (e: Exception) {
                    // DNS failure (EAI_NODATA), reset, timeout, expired URL, ...
                    // Retry this chunk from the same byte; the .part file keeps
                    // every byte already received.
                    if (tries >= MAX_CHUNK_TRIES) {
                        fail(describeShort(e))
                    }
                    val where = if (knownTotal > 0) "${offset * 100 / knownTotal}%" else mb(offset)
                    onLog(Lang.s(R.string.log_yt_chunk_retry, label, where, tries, MAX_CHUNK_TRIES))
                    Thread.sleep(1000L * tries)
                } finally {
                    try { conn?.disconnect() } catch (_: Exception) { }
                }
            }
        }

        if (offset == 0L || tmp.length() == 0L) {
            fail(Lang.s(R.string.err_download_empty))
        }
        if (knownTotal > 0 && offset != knownTotal) {
            fail("incomplete $offset/$knownTotal")
        }
        if (!tmp.renameTo(dest)) {
            tmp.copyTo(dest, overwrite = true)
            tmp.delete()
        }
        tmpMeta.delete()
        writeMeta(destMeta, knownTotal)
        val secs = (System.currentTimeMillis() - start) / 1000.0
        onLog(Lang.s(R.string.log_yt_done, label, mb(dest.length()), "%.0f".format(secs)))
    }

    /** Total size from a Content-Range header ("bytes 0-99/1234" or "bytes */1234"). */
    private fun parseRangeTotal(header: String?): Long {
        if (header.isNullOrBlank()) return -1
        return header.substringAfter('/', "").trim().toLongOrNull() ?: -1
    }
}
