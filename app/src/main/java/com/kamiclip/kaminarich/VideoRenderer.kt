package com.kamiclip.kaminarich

import android.content.Context
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/** [combined] is the stitched video; [clips] are the individual files. */
/**
 * [combined] is the stitched video, [clips] the individual ones. Both carry the
 * real path plus a usable URI, so the UI never has to guess from a label.
 */
data class RenderResult(val combined: ClipFile, val clips: List<ClipFile>)

/**
 * Renders each clip as its own 9:16 file, then also stitches them into one
 * combined video. Both are deliverables: the user may publish clips one by one
 * or as a single long video.
 *
 * Layouts: blur (background blur), zoom (crop to fill), fit (letterbox).
 * Segments render in parallel: each ffmpeg-kit session is independent, so N
 * workers cut wall time roughly N times. Worker count is capped because every
 * libx264 encode holds its own frame buffers.
 */
object VideoRenderer {

    fun workDir(ctx: Context): File = Storage.workDir(ctx)
    fun outputDir(ctx: Context): File = Storage.outputDir(ctx)

    /** Output sizes. 480p is the small/fast option, 1080p the sharp one. */
    fun dims(size: String): Pair<Int, Int> = when (size) {
        "480" -> 480 to 854
        "1080" -> 1080 to 1920
        else -> 720 to 1280
    }

