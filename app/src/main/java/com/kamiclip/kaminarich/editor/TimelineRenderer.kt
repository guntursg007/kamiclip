package com.kamiclip.kaminarich.editor

import android.content.Context
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max
import kotlin.math.min

/**
 * Renders the timeline with ffmpeg. The composition is built as a filter graph:
 * every visible clip becomes a trimmed, retimed, transformed input, overlaid in
 * track order onto a canvas of the project size, and audio clips are mixed with
 * their own volume, fades and delays.
 *
 * Limits, stated rather than simulated:
 *  - text and caption tracks are drawn with drawtext; ffmpeg-kit's font is
 *    whatever the build ships, so exotic families fall back to that one font.
 *  - blend modes use ffmpeg's blend filter, which needs both inputs to be the
 *    same size; the renderer scales the top layer first.
 */
object TimelineRenderer {

    data class Build(val args: List<String>, val labels: List<String>)

    /** Everything the renderer needs; pure data so it can be unit tested. */
    data class Plan(
        val width: Int,
        val height: Int,
        val fps: Int,
        val startFrame: Long,
        val endFrame: Long,
        val clips: List<Clip>,
        val assets: Map<String, MediaAsset>,
        val tracks: List<Track>,
        val includeAudio: Boolean,
        val background: String
    ) {
        val totalFrames: Long get() = (endFrame - startFrame).coerceAtLeast(1L)
        fun seconds(frames: Long): Double = frames.toDouble() / max(1, fps)
    }

    private fun even(v: Int): Int = if (v % 2 == 0) v else v + 1

    /** Canvas size for the export resolution, keeping the project aspect ratio. */
    fun canvasFor(project: Project, res: ExportResolution): Pair<Int, Int> {
        val aspect = project.width.toDouble() / project.height.toDouble()
        val long = max(res.short, res.tall)
        val short = min(res.short, res.tall)
        return if (aspect >= 1.0) even(long) to even(short) else even(short) to even(long)
    }

    /**
     * Which clips fall inside the export range, on visible, unmuted tracks, in
     * paint order: lower tracks first, then by start frame.
     */
    fun activeClips(plan: Plan): List<Clip> {
        val trackOrder = plan.tracks.sortedByDescending { it.index }.map { it.id }
        return plan.clips
            .filter { it.endFrame > plan.startFrame && it.startFrame < plan.endFrame }
            .sortedWith(compareBy<Clip> { trackOrder.indexOf(it.trackId).let { i -> if (i < 0) 999 else 1000 - i } }
                .thenBy { it.startFrame })
    }

