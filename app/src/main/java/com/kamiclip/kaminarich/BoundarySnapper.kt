package com.kamiclip.kaminarich

/**
 * Pure boundary logic: no Android, no ffmpeg, so it is unit-testable.
 *
 * The LLM only proposes approximate timestamps. These functions move them onto
 * real sentence edges and measured pauses, which is what removes "nanggung" cuts.
 *
 * Two rules keep this honest:
 *  - Cue ends are estimated from speech rate, so a gap between cues is NOT proof
 *    of a pause. Only measured silence counts.
 *  - A cut never lands inside a cue. It lands on punctuation, on a measured
 *    silence, or just before the next cue starts.
 */
object BoundarySnapper {

    private val CUE = Regex("^\\[(\\d{1,3}):(\\d{2})\\]\\s*(.*)$")
    private val CUE_SEC = Regex("^\\[(\\d+(?:\\.\\d+)?)\\]\\s*(.*)$")

    /** Indonesian speech runs about 2.9 words per second. */
    private const val SECONDS_PER_WORD = 0.34
    private const val MIN_CUE = 0.4

    /** Small lead-out so the last syllable is not clipped. */
    private const val TAIL = 0.7

    /** Gap kept before the next cue when no silence was measured. */
    private const val PRE_NEXT = 0.12

    fun parseTranscript(raw: String, duration: Double): List<TranscriptLine> {
        if (raw.isBlank()) return emptyList()
        val starts = mutableListOf<Pair<Double, String>>()
        for (line in raw.lineSequence()) {
            val trimmed = line.trim()
            val sec = CUE_SEC.find(trimmed)
            val m = if (sec == null) CUE.find(trimmed) else null
            if (sec == null && m == null) continue
            val start = if (sec != null) sec.groupValues[1].toDouble()
                else m!!.groupValues[1].toDouble() * 60 + m.groupValues[2].toDouble()
            val text = (sec?.groupValues?.get(2) ?: m!!.groupValues[3]).trim()
            if (text.isEmpty()) continue
            starts.add(start to text)
        }
        if (starts.isEmpty()) return emptyList()

        val limit = if (duration > 0) duration else Double.MAX_VALUE
        return starts.mapIndexed { i, (start, text) ->
            val spoken = text.split(' ').count { it.isNotBlank() } * SECONDS_PER_WORD
            val cap = starts.getOrNull(i + 1)?.first ?: limit
            val end = (start + spoken).coerceAtMost(cap).coerceAtLeast(start + MIN_CUE)
            TranscriptLine(start, end.coerceAtMost(limit), text)
        }.filter { it.start < limit }
    }

    /**
     * Finds the cue a quoted line really belongs to. The model copies a quote
     * far more reliably than it invents a timestamp, so the quote is the anchor
     * and the measured cue time is the truth. Returns null when nothing matches
     * well enough.
     */
    fun findQuote(
        lines: List<TranscriptLine>,
        quote: String,
        near: Double = -1.0
    ): TranscriptLine? {
        val q = normalize(quote)
        if (q.length < 8 || lines.isEmpty()) return null
        val qWords = q.split(' ').filter { it.length > 2 }.toSet()
        if (qWords.isEmpty()) return null
        var best: TranscriptLine? = null
        var bestScore = 0.0
        for (l in lines) {
            val lt = normalize(l.text)
            val score = when {
                lt.contains(q) || q.contains(lt) && lt.length >= 8 -> 1.0
                else -> {
                    val lw = lt.split(' ').filter { it.length > 2 }.toSet()
                    if (lw.isEmpty()) 0.0
                    else qWords.intersect(lw).size.toDouble() / qWords.size
                }
            }
            // Prefer the match closest to the model's claimed time on ties.
            val tie = if (near >= 0) -kotlin.math.abs(l.start - near) / 100000.0 else 0.0
            if (score + tie > bestScore) {
                bestScore = score + tie
                best = l
            }
        }
        return if (bestScore >= 0.55) best else null
    }