    private fun cores(): Int = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)

    /** Parallel workers: leave headroom for the UI and the decoder. */
    private fun workers(size: String): Int {
        val cap = when (size) {
            "480" -> 4
            "720" -> 3
            else -> 2
        }
        return (cores() / 2).coerceIn(1, cap)
    }

    /**
     * Renders one real frame through the same filter chain the final video uses,
     * so the layout preview shows the actual framing instead of a diagram.
     */
    fun previewFrame(
        ctx: Context,
        src: String,
        atTime: Double,
        layout: String,
        crop: String,
        size: String
    ): String? {
        val (fw, fh) = dims(size)
        val (w, h) = (fw / 2) to (fh / 2)
        val dir = File(workDir(ctx), "preview").apply { mkdirs() }
        // Cache key includes the source path so a new video never reuses an old frame.
        val tag = (src.hashCode() and 0x7fffffff).toString(36)
        val out = File(dir, "layout_${tag}_${layout}_${crop}_$size.jpg")
        if (out.exists() && out.length() > 0) return out.absolutePath
        val cmd = "-y -ss %.2f -i \"%s\" -frames:v 1 -filter_complex \"%s\" -map \"[v]\" -q:v 3 \"%s\""
            .format(atTime, src, filter(layout, crop, w, h), out.absolutePath)
        val s = FFmpegKit.execute(cmd)
        return if (ReturnCode.isSuccess(s.returnCode) && out.exists() && out.length() > 0) {
            out.absolutePath
        } else {
            out.delete()
            null
        }
    }

    private fun filter(layout: String, crop: String, w: Int, h: Int): String = when (layout) {
        "blur" -> "[0:v]split[a][b];" +
                "[a]scale=$w:$h:force_original_aspect_ratio=increase,crop=$w:$h,gblur=sigma=35[bg];" +
                "[b]scale=$w:$h:force_original_aspect_ratio=decrease[fg];" +
                "[bg][fg]overlay=(W-w)/2:(H-h)/2[v]"
        "zoom" -> {
            val x = when (crop) {
                "left" -> "0"
                "right" -> "(iw-ow)"
                else -> "(iw-ow)/2"
            }
            "[0:v]scale=$w:$h:force_original_aspect_ratio=increase," +
                    "crop=$w:$h:x='$x':y='(ih-oh)/2'[v]"
        }
        else -> "[0:v]scale=$w:$h:force_original_aspect_ratio=decrease," +
                "pad=$w:$h:(ow-iw)/2:(oh-ih)/2:black[v]"
    }

    /**
     * Renders every segment as its own file, stitches them into one video, then
     * publishes all of it to Download/kamiclip.
     *
     * Progress is measured, not guessed: the clip stage reports the average of
     * each segment's own ffmpeg media time, and the concat stage reports its own.
     */
    suspend fun render(
        ctx: Context,
        sourceFile: String,
        segments: List<ClipSegment>,
        layout: String,
        crop: String,
        size: String,
        onLog: (String) -> Unit,
        onProgress: (Int, String) -> Unit,
        autoCut: Boolean = false
    ): RenderResult = withContext(Dispatchers.IO) {
        val (w, h) = dims(size)
        val stamp = System.currentTimeMillis() / 1000
        val outDir = outputDir(ctx)
        val work = workDir(ctx)
        val valid = segments.filter { it.end - it.start > 0 }
        if (valid.isEmpty()) throw RuntimeException(Lang.s(R.string.err_no_segments))

        val n = workers(size)
        val threads = (cores() / n).coerceAtLeast(1)
        val total = valid.size
        val totalSeconds = valid.sumOf { it.end - it.start }
        onLog(Lang.s(R.string.log_render_start, total, "${w}x$h", n, threads))

        // Per-segment fractions, so one slow clip cannot freeze the bar.
        val fractions = DoubleArray(total)
        val done = AtomicInteger(0)
        var concatFile: File? = null

        // Clip stage owns 0-90 of the bar; concat owns the rest. Without the
        // split the bar would read 100 while stitching had not started yet.
        fun report() {
            val sum = synchronized(fractions) { fractions.sum() }
            val pct = (sum / total * 90.0).toInt().coerceIn(0, 90)
            val finished = done.get().coerceIn(1, total)
            onProgress(pct, Lang.s(R.string.stage_render_clip, finished, total))
        }

        try {
            val rendered = coroutineScope {
                val gate = Semaphore(n)
                valid.mapIndexed { i, seg ->
                    async(Dispatchers.IO) {
                        gate.withPermit {
                            val dur = seg.end - seg.start
                            val clip = File(outDir, "kamiclip_${stamp}_%02d.mp4".format(i + 1))
                            val vf = filter(layout, crop, w, h)
                            val cmd = "-y -ss ${seg.start} -i \"$sourceFile\" -t $dur " +
                                    "-filter_complex \"$vf\" -map \"[v]\" -map 0:a? " +
                                    "-c:v libx264 -preset veryfast -crf 20 -threads $threads " +
                                    "-c:a aac -b:a 128k -ar 44100 -ac 2 " +
                                    "-avoid_negative_ts make_zero -movflags +faststart \"${clip.absolutePath}\""
                            onLog(
                                Lang.s(
                                    R.string.log_segment,
                                    i + 1, total,
                                    VttParser.fmtT(seg.start), VttParser.fmtT(seg.end),
                                    seg.title
                                )
                            )
                            val session = FfmpegProgress.run(cmd, dur) { frac ->
                                synchronized(fractions) { fractions[i] = frac }
                                report()
                            }
                            if (!FfmpegProgress.ok(session) ||
                                !clip.exists() || clip.length() == 0L
                            ) {
                                clip.delete()
                                throw RuntimeException(
                                    Lang.s(R.string.err_segment_failed, i + 1, session.returnCode?.value ?: -1)
                                )
                            }
                            synchronized(fractions) { fractions[i] = 1.0 }
                            val c = done.incrementAndGet()
                            report()
                            onLog(Lang.s(R.string.log_clip_done, i + 1, c, total))
                            clip
                        }
                    }
                }.awaitAll()
            }

            val cf = File(work, "concat_${System.currentTimeMillis()}.txt")
            concatFile = cf
            cf.writeText(rendered.joinToString("\n") { "file '${it.absolutePath}'" })
            onLog(Lang.s(R.string.log_concat, rendered.size))

            val combined = File(outDir, "kamiclip_${stamp}_gabungan.mp4")
            var session = FfmpegProgress.run(
                "-y -f concat -safe 0 -i \"${cf.absolutePath}\" -c copy " +
                        "-movflags +faststart \"${combined.absolutePath}\"",
                totalSeconds
            ) { frac -> onProgress((90 + frac * 9).toInt(), Lang.s(R.string.stage_concat, rendered.size)) }

            if (!FfmpegProgress.ok(session) ||
                !combined.exists() || combined.length() == 0L
            ) {
                onLog(Lang.s(R.string.log_concat_retry))
                if (combined.exists()) combined.delete()
                session = FfmpegProgress.run(
                    "-y -f concat -safe 0 -i \"${cf.absolutePath}\" " +
                            "-c:v libx264 -preset veryfast -crf 20 -c:a aac -b:a 128k " +
                            "-movflags +faststart \"${combined.absolutePath}\"",
                    totalSeconds
                ) { frac -> onProgress((90 + frac * 9).toInt(), Lang.s(R.string.stage_concat, rendered.size)) }
            }
            if (!FfmpegProgress.ok(session) ||
                !combined.exists() || combined.length() == 0L
            ) {
                throw RuntimeException(Lang.s(R.string.err_concat_failed, session.returnCode?.value ?: -1))
            }

            // Publish: direct mode already wrote into Download/kamiclip, staged
            // mode copies each file there through MediaStore.
            val published = rendered.map { f -> Storage.publish(ctx, f, f.name) }
            val combinedFile = Storage.publish(ctx, combined, combined.name)

            // Buang jeda is a real deliverable, not a label: every chosen clip
            // is re-cut at its measured pauses and stitched into one
            // pause-removed file that heads the result list.
            if (autoCut) {
                val silences = Timeline.detectSilences(sourceFile)
                val parts = valid.flatMap { AutoCutter.speechParts(it, silences) }
                val removed = (totalSeconds - parts.sumOf { it.end - it.start })
                    .coerceAtLeast(0.0)
                onLog(
                    Lang.s(
                        R.string.log_tanpa_jeda,
                        "kamiclip_${stamp}_tanpa_jeda.mp4", parts.size,
                        "%.0f".format(removed)
                    )
                )
                val partFiles = renderParts(
                    sourceFile, parts, layout, crop, w, h, threads, n, work,
                    stamp, onLog, onProgress
                )
                val tj = File(outDir, "kamiclip_${stamp}_tanpa_jeda.mp4")
                concatFiles(partFiles, tj, parts.sumOf { it.end - it.start }, onLog, onProgress)
                partFiles.forEach { it.delete() }
                val tjFile = Storage.publish(ctx, tj, tj.name)
                onProgress(100, Lang.s(R.string.stage_rendered, published.size))
                return@withContext RenderResult(
                    tjFile, listOf(tjFile, combinedFile) + published
                )
            }

            onProgress(100, Lang.s(R.string.stage_rendered, published.size))
            RenderResult(combinedFile, published)
        } finally {
            concatFile?.delete()
        }
    }
    /** Renders speech parts for the pause-removed file into the work dir. */
    private suspend fun renderParts(
        sourceFile: String,
        parts: List<ClipSegment>,
        layout: String,
        crop: String,
        w: Int,
        h: Int,
        threads: Int,
        workers: Int,
        work: File,
        stamp: Long,
        onLog: (String) -> Unit,
        onProgress: (Int, String) -> Unit
    ): List<File> = coroutineScope {
        val gate = Semaphore(workers)
        parts.mapIndexed { i, seg ->
            async(Dispatchers.IO) {
                gate.withPermit {
                    val dur = seg.end - seg.start
                    val out = File(work, "tj_${stamp}_%03d.mp4".format(i + 1))
                    val vf = filter(layout, crop, w, h)
                    val cmd = "-y -ss ${seg.start} -i \"$sourceFile\" -t $dur " +
                            "-filter_complex \"$vf\" -map \"[v]\" -map 0:a? " +
                            "-c:v libx264 -preset veryfast -crf 20 -threads $threads " +
                            "-c:a aac -b:a 128k -ar 44100 -ac 2 " +
                            "-avoid_negative_ts make_zero -movflags +faststart \"${out.absolutePath}\""
                    val session = FfmpegProgress.run(cmd, dur) { }
                    if (!FfmpegProgress.ok(session) || !out.exists() || out.length() == 0L) {
                        out.delete()
                        throw RuntimeException(
                            Lang.s(R.string.err_segment_failed, i + 1, session.returnCode?.value ?: -1)
                        )
                    }
                    out
                }
            }
        }.awaitAll()
    }

    /** Concatenates rendered parts, re-encoding once if stream copy fails. */
    private suspend fun concatFiles(
        files: List<File>,
        out: File,
        totalSeconds: Double,
        onLog: (String) -> Unit,
        onProgress: (Int, String) -> Unit
    ) {
        val list = File(out.parentFile, "concat_tj_${System.currentTimeMillis()}.txt")
        try {
            list.writeText(files.joinToString("\n") { "file '${it.absolutePath}'" })
            var session = FfmpegProgress.run(
                "-y -f concat -safe 0 -i \"${list.absolutePath}\" -c copy " +
                        "-movflags +faststart \"${out.absolutePath}\"",
                totalSeconds
            ) { frac -> onProgress((90 + frac * 9).toInt(), Lang.s(R.string.stage_concat, files.size)) }
            if (!FfmpegProgress.ok(session) || !out.exists() || out.length() == 0L) {
                onLog(Lang.s(R.string.log_concat_retry))
                if (out.exists()) out.delete()
                session = FfmpegProgress.run(
                    "-y -f concat -safe 0 -i \"${list.absolutePath}\" " +
                            "-c:v libx264 -preset veryfast -crf 20 -c:a aac -b:a 128k " +
                            "-movflags +faststart \"${out.absolutePath}\"",
                    totalSeconds
                ) { frac -> onProgress((90 + frac * 9).toInt(), Lang.s(R.string.stage_concat, files.size)) }
            }
            if (!FfmpegProgress.ok(session) || !out.exists() || out.length() == 0L) {
                throw RuntimeException(
                    Lang.s(R.string.err_concat_failed, session.returnCode?.value ?: -1)
                )
            }
        } finally {
            list.delete()
        }
    }

}