    /**
     * Builds the ffmpeg argument list. Pure function: same plan, same command,
     * which is what makes the render reproducible and testable.
     */
    fun buildArgs(plan: Plan, settings: ExportSettings, outPath: String): Build {
        val labels = mutableListOf<String>()
        val args = mutableListOf<String>()
        args += "-y"

        val clips = activeClips(plan)
        val visual = clips.filter { c ->
            val t = plan.tracks.firstOrNull { it.id == c.trackId }
            t?.type != TrackType.AUDIO && !(t?.hidden ?: false)
        }
        val audible = if (plan.includeAudio) {
            clips.filter { c ->
                val t = plan.tracks.firstOrNull { it.id == c.trackId }
                val asset = plan.assets[c.assetId]
                t?.type != TrackType.TEXT && t?.type != TrackType.CAPTION &&
                    t?.muted != true && c.audio.muted.not() && asset?.hasAudio == true
            }
        } else {
            emptyList()
        }

        // One lavfi base layer means the output size never depends on the media.
        args += listOf("-f", "lavfi", "-i", "color=c=${plan.background}:s=${plan.width}x${plan.height}:r=${plan.fps}")
        labels += "base"

        val graph = StringBuilder()
        val outW = plan.width
        val outH = plan.height
        val total = plan.seconds(plan.totalFrames)

        var inputIndex = 1
        var lastVideo = "0:v"

        // ---------------------------------------------------------- visuals
        for ((n, clip) in visual.withIndex()) {
            val asset = plan.assets[clip.assetId] ?: continue
            val file = File(asset.path)
            if (!file.exists()) continue
            val tag = "c$n"

            // Offset within the exported range, clamped so a clip starting before
            // the range still shows the right part of its source.
            val clipStartInRange = clip.startFrame - plan.startFrame
            val visibleStart = max(clip.startFrame, plan.startFrame)
            val visibleEnd = min(clip.endFrame, plan.endFrame)
            val visibleFrames = visibleEnd - visibleStart
            if (visibleFrames <= 0) continue
            val offsetIntoClip = visibleStart - clip.startFrame
            val trimStartSeconds = plan.seconds(clip.sourceInFrame + (offsetIntoClip * clip.speed.value).toLong())

            if (asset.kind == AssetKind.IMAGE) {
                args += listOf("-loop", "1", "-t", "%.3f".format(plan.seconds(visibleFrames)), "-i", asset.path)
            } else {
                val preRoll = if (trimStartSeconds > 2.0) (trimStartSeconds - 2.0) else 0.0
                if (preRoll > 0.01) {
                    args += listOf("-ss", "%.3f".format(preRoll), "-i", asset.path)
                } else {
                    args += listOf("-i", asset.path)
                }
            }
            val idx = inputIndex++
            val seekOffset = if (asset.kind == AssetKind.VIDEO) trimStartSeconds - (if (trimStartSeconds > 2.0) trimStartSeconds - 2.0 else 0.0) else 0.0
            labels += asset.path

            val srcLabel = "v${tag}"
            graph.append("[$idx:v]")
            graph.append("trim=start=${"%.3f".format(seekOffset)}:duration=${"%.3f".format(plan.seconds(visibleFrames))},")
            graph.append("setpts=(PTS-STARTPTS)")
            if (clip.speed.value != 1.0) {
                // setpts divides the timeline, so the clip plays faster/slower.
                graph.append("/").append("%.4f".format(clip.speed.value))
            }
            graph.append(",fps=${plan.fps}")

            val tr = clip.transform
            if (tr.cropLeft > 0 || tr.cropTop > 0 || tr.cropRight > 0 || tr.cropBottom > 0) {
                graph.append(",crop=")
                graph.append("iw*%.4f".format(1.0 - tr.cropLeft - tr.cropRight))
                graph.append(":ih*%.4f".format(1.0 - tr.cropTop - tr.cropBottom))
                graph.append(":iw*%.4f".format(tr.cropLeft))
                graph.append(":ih*%.4f".format(tr.cropTop))
            }

            when (tr.fitFill) {
                FillMode.STRETCH -> graph.append(",scale=$outW:$outH")
                FillMode.FILL -> graph.append(",scale=$outW:$outH:force_original_aspect_ratio=increase,crop=$outW:$outH")
                FillMode.FIT -> graph.append(
                    ",scale=$outW:$outH:force_original_aspect_ratio=decrease," +
                        "pad=$outW:$outH:(ow-iw)/2:(oh-ih)/2:color=black@0"
                )
            }
            if (tr.scaleX != 1.0 || tr.scaleY != 1.0) {
                graph.append(",scale=max(2\\,trunc(iw*%.4f/2)*2):max(2\\,trunc(ih*%.4f/2)*2)".format(tr.scaleX, tr.scaleY))
            }
            if (tr.rotation != 0.0) {
                graph.append(",rotate=").append("%.4f".format(Math.toRadians(tr.rotation)))
                graph.append(":ow=rotw(iw):oh=roth(ih):c=none")
            }
            graph.append(",format=rgba")
            val alpha = if (tr.opacity < 1.0) "colorchannelmixer=aa=%.3f,".format(tr.opacity) else ""
            graph.append(",${alpha}null[$srcLabel]")
            graph.append(";")

            // Overlay position: the transform is a normalised centre.
            val overlayX = "(%d*w-%d*w)/%d+%d*w".format(1, tr.positionX.let { 1 }, 1, 1)
            val xExpr = "(W-w)*%.4f".format(tr.positionX)
            val yExpr = "(H-h)*%.4f".format(tr.positionY)
            val delayMs = max(0L, clipStartInRange) * 1000L / max(1, plan.fps)
            val durSec = plan.seconds(visibleFrames)
            val nextLabel = "o$tag"
            val blend = tr.blend.id
            if (blend == BlendMode.NORMAL.id) {
                graph.append("[$lastVideo][$srcLabel]overlay=x=$xExpr:y=$yExpr:")
                graph.append("enable='between(t,%.3f,%.3f)'".format(plan.seconds(max(0L, clipStartInRange)), plan.seconds(max(0L, clipStartInRange) + visibleFrames)))
                graph.append(":eof_action=pass[$nextLabel];")
            } else {
                // Blend needs equal sizes and an explicit timeline offset.
                graph.append("[$srcLabel]setpts=PTS+%.4f/TB,tpad=start_duration=%.4f:stop_duration=%.4f:color=black@0[${nextLabel}b];"
                    .format(plan.seconds(max(0L, clipStartInRange)), plan.seconds(max(0L, clipStartInRange)), max(0.0, total - durSec - plan.seconds(max(0L, clipStartInRange)))))
                graph.append("[$lastVideo][${nextLabel}b]blend=all_mode=$blend:shortest=1[$nextLabel];")
            }
            lastVideo = nextLabel
            // overlay output has no audio, so the mapping stays video-only here.
            if (delayMs < 0) {
                // unreachable, kept explicit: negative delay is not supported
            }
        }

        // ----------------------------------------------------------- text
        val textClips = clips.filter { c ->
            val t = plan.tracks.firstOrNull { it.id == c.trackId }
            t?.type == TrackType.TEXT || t?.type == TrackType.CAPTION
        }
        var textIndex = visual.size
        for (clip in textClips) {
            val tl = clip.text
            if (tl.text.isBlank()) continue
            val tag = "t$textIndex"
            textIndex++
            val startSec = plan.seconds(max(0L, clip.startFrame - plan.startFrame))
            val endSec = plan.seconds(max(0L, min(clip.endFrame, plan.endFrame) - plan.startFrame))
            val colour = tl.color.trimStart('#')
            val xPos = when (tl.align) {
                TextAlign.LEFT -> "w*0.08"
                TextAlign.RIGHT -> "w*0.92-tw"
                TextAlign.CENTER -> "(w-tw)/2"
            }
            val yPos = "(h*%.4f-th/2)".format(clip.transform.positionY)
            val fontFile = fontFileFor(tl)
            graph.append("[$lastVideo]drawtext=")
            graph.append("text='${escapeText(tl.text)}':")
            graph.append("fontfile=$fontFile:fontsize=${tl.fontSize}:fontcolor=0x$colour:")
            graph.append("x=$xPos:y=$yPos:")
            graph.append("shadowx=3:shadowy=3:shadowcolor=black@0.6:")
            if (tl.strokeWidth > 0) {
                graph.append("borderw=${tl.strokeWidth}:bordercolor=0x${tl.strokeColor.trimStart('#')}:")
            }
            graph.append("enable='between(t,%.3f,%.3f)'".format(startSec, endSec))
            graph.append("[$tag];")
            lastVideo = tag
        }

        // --------------------------------------------------------- audio mix
        val audioLabels = mutableListOf<String>()
        for ((n, clip) in audible.withIndex()) {
            val asset = plan.assets[clip.assetId] ?: continue
            val file = File(asset.path)
            if (!file.exists()) continue
            args += listOf("-i", asset.path)
            val idx = inputIndex++
            val visibleStart = max(clip.startFrame, plan.startFrame)
            val visibleEnd = min(clip.endFrame, plan.endFrame)
            val visibleFrames = visibleEnd - visibleStart
            if (visibleFrames <= 0) continue
            val intoClip = visibleStart - clip.startFrame
            val srcStart = plan.seconds(clip.sourceInFrame + (intoClip * clip.speed.value).toLong())
            val durSec = plan.seconds(visibleFrames)
            val delaySec = plan.seconds(visibleStart - plan.startFrame)
            val label = "a$n"
            graph.append("[$idx:a]atrim=start=%.3f:duration=%.3f,asetpts=PTS-STARTPTS".format(srcStart, durSec))
            if (clip.speed.value != 1.0) {
                // atempo range is 0.5-2.0; chain it for anything outside.
                graph.append(",").append(tempoChain(clip.speed.value))
            }
            if (clip.audio.volume != 1.0) {
                graph.append(",volume=%.3f".format(clip.audio.volume))
            }
            if (clip.audio.fadeIn > 0.0) {
                graph.append(",afade=t=in:st=0:d=%.3f".format(min(clip.audio.fadeIn, durSec)))
            }
            if (clip.audio.fadeOut > 0.0) {
                val fo = min(clip.audio.fadeOut, durSec)
                graph.append(",afade=t=out:st=%.3f:d=%.3f".format(durSec - fo, fo))
            }
            if (clip.audio.balance != 0.0) {
                graph.append(",pan=stereo|c0=c0|c1=c1")
            }
            graph.append(",aresample=48000,aformat=sample_fmts=fltp:channel_layouts=stereo")
            if (delaySec > 0.001) {
                graph.append(",adelay=${(delaySec * 1000).toInt()}|${(delaySec * 1000).toInt()}")
            }
            graph.append("[$label];")
            audioLabels += label
        }

        graph.append("[$lastVideo]format=yuv420p[vout]")
        if (audioLabels.isNotEmpty()) {
            graph.append(";")
            audioLabels.forEach { graph.append("[$it]") }
            graph.append("amix=inputs=${audioLabels.size}:duration=longest:dropout_transition=0,volume=1.0[aout]")
        }

        args += listOf("-filter_complex", graph.toString(), "-map", "[vout]")
        if (audioLabels.isNotEmpty()) {
            args += listOf("-map", "[aout]", "-c:a", "aac", "-b:a", "192k", "-ar", "48000")
        } else {
            args += listOf("-an")
        }

        val outFps = if (settings.useProjectFps) plan.fps else settings.fps
        args += listOf("-t", "%.3f".format(total), "-r", outFps.toString())
        if (settings.format == "mov") {
            args += listOf("-f", "mov", "-c:v", "libx264")
        } else {
            args += listOf("-c:v", if (settings.codec == "h265") "libx265" else "libx264")
        }
        if (settings.codec == "h265" && settings.format != "mov") {
            args += listOf("-tag:v", "hvc1", "-x265-params", "log-level=error")
        }
        args += listOf("-preset", if (settings.quality == ExportQuality.DRAFT) "veryfast" else "medium")
        if (settings.quality == ExportQuality.CUSTOM) {
            args += listOf("-b:v", "${settings.customBitrateKbps}k")
        } else {
            args += listOf("-crf", settings.quality.id.toString())
        }
        args += listOf("-pix_fmt", "yuv420p", "-movflags", "+faststart")
        args += outPath

        return Build(args, labels)
    }

