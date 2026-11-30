package com.kamiclip.kaminarich.editor

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToLong

/**
 * Integer frame arithmetic. Every clip boundary in the editor is stored as a
 * frame index, so repeated moves and splits cannot drift the way accumulated
 * doubles do. Seconds only appear at the UI edge and in ffmpeg arguments.
 */
object Frames {

    /** Hard ceiling so a corrupt project file cannot ask for endless loops. */
    const val MAX_FRAMES = 6 * 60 * 60 * 60

    fun fromSeconds(seconds: Double, fps: Int): Long {
        if (!seconds.isFinite() || seconds <= 0.0) return 0L
        val safeFps = max(1, fps)
        val f = (seconds * safeFps).roundToLong()
        return f.coerceIn(0L, MAX_FRAMES.toLong())
    }

    fun toSeconds(frame: Long, fps: Int): Double {
        val safeFps = max(1, fps)
        return frame.toDouble() / safeFps
    }

    /** Frame containing [seconds]: floor, so seeking never lands past the target. */
    fun floorFrame(seconds: Double, fps: Int): Long {
        if (!seconds.isFinite() || seconds <= 0.0) return 0L
        return max(0L, floor(seconds * max(1, fps)).toLong())
    }

    fun roundFrame(seconds: Double, fps: Int): Long = fromSeconds(seconds, fps)

    /** HH:MM:SS:FF, the timecode professional editors show. */
    fun timecode(frame: Long, fps: Int, dropNegative: Boolean = true): String {
        val safeFps = max(1, fps)
        val f = if (frame < 0 && dropNegative) 0L else frame
        val negative = f < 0
        val abs = if (negative) -f else f
        val totalSeconds = abs / safeFps
        val ff = (abs % safeFps).toInt()
        val ss = (totalSeconds % 60).toInt()
        val mm = ((totalSeconds / 60) % 60).toInt()
        val hh = (totalSeconds / 3600).toInt()
        return buildString {
            if (negative) append('-')
            append(hh.toString().padStart(2, '0'))
            append(':')
            append(mm.toString().padStart(2, '0'))
            append(':')
            append(ss.toString().padStart(2, '0'))
            append(':')
            append(ff.toString().padStart(2, '0'))
        }
    }

    /** Ruler label: minutes only when the range is long enough to need them. */
    fun rulerLabel(frame: Long, fps: Int): String {
        val safeFps = max(1, fps)
        val totalSeconds = frame / safeFps
        val ss = (totalSeconds % 60).toInt()
        val mm = ((totalSeconds / 60) % 60).toInt()
        val hh = (totalSeconds / 3600).toInt()
        return if (hh > 0) {
            "%d:%02d:%02d".format(hh, mm, ss)
        } else {
            "%02d:%02d".format(mm, ss)
        }
    }

    /**
     * Ruler tick spacing in frames, chosen so labels never collide at the
     * current zoom. Returns a "nice" step of 1/2/5/10/15/30/60 seconds.
     */
    fun tickStep(pixelsPerSecond: Float, fps: Int, minLabelPx: Float = 68f): Long {
        val safeFps = max(1, fps)
        if (pixelsPerSecond <= 0.01f) return safeFps.toLong() * 5
        val neededSeconds = minLabelPx / pixelsPerSecond
        val candidates = floatArrayOf(
            0.04f, 0.1f, 0.2f, 0.5f, 1f, 2f, 5f, 10f, 15f, 30f, 60f, 120f, 300f, 600f, 1800f
        )
        for (c in candidates) {
            if (c >= neededSeconds) return max(1L, (c * safeFps).roundToLong())
        }
        return safeFps.toLong() * 3600
    }
}
