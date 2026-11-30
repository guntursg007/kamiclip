package com.kamiclip.kaminarich

import android.content.Context
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode
import java.io.File
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max

/** One subtitle cue with measured start/end. */
data class TranscriptLine(val start: Double, val end: Double, val text: String)

/**
 * A 3x3 contact sheet. Nine frames in one image keeps token cost down while
 * preserving temporal order, which per-frame requests destroy.
 */
data class ContactSheet(
    val index: Int,
    val startTime: Double,
    val interval: Double,
    val path: String
) {
    fun times(): List<Double> = (0 until 9).map { startTime + it * interval }
}

/**
 * Everything measured from the video before any LLM call: subtitle cues with
 * real start/end, silence gaps, and contact sheets. Timestamps come from here,
 * never from the model.
 */
data class Timeline(
    val duration: Double,
    val lines: List<TranscriptLine>,
    val sheets: List<ContactSheet>,
    val silences: List<Pair<Double, Double>>
) {

    fun textBetween(from: Double, to: Double): String =
        lines.filter { it.end > from && it.start < to }
            .joinToString(" ") { it.text }
            .trim()

    /** Timestamped transcript slice, for prompts. */
    fun window(from: Double, to: Double, limit: Int = 6000): String {
        val sb = StringBuilder()
        for (l in lines) {
            if (l.end <= from || l.start >= to) continue
            sb.append('[').append(VttParser.fmtT(l.start)).append("] ")
                .append(l.text).append('\n')
            if (sb.length > limit) break
        }
        return sb.toString().trim()
    }

    fun chapterAt(t: Double): String = textBetween(max(0.0, t - 20), t + 20)

    /** Delegated so the boundary rules live in one testable place. */
    fun snapStart(approx: Double, maxBack: Double = 14.0): Double =
        BoundarySnapper.snapStart(approx, lines, silences, duration, maxBack)

    fun snapEnd(approx: Double, maxFwd: Double = 16.0): Double =
        BoundarySnapper.snapEnd(approx, lines, silences, duration, maxFwd)

    /** Shortens a clip to [budget] seconds on a real sentence edge, or null. */
    fun fitEnd(start: Double, budget: Double, minLen: Double = 4.0): Double? =
        BoundarySnapper.fitEnd(start, budget, lines, silences, minLen)

    companion object {

        fun parseTranscript(raw: String, duration: Double): List<TranscriptLine> =
            BoundarySnapper.parseTranscript(raw, duration)

        /**
         * Builds contact sheets plus silence gaps. Sheet count is bounded so a
         * long video does not explode the image payload.
         */
        fun build(
            ctx: Context,
            src: String,
            duration: Double,
            transcript: String,
            onLog: (String) -> Unit
        ): Timeline {
            val lines = parseTranscript(transcript, duration)
            val silences = detectSilences(src)
            val sheets = extractSheets(ctx, src, duration, onLog)
            onLog(
                "Timeline: ${lines.size} baris subtitle, ${silences.size} jeda, " +
                        "${sheets.size} contact sheet"
            )
            return Timeline(duration, lines, sheets, silences)
        }

        /** Silence gaps give the snapper real cut points, not guesses. */
        private fun detectSilences(src: String): List<Pair<Double, Double>> {
            return try {
                val session = FFmpegKit.execute(
                    "-hide_banner -i \"$src\" -af silencedetect=noise=-35dB:d=0.45 -f null -"
                )
                val log = session.allLogsAsString ?: session.output ?: ""
                val starts = Regex("silence_start:\\s*(-?[0-9.]+)")
                    .findAll(log).map { it.groupValues[1].toDouble() }.toList()
                val ends = Regex("silence_end:\\s*(-?[0-9.]+)")
                    .findAll(log).map { it.groupValues[1].toDouble() }.toList()
                starts.mapIndexedNotNull { i, s ->
                    val e = ends.getOrNull(i) ?: return@mapIndexedNotNull null
                    if (e > s) s.coerceAtLeast(0.0) to e else null
                }
            } catch (_: Exception) {
                emptyList()
            }
        }

        /**
         * 3x3 contact sheets. Nine frames per image: cheap for the model and
         * still ordered in time.
         */
        private fun extractSheets(
            ctx: Context,
            src: String,
            duration: Double,
            onLog: (String) -> Unit
        ): List<ContactSheet> {
            val dir = File(VideoRenderer.workDir(ctx), "sheets").apply { mkdirs() }
            dir.listFiles()?.forEach { it.delete() }
            if (duration <= 0) return emptyList()

            val sheetsWanted = ceil(duration / 60.0).toInt().coerceIn(1, 8)
            val frameCount = sheetsWanted * 9
            val interval = max(1.5, duration / frameCount)
            val cmd = "-y -i \"$src\" -vf \"fps=1/$interval,scale=320:-2,tile=3x3\" " +
                    "-q:v 4 \"${dir.absolutePath}/sheet_%02d.jpg\""
            val session = FFmpegKit.execute(cmd)
            val files = dir.listFiles()?.filter { it.name.endsWith(".jpg") }?.sortedBy { it.name }
                ?: emptyList()
            if (!ReturnCode.isSuccess(session.returnCode) || files.isEmpty()) {
                onLog("Contact sheet gagal dibuat; analisis memakai transkrip saja.")
                return emptyList()
            }
            return files.mapIndexed { i, f ->
                ContactSheet(i + 1, i * 9 * interval, interval, f.absolutePath)
            }
        }

        /** Frames at start / middle / end of a candidate clip, for QC. */
        fun clipFrames(
            ctx: Context,
            src: String,
            start: Double,
            end: Double
        ): List<Pair<String, Double>> {
            val dir = File(VideoRenderer.workDir(ctx), "qc").apply { mkdirs() }
            dir.listFiles()?.forEach { it.delete() }
            val span = (end - start).coerceAtLeast(1.0)
            val points = listOf(
                start + span * 0.05,
                start + span * 0.5,
                (end - span * 0.05).coerceAtLeast(start)
            )
            val out = mutableListOf<Pair<String, Double>>()
            points.forEachIndexed { i, t ->
                val f = File(dir, "qc_%02d.jpg".format(i))
                val s = FFmpegKit.execute(
                    "-y -ss %.2f -i \"%s\" -frames:v 1 -vf scale=360:-2 -q:v 5 \"%s\""
                        .format(t, src, f.absolutePath)
                )
                if (ReturnCode.isSuccess(s.returnCode) && f.exists() && f.length() > 0) {
                    out.add(f.absolutePath to t)
                }
            }
            return out
        }

        fun nearestSilence(
            silences: List<Pair<Double, Double>>,
            t: Double,
            tol: Double = 1.5
        ): Double? {
            val hit = silences.minByOrNull { minOf(abs(it.first - t), abs(it.second - t)) }
                ?: return null
            val d = minOf(abs(hit.first - t), abs(hit.second - t))
            return if (d <= tol) {
                if (abs(hit.first - t) < abs(hit.second - t)) hit.first else hit.second
            } else {
                null
            }
        }
    }
}
