package com.kamiclip.kaminarich

/**
 * Hard budget enforcement. The user sets a duration limit and optionally a clip
 * count. A limit of 0 means "no limit": the AI decides how many clips fit.
 *
 * Pure logic: no Android, no ffmpeg, so it is unit-testable.
 */
object ClipBudget {

    data class Result(
        val clips: List<ClipSegment>,
        val dropped: Int,
        val totalSeconds: Double
    )

    /**
     * [maxCount] <= 0 means unlimited: only the total seconds are enforced.
     * [trim] receives a clip and the seconds still available, and returns a
     * shortened clip that ends on a real sentence edge, or null when no clean
     * trim exists. A clip is never shortened mid-sentence.
     */
    fun fit(
        candidates: List<ClipSegment>,
        maxCount: Int,
        maxTotal: Double,
        minClip: Double = 4.0,
        trim: (ClipSegment, Double) -> ClipSegment? = { c, _ -> c }
    ): Result {
        val kept = mutableListOf<ClipSegment>()
        var total = 0.0
        var dropped = 0
        val limited = maxCount > 0

        for (c in candidates.sortedByDescending { it.score }) {
            if (limited && kept.size >= maxCount) {
                dropped++
                continue
            }
            val remaining = maxTotal - total
            if (remaining < minClip) {
                dropped++
                continue
            }
            val dur = c.end - c.start
            val fitted = if (dur <= remaining) c else trim(c, remaining)
            if (fitted == null || fitted.end - fitted.start < minClip) {
                dropped++
                continue
            }
            kept.add(fitted)
            total += fitted.end - fitted.start
        }
        return Result(kept.sortedBy { it.start }, dropped, total)
    }
}
