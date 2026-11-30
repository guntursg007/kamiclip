package com.kamiclip.kaminarich

/**
 * Strict mode: the user asked for N clips, so the result must be exactly N.
 *
 * The normal pipeline treats N as a ceiling and can return fewer when the
 * material is thin. Strict mode refuses to under-deliver: if there are not
 * enough non-overlapping clips, it relaxes the overlap rule, then splits the
 * longest clips at a measured pause. It never invents time that is not in the
 * video, and it reports an honest shortfall when even that is impossible.
 *
 * Pure logic: no Android, so it is unit-testable.
 */
object StrictSelector {

    data class Result(
        val clips: List<ClipSegment>,
        val shortfall: Int,
        val split: Int
    )

    /**
     * [minLen] is the shortest clip worth keeping; [silences] are the measured
     * pauses used to split a long clip in a natural place.
     */
    fun enforce(
        clips: List<ClipSegment>,
        target: Int,
        minLen: Double = 4.0,
        silences: List<Pair<Double, Double>> = emptyList(),
        duration: Double = 0.0
    ): Result {
        if (target <= 0) return Result(clips.sortedBy { it.start }, 0, 0)
        if (clips.isEmpty()) return Result(emptyList(), target, 0)

        // Pass 1: best clips, no meaningful overlap.
        val kept = mutableListOf<ClipSegment>()
        for (c in clips.sortedByDescending { it.score }) {
            if (kept.size >= target) break
            if (kept.any { overlapRatio(c, it) > 0.2 }) continue
            kept.add(c)
        }

        // Pass 2: allow heavy overlap before giving up on the count.
        if (kept.size < target) {
            for (c in clips.sortedByDescending { it.score }) {
                if (kept.size >= target) break
                if (kept.any { it.start == c.start && it.end == c.end }) continue
                if (kept.any { overlapRatio(c, it) > 0.6 }) continue
                kept.add(c)
            }
        }

        // Pass 3: split the longest clips at a real pause.
        var splits = 0
        if (kept.size < target) {
            val order = kept.sortedByDescending { it.duration }.toMutableList()
            for (c in order) {
                if (kept.size >= target) break
                if (c.duration < minLen * 2) continue
                val at = splitPoint(c, silences) ?: continue
                if (at - c.start < minLen || c.end - at < minLen) continue
                kept.remove(c)
                kept.add(c.copy(end = at, title = c.title))
                kept.add(
                    c.copy(
                        start = at,
                        title = c.title.ifBlank { "Part" } + " (2)"
                    )
                )
                splits++
            }
        }

        val sorted = kept.sortedBy { it.start }
        val shortfall = (target - sorted.size).coerceAtLeast(0)
        val bounded = if (duration > 0) {
            sorted.map { it.copy(start = it.start.coerceIn(0.0, duration), end = it.end.coerceIn(0.0, duration)) }
                .filter { it.end - it.start >= 1.0 }
        } else {
            sorted
        }
        return Result(bounded, shortfall, splits)
    }

    /**
     * The measured pause closest to the middle of the clip. Cutting at silence
     * keeps both halves understandable; cutting mid-word does not.
     */
    private fun splitPoint(c: ClipSegment, silences: List<Pair<Double, Double>>): Double? {
        val mid = (c.start + c.end) / 2
        val inside = silences.filter { it.first > c.start && it.second < c.end }
        if (inside.isEmpty()) return null
        val hit = inside.minByOrNull { kotlin.math.abs((it.first + it.second) / 2 - mid) }
            ?: return null
        return (hit.first + hit.second) / 2
    }

    private fun overlapRatio(a: ClipSegment, b: ClipSegment): Double {
        val inter = maxOf(0.0, minOf(a.end, b.end) - maxOf(a.start, b.start))
        val shortest = minOf(a.duration, b.duration).coerceAtLeast(0.001)
        return inter / shortest
    }
}