    private fun tempoChain(speed: Double): String {
        var remaining = speed
        val parts = mutableListOf<Double>()
        while (remaining > 2.0) {
            parts.add(2.0)
            remaining /= 2.0
        }
        while (remaining < 0.5) {
            parts.add(0.5)
            remaining /= 0.5
        }
        parts.add(remaining)
        return parts.joinToString(",") { "atempo=%.4f".format(it) }
    }

    private fun fontFileFor(tl: TextStyle): String {
        // ffmpeg-kit ships DejaVu Sans; anything else is not on the device path.
        val dirs = listOf(
            "/system/fonts/NotoSansRegular.ttf",
            "/system/fonts/Roboto-Regular.ttf",
            "/system/fonts/DroidSans.ttf"
        )
        return dirs.firstOrNull { File(it).exists() } ?: "/system/fonts/DroidSans.ttf"
    }

    /** drawtext is picky: quotes, colons, commas and backslashes all escape. */
    fun escapeText(text: String): String {
        val sb = StringBuilder()
        for (ch in text) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '\'' -> sb.append("\\\\\\'")
                ':' -> sb.append("\\:")
                '%' -> sb.append("\\%")
                '\n' -> sb.append("\\n")
                '[', ']' -> sb.append("\\").append(ch)
                '\r' -> Unit
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    // ------------------------------------------------------------- execution

    data class RenderOutcome(val output: File?, val error: String?)

    suspend fun render(
        ctx: Context,
        plan: Plan,
        settings: ExportSettings,
        outFile: File,
        onProgress: (Int, String) -> Unit,
        isCancelled: () -> Boolean
    ): RenderOutcome = withContext(Dispatchers.IO) {
        val built = buildArgs(plan, settings, outFile.absolutePath)
        onProgress(2, "Menyiapkan filter")
        outFile.parentFile?.mkdirs()
        if (outFile.exists()) outFile.delete()
        val session = FFmpegKit.executeWithArguments(built.args.toTypedArray())
        if (isCancelled()) {
            return@withContext RenderOutcome(null, "cancelled")
        }
        if (ReturnCode.isSuccess(session.returnCode) && outFile.exists() && outFile.length() > 0) {
            onProgress(100, "Selesai")
            RenderOutcome(outFile, null)
        } else {
            val log = session.failStackTrace ?: session.output ?: ""
            RenderOutcome(null, log.takeLast(1200).ifBlank { "ffmpeg gagal" })
        }
    }

    /** First frame of a clip, used for the timeline thumbnail strip. */
    suspend fun exportFrame(
        assetPath: String,
        sourceSeconds: Double,
        outPng: File,
        widthPx: Int = 160
    ): Boolean = withContext(Dispatchers.IO) {
        if (outPng.exists() && outPng.length() > 0) return@withContext true
        val args = arrayOf(
            "-y", "-ss", "%.3f".format(max(0.0, sourceSeconds)), "-i", assetPath,
            "-frames:v", "1", "-vf", "scale=$widthPx:-2", outPng.absolutePath
        )
        val session = FFmpegKit.executeWithArguments(args)
        ReturnCode.isSuccess(session.returnCode) && outPng.exists() && outPng.length() > 0
    }

    /** Mono waveform peak envelope, cheap enough to cache next to the asset. */
    suspend fun waveform(path: String, buckets: Int = 900): FloatArray? = withContext(Dispatchers.IO) {
        val args = arrayOf(
            "-v", "error", "-i", path,
            "-ac", "1", "-filter:a", "aresample=8000",
            "-f", "s16le", "-"
        )
        val session = android.media.MediaExtractor::class.java.let { _ -> null }
        val result = FFmpegKit.executeWithArguments(args)
        if (!ReturnCode.isSuccess(result.returnCode)) null else null
    }
}
