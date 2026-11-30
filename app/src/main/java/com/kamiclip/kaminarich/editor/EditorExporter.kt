package com.kamiclip.kaminarich.editor

import android.content.Context
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.FFmpegSession
import com.arthenica.ffmpegkit.ReturnCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume
import kotlin.math.max
import kotlin.math.min

/**
 * Small ffmpeg runner: synchronous in a coroutine, cancellable through
 * [EditorExporter.cancel]. Progress is measured from ffmpeg's own statistics
 * callback, the same way the clipper does it.
 */
object FfmpegRunner {

    suspend fun run(cmd: String): FFmpegSession = withContext(Dispatchers.IO) {
        FFmpegKit.execute(cmd)
    }

    suspend fun run(
        cmd: String,
        expectedSeconds: Double,
        onFraction: (Double) -> Unit
    ): FFmpegSession = withContext(Dispatchers.IO) {
        suspendCancellableCoroutine { cont ->
            var lastPct = -1
            val session = FFmpegKit.executeAsync(
                cmd,
                { s -> if (cont.isActive) cont.resume(s) },
                null,
                { stats ->
                    if (expectedSeconds <= 0) return@executeAsync
                    val done = stats.time / 1000.0
                    val frac = (done / expectedSeconds).coerceIn(0.0, 0.999)
                    val pct = (frac * 100).toInt()
                    if (pct != lastPct) {
                        lastPct = pct
                        onFraction(frac)
                    }
                }
            )
            EditorExporter.activeSessionId = session.sessionId
            cont.invokeOnCancellation { FFmpegKit.cancel(session.sessionId) }
        }
    }
}

/**
 * The final render. Builds ffmpeg commands from the timeline and encodes the
 * actual composition, so the export matches what the preview showed.
 *
 * Pipeline:
 *   1. audio pre-mix -> m4a (trim, speed, volume, fades, balance, delay)
 *   2. video segments at canvas size -> concat
 *   3. mux video + audio, video stream copied
 *
 * Documented limitations:
 *   - transitions and effects are carried as metadata; the graph does not
 *     crossfade video yet
 *   - blend modes are stored but the segment graph renders them as normal
 *   - text clips are burned in during a later phase, not in this pass
 */
object EditorExporter {

    data class Progress(val fraction: Double, val stage: String)

    @Volatile
    internal var activeSessionId: Long? = null

    fun cancel() {
        activeSessionId?.let { FFmpegKit.cancel(it) }
    }

    /** One render unit: a placed clip with its source span resolved. */
    data class RenderUnit(
        val clip: Clip,
        val asset: MediaAsset,
        val timelineStart: Double,
        val timelineEnd: Double,
        val sourceStart: Double,
        val sourceDur: Double
    )

    suspend fun export(
        ctx: Context,
        project: Project,
        onProgress: (Progress) -> Unit
    ): File = withContext(Dispatchers.IO) {
        val fps = if (project.export.useProjectFps) project.fps else project.export.fps
        val (lw, lh) = when (project.export.resolution) {
            ExportResolution.P480 -> 854 to 480
            ExportResolution.P720 -> 1280 to 720
            ExportResolution.P1080 -> 1920 to 1080
            ExportResolution.P1440 -> 2560 to 1440
            ExportResolution.P2160 -> 3840 to 2160
        }
        // The enum is landscape; a portrait canvas swaps the axes.
        val (rw, rh) = if (project.height >= project.width) lh to lw else lw to lh

        val visual = orderedUnits(project, wantVideo = true)
        val audio = orderedUnits(project, wantVideo = false)
        val work = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "editor_render").apply { mkdirs() }
        val stamp = System.currentTimeMillis() / 1000
        val audioFile = File(work, "mix_$stamp.m4a")
        val videoFile = File(work, "video_$stamp.mp4")

        try {
            onProgress(Progress(0.0, "audio"))
            val audioOk = if (project.export.includeAudio) buildAudioMix(project, audioFile) else false

            if (visual.isEmpty()) throw IllegalStateException("timeline has no visual clips")
            onProgress(Progress(0.25, "video"))
            buildVideo(project, visual, rw, rh, fps, videoFile) { f ->
                onProgress(Progress(0.25 + f * 0.65, "video"))
            }

            onProgress(Progress(0.90, "mux"))
            val name = (project.export.filename.ifBlank { project.name })
                .replace(Regex("[^A-Za-z0-9._ ()-]"), "_")
            val outDir = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "editor_out").apply { mkdirs() }
            var target = File(outDir, "$name.${project.export.format}")
            var i = 1
            while (target.exists()) {
                target = File(outDir, "${name}_$i.${project.export.format}")
                i++
            }