    private fun normalize(s: String): String = s.lowercase()
        .replace(Regex("[^a-z0-9 ]"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()

    fun endsSentence(t: String): Boolean {
        val s = t.trim().trimEnd('"', '\'', ')', ']', '”', '’')
        return s.endsWith(".") || s.endsWith("!") || s.endsWith("?") ||
                s.endsWith("…") || s.endsWith("。")
    }

    /**
     * Shortens a clip so it fits [budget] seconds, ending on the last sentence
     * edge that still fits. Returns null when no clean cut exists, so the caller
     * drops the clip instead of cutting mid-sentence.
     */
    fun fitEnd(
        start: Double,
        desiredMax: Double,
        lines: List<TranscriptLine>,
        silences: List<Pair<Double, Double>>,
        minLen: Double = 4.0
    ): Double? {
        val hardMax = start + desiredMax
        if (hardMax - start < minLen) return null
        if (lines.isEmpty()) return hardMax

        // Latest cue that ends at or before the hard limit.
        val candidates = lines.filter { it.start >= start && it.end <= hardMax }
        if (candidates.isEmpty()) return null

        val closing = candidates.lastOrNull { endsSentence(it.text) }
        val chosen = closing ?: candidates.last()
        val measured = silences.firstOrNull {
            it.first in (chosen.end - 0.3)..(chosen.end + 0.6) && it.second <= hardMax
        }
        val end = measured?.second ?: chosen.end
        return if (end - start >= minLen) end else null
    }

    /**
     * Boundaries for a video without subtitles. There is no sentence to snap to,
     * so the measured audio pauses become the cut points: the clip opens where a
     * pause ends and closes where the next pause begins.
     *
     * The window always contains [anchor] and is at least [minLen] long whenever
     * the video is long enough. It returns null only for a degenerate source, so
     * a video with no usable pause is never silently dropped.
     */
    fun silenceWindow(
        anchor: Double,
        silences: List<Pair<Double, Double>>,
        duration: Double,
        minLen: Double = 8.0,
        maxLen: Double = 60.0
    ): Pair<Double, Double>? {
        if (duration <= 0) return null
        val span = duration
        val a = anchor.coerceIn(0.0, span)
        val floor = minLen.coerceIn(1.0, span)
        val ceiling = maxLen.coerceAtLeast(floor)

        // Latest pause that already ended: the natural opening beat.
        val before = silences
            .filter { it.second <= a + 0.3 && it.second >= 0.0 }
            .maxByOrNull { it.second }
        // Earliest pause that starts after the anchor: the natural closing beat.
        val after = silences
            .filter { it.first >= a - 0.3 && it.first <= span }
            .minByOrNull { it.first }

        var start = before?.second ?: (a - floor / 2)
        var end = after?.first ?: (a + floor / 2)

        // The anchor must stay inside the window.
        if (start > a) start = a
        if (end < a) end = a

        // Grow symmetrically until the minimum length is reached.
        if (end - start < floor) {
            val need = floor - (end - start)
            start -= need / 2
            end += need / 2
        }
        // Push back inside the video, keeping the length.
        if (start < 0.0) {
            end = (end - start).coerceAtMost(span)
            start = 0.0
        }
        if (end > span) {
            start = (start - (end - span)).coerceAtLeast(0.0)
            end = span
        }
        if (end - start > ceiling) end = start + ceiling
        return if (end - start >= floor) start to end else null
    }

    /** Breath kept after the last laugh peak so the reaction lands. */
    const val REACTION_TAIL = 2.5

    /** Lead-in kept before the reacted content appears on screen. */
    const val REACTION_LEAD = 0.8

    /**
     * Reaction start: just before the reacted content appears. A scene cut
     * near the proposed start is where the new video enters, so the clip
     * opens a beat before it. Without a cut, a small lead-in is added.
     * A start already well before the cut (host intro/context) is kept.
     */
    fun reactionStart(start: Double, sceneCuts: List<Double>): Double {
        val cut = sceneCuts
            .filter { it in (start - 2.0)..(start + 4.0) }
            .minByOrNull { kotlin.math.abs(it - start) }
        return if (cut != null) {
            (cut - REACTION_LEAD).coerceAtLeast(0.0)
        } else {
            (start - 1.2).coerceAtLeast(0.0)
        }
    }

    /**
     * Reaction end: never stop before the laugh. Measured energy peaks are
     * the laugh/reaction anchor — the end is pushed past every peak that
     * chains from the proposed end (laughter often comes in waves), plus a
     * breath. A scene cut after the last peak is the next segment entering,
     * so the clip ends at that cut instead of bleeding into it.
     */
    fun reactionEnd(
        end: Double,
        energyPeaks: List<Pair<Double, Double>>,
        sceneCuts: List<Double>,
        duration: Double,
        maxEnd: Double
    ): Double {
        val cap = minOf(maxEnd, if (duration > 0) duration else maxEnd)
        var target = end
        var lastPeak: Double? = null
        // Chain peaks: each wave of laughter extends the window for the next.
        for (peak in energyPeaks.map { it.first }.sorted()) {
            if (peak < end - 3.0) continue
            if (peak <= target + 8.0) {
                lastPeak = peak
                target = maxOf(target, peak + REACTION_TAIL)
            } else {
                break
            }
        }
        if (lastPeak == null) {
            // No measured peak: still keep a breath after the proposed end.
            target = end + 1.2
        } else {
            // End at the scene cut that brings the next segment in, when it
            // lands after the laugh but before/just after our padded end.
            val cut = sceneCuts
                .filter { it > lastPeak + REACTION_LEAD && it <= target + 3.0 && it > end }
                .minOrNull()
            if (cut != null) target = cut
        }
        return target.coerceIn(end, cap.coerceAtLeast(end))
    }

    private fun silenceAround(t: Double, silences: List<Pair<Double, Double>>): Pair<Double, Double>? =
        silences.firstOrNull { t >= it.first - 0.5 && t <= it.second + 0.5 }

    private fun silenceBetween(
        from: Double,
        to: Double,
        silences: List<Pair<Double, Double>>
    ): Pair<Double, Double>? = silences
        .filter { it.first >= from - 0.2 && it.second <= to + 0.2 }
        .maxByOrNull { it.second - it.first }

    /**
     * Move a start time back to the first cue of the current sentence, or to the
     * start of a measured pause. Never mid-sentence.
     */
    fun snapStart(
        approx: Double,
        lines: List<TranscriptLine>,
        silences: List<Pair<Double, Double>>,
        duration: Double,
        maxBack: Double = 14.0
    ): Double {
        val span = maxOf(duration, 0.0)
        if (lines.isEmpty()) return approx.coerceIn(0.0, span)

        // Landing inside a pause: the pause itself is the boundary.
        silenceAround(approx, silences)?.let { return it.first.coerceIn(0.0, span) }

        val idx = lines.indexOfLast { it.start <= approx }
        if (idx < 0) return 0.0
        var i = idx
        while (i > 0) {
            val prev = lines[i - 1]
            val cur = lines[i]
            if (endsSentence(prev.text)) break
            if (silenceBetween(prev.end, cur.start, silences) != null) break
            if (cur.start - approx > maxBack) break
            i--
        }
        return lines[i].start.coerceIn(0.0, span)
    }

    /**
     * Move an end time forward until the thought closes, then stop at the pause
     * rather than at an arbitrary timestamp.
     */
    fun snapEnd(
        approx: Double,
        lines: List<TranscriptLine>,
        silences: List<Pair<Double, Double>>,
        duration: Double,
        maxFwd: Double = 16.0
    ): Double {
        val span = maxOf(duration, 0.0)
        if (lines.isEmpty()) return approx.coerceIn(0.0, span)

        // Landing inside a pause: end at the end of that pause, a natural beat.
        silenceAround(approx, silences)?.let { return it.second.coerceIn(0.0, span) }

        var i = lines.indexOfLast { it.start <= approx }.coerceAtLeast(0)
        while (i < lines.size - 1) {
            val cur = lines[i]
            val next = lines[i + 1]
            if (endsSentence(cur.text)) break
            if (silenceBetween(cur.end, next.start, silences) != null) break
            if (next.end - approx > maxFwd) break
            i++
        }

        val lineEnd = lines[i].end
        val nextStart = lines.getOrNull(i + 1)?.start ?: span
        val gap = (nextStart - lineEnd).coerceAtLeast(0.0)

        val measured = silenceBetween(lineEnd, nextStart, silences)
        val end = when {
            measured != null -> measured.first
            gap > 0.35 -> nextStart - PRE_NEXT
            else -> lineEnd + minOf(TAIL, gap)
        }
        return end.coerceIn(0.0, span)
    }
}