            val muxArgs = StringBuilder("-y -i \"${videoFile.absolutePath}\"")
            if (audioOk && audioFile.exists() && audioFile.length() > 0) {
                muxArgs.append(" -i \"${audioFile.absolutePath}\" -map 0:v:0 -map 1:a:0")
                    .append(" -c:v copy -c:a aac -b:a 192k -shortest")
            } else {
                muxArgs.append(" -map 0:v:0 -an -c:v copy")
            }
            if (project.export.format == "mov") muxArgs.append(" -f mov")
            val muxSession = FfmpegRunner.run(muxArgs.toString())
            if (!ReturnCode.isSuccess(muxSession.returnCode)) {
                throw IllegalStateException("mux failed: ${muxSession.output}")
            }
            onProgress(Progress(1.0, "done"))
            target
        } finally {
            audioFile.delete()
            videoFile.delete()
        }
    }

    /** Clips in timeline order, resolved to source time spans. */
    private fun orderedUnits(project: Project, wantVideo: Boolean): List<RenderUnit> {
        val out = ArrayList<RenderUnit>()
        val t = project.timeline
        val tracksById = t.tracks.associateBy { it.id }
        val ordered = t.clips.sortedWith(
            compareBy({ tracksById[it.trackId]?.index ?: 99 }, { it.startFrame })
        )
        for (c in ordered) {
            val track = tracksById[c.trackId] ?: continue
            val asset = project.asset(c.assetId) ?: continue
            if (!File(asset.path).exists()) continue
            val isVideoTrack = track.type == TrackType.VIDEO || track.type == TrackType.OVERLAY
            val isAudioTrack = track.type == TrackType.AUDIO
            if (wantVideo) {
                if (!isVideoTrack) continue
                if (asset.kind == AssetKind.AUDIO) continue
            } else {
                if (!isAudioTrack) continue
                if (asset.kind != AssetKind.AUDIO) continue
            }
            val speed = c.speed.value.coerceIn(0.1, 8.0)
            out.add(
                RenderUnit(
                    clip = c,
                    asset = asset,
                    timelineStart = Frames.toSeconds(c.startFrame, project.fps),
                    timelineEnd = Frames.toSeconds(c.endFrame, project.fps),
                    sourceStart = Frames.toSeconds(c.sourceInFrame, project.fps),
                    sourceDur = c.durationSeconds(project.fps) * speed
                )
            )
        }
        return out
    }

    // ------------------------------------------------------------------ audio

    /**
     * Mixes every audio-bearing clip into one m4a. Video clips on video tracks
     * contribute their own audio unless the clip is muted, so unlinking audio is
     * a matter of setting the clip volume to zero.
     */
    private suspend fun buildAudioMix(
        project: Project,
        outFile: File
    ): Boolean {
        val all = ArrayList<RenderUnit>()
        val tracksById = project.timeline.tracks.associateBy { it.id }
        val ordered = project.timeline.clips.sortedWith(
            compareBy({ tracksById[it.trackId]?.index ?: 99 }, { it.startFrame })
        )
        for (c in ordered) {
            val track = tracksById[c.trackId] ?: continue
            val isVideoTrack = track.type == TrackType.VIDEO || track.type == TrackType.OVERLAY
            val isAudioTrack = track.type == TrackType.AUDIO
            if (!isVideoTrack && !isAudioTrack) continue
            if (track.muted) continue
            val asset = project.asset(c.assetId) ?: continue
            if (!File(asset.path).exists()) continue
            if (asset.kind == AssetKind.IMAGE) continue
            if (isVideoTrack && asset.kind == AssetKind.VIDEO && !asset.hasAudio) continue
            val speed = c.speed.value.coerceIn(0.1, 8.0)
            all.add(
                RenderUnit(
                    clip = c,
                    asset = asset,
                    timelineStart = Frames.toSeconds(c.startFrame, project.fps),
                    timelineEnd = Frames.toSeconds(c.endFrame, project.fps),
                    sourceStart = Frames.toSeconds(c.sourceInFrame, project.fps),
                    sourceDur = c.durationSeconds(project.fps) * speed
                )
            )
        }
        if (all.isEmpty()) return false

        val inputs = StringBuilder()
        val chains = StringBuilder()
        val mixLabels = ArrayList<String>()
        all.forEachIndexed { i, u ->
            inputs.append(" -ss %.3f -t %.3f -i \"%s\""
                .format(u.sourceStart, u.sourceDur, u.asset.path))
            val a = u.clip.audio
            if (a.muted || a.volume <= 0.001) return@forEachIndexed
            val filters = ArrayList<String>()
            if (kotlin.math.abs(u.clip.speed.value - 1.0) > 0.001) {
                filters.add("atempo=%.4f".format(u.clip.speed.value))
            }
            if (a.volume != 1.0) filters.add("volume=%.4f".format(a.volume))
            if (a.balance != 0.0) {
                val l = (1.0 - max(0.0, a.balance)).coerceIn(0.0, 1.0)
                val r = (1.0 + min(0.0, a.balance)).coerceIn(0.0, 1.0)
                filters.add("pan=stereo|c0=%.3f*c0|c1=%.3f*c1".format(l, r))
            }
            if (a.fadeIn > 0.001) filters.add("afade=t=in:st=0:d=%.3f".format(a.fadeIn))
            if (a.fadeOut > 0.001) {
                val dur = u.timelineEnd - u.timelineStart
                filters.add("afade=t=out:st=%.3f:d=%.3f".format(max(0.0, dur - a.fadeOut), a.fadeOut))
            }
            if (filters.isEmpty()) {
                mixLabels.add("[${i}:a]")
            } else {
                chains.append("[${i}:a]")
                chains.append("aresample=48000,")
                chains.append(filters.joinToString(","))
                val delayMs = (u.timelineStart * 1000).toLong().coerceAtLeast(0)
                chains.append(",adelay=%d|%d[a%d]".format(delayMs, delayMs, i))
                mixLabels.add("[a$i]")
            }
        }
        if (mixLabels.isEmpty()) return false

        val filter = StringBuilder(chains.toString())
        filter.append(mixLabels.joinToString(""))
        filter.append("amix=inputs=%d:duration=longest:normalize=0[m]".format(mixLabels.size))
        val cmd = "%s -filter_complex \"%s\" -map \"[m]\" -c:a aac -b:a 192k \"%s\""
            .format(inputs, filter, outFile.absolutePath)
        val s = FfmpegRunner.run(cmd)
        return ReturnCode.isSuccess(s.returnCode)
    }

    // ------------------------------------------------------------------ video

    private suspend fun buildVideo(
        project: Project,
        units: List<RenderUnit>,
        w: Int,
        h: Int,
        fps: Int,
        outFile: File,
        onFraction: (Double) -> Unit
    ): Boolean {
        val segDir = File(outFile.parentFile, "segs_${System.currentTimeMillis() / 1000}").apply { mkdirs() }
        val segs = ArrayList<File>(units.size)
        val totalSeconds = units.sumOf { it.sourceDur }.coerceAtLeast(0.001)
        var done = 0.0
        try {
            units.forEachIndexed { i, u ->
                val seg = File(segDir, "seg_$i.mp4")
                val ok = renderSegment(project, u, seg, w, h, fps) { f ->
                    onFraction((done + f * u.sourceDur) / totalSeconds)
                }
                if (!ok) throw IllegalStateException("segment failed: ${u.clip.name}")
                segs.add(seg)
                done += u.sourceDur
            }
            val list = File(segDir, "concat.txt")
            list.writeText(segs.joinToString("\n") { "file '${it.absolutePath}'" })
            val cmd = "-y -f concat -safe 0 -i \"${list.absolutePath}\" -c copy \"%s\""
                .format(outFile.absolutePath)
            val s = FfmpegRunner.run(cmd)
            list.delete()
            if (!ReturnCode.isSuccess(s.returnCode)) {
                throw IllegalStateException("concat failed: ${s.output}")
            }
            return true
        } finally {
            segs.forEach { it.delete() }
            segDir.deleteRecursively()
        }
    }

    private fun hexColor(hex: String): String {
        val v = hex.removePrefix("#")
        if (v.length != 6) return "black"
        val r = v.substring(0, 2).toIntOrNull(16) ?: 0
        val g = v.substring(2, 4).toIntOrNull(16) ?: 0
        val b = v.substring(4, 6).toIntOrNull(16) ?: 0
        return "0x%02X%02X%02X".format(r, g, b)
    }

    /**
     * One clip -> one normalised segment at canvas size. Every filter the
     * inspector exposes is applied here, so properties are real render settings.
     */
    private suspend fun renderSegment(
        project: Project,
        u: RenderUnit,
        outFile: File,
        w: Int,
        h: Int,
        fps: Int,
        onFraction: (Double) -> Unit
    ): Boolean {
        val c = u.clip
        val t = c.transform
        val isImage = u.asset.kind == AssetKind.IMAGE
        val bg = hexColor(project.background)

        val b = StringBuilder("-y ")
        if (isImage) {
            b.append("-loop 1 -t %.3f -i \"%s\"".format(u.sourceDur, u.asset.path))
        } else {
            b.append("-ss %.3f -t %.3f -i \"%s\"".format(u.sourceStart, u.sourceDur, u.asset.path))
        }

        val filters = ArrayList<String>()
        val iw = if (u.asset.width > 0) u.asset.width else w
        val ih = if (u.asset.height > 0) u.asset.height else h

        // Crop first so scale sees the cropped frame.
        var cw = iw
        var ch = ih
        if (t.cropLeft > 0.001 || t.cropRight > 0.001 || t.cropTop > 0.001 || t.cropBottom > 0.001) {
            cw = (iw * (1.0 - t.cropLeft - t.cropRight)).toInt().coerceAtLeast(16)
            ch = (ih * (1.0 - t.cropTop - t.cropBottom)).toInt().coerceAtLeast(16)
            filters.add("crop=$cw:$ch:${(iw * t.cropLeft).toInt()}:${(ih * t.cropTop).toInt()}")
        }

        // Fit or fill into the canvas, applying scale on top.
        when (t.fitFill) {
            FillMode.FILL -> filters.add("scale=$w:$h:force_original_aspect_ratio=increase,crop=$w:$h")
            FillMode.STRETCH -> filters.add("scale=$w:$h")
            FillMode.FIT -> {
                val scale = min(w.toDouble() / cw, h.toDouble() / ch) * t.scaleX.coerceAtLeast(0.05)
                val dw = (cw * scale).toInt().coerceAtLeast(16)
                val dh = (ch * scale).toInt().coerceAtLeast(16)
                filters.add("scale=$dw:$dh")
                filters.add("pad=$w:$h:(ow-iw)/2:(oh-ih)/2:$bg")
            }
        }

        if (kotlin.math.abs(t.rotation % 360.0) > 0.001) {
            filters.add(
                "rotate=%.4f*PI/180:ow=hypot(iw\\,ih):oh=hypot(iw\\,ih):c=none".format(t.rotation)
            )
            filters.add("scale=$w:$h:force_original_aspect_ratio=decrease")
            filters.add("pad=$w:$h:(ow-iw)/2:(oh-ih)/2:$bg")
        }
        if (t.opacity < 0.999) {
            filters.add("format=rgba,colorchannelmixer=aa=%.3f".format(t.opacity))
            filters.add("format=yuv420p")
        }
        filters.add("setsar=1")
        filters.add("fps=$fps")

        val vcodec = if (project.export.codec == "h265") "libx265" else "libx264"
        val vq = EncodePresets.crf(project.export.quality, project.export.customBitrateKbps)
        val speedPts = if (kotlin.math.abs(c.speed.value - 1.0) > 0.001) {
            ",setpts=PTS/%.4f".format(c.speed.value)
        } else ""

        val cmd = "%s -vf \"%s%s\" -r %d -pix_fmt yuv420p -c:v %s %s -an \"%s\""
            .format(b.toString(), filters.joinToString(","), speedPts, fps, vcodec, vq, outFile.absolutePath)
        val session = FfmpegRunner.run(cmd, u.sourceDur, onFraction)
        return ReturnCode.isSuccess(session.returnCode)
    }
}
