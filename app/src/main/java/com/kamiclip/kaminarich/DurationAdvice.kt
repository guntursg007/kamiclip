package com.kamiclip.kaminarich

/**
 * What the AI recommends before rendering, and how the user answers it.
 *
 * The user asks for a budget ("60 s, 5 clips"). The audit looks at what the
 * analysis actually produced and answers one question: is that budget realistic
 * for this video, or would a different total give better clips?
 *
 * Pure logic: no Android, so it is unit-testable.
 */
object DurationAdvice {

    enum class Choice {
        /** Render exactly what the user typed. */
        REQUESTED,

        /** Render the AI's recommended total. */
        SUGGESTED
    }

    /**
     * [requested] is the user's total seconds. [requestedCount] is the clip count
     * (0 = unlimited). [clips] are the clips the analysis produced.
     */
    data class Advice(
        val requested: Int,
        val suggested: Int,
        val requestedCount: Int,
        val suggestedCount: Int,
        val reason: String,
        /** True when the suggestion is close enough that nothing needs to change. */
        val matches: Boolean
    ) {
        fun seconds(choice: Choice): Int =
            if (choice == Choice.SUGGESTED) suggested else requested

        fun count(choice: Choice): Int =
            if (choice == Choice.SUGGESTED) suggestedCount else requestedCount
    }

    /**
     * Deterministic recommendation. The model's opinion is folded in by
     * [fromModel]; this function is the fallback and the sanity clamp, so a
     * nonsense suggestion can never reach the renderer.
     */
    fun compute(
        requested: Int,
        requestedCount: Int,
        clips: List<ClipSegment>,
        minClip: Double = 6.0,
        maxClip: Double = 90.0
    ): Advice {
        val total = clips.sumOf { it.duration }
        val usable = clips.filter { it.duration >= minClip }
        val count = if (requestedCount > 0) requestedCount else usable.size.coerceAtLeast(1)
        val avg = if (clips.isEmpty()) 0.0 else total / clips.size

        // What the material can actually fill: every usable clip, capped per clip.
        val capacity = usable.sumOf { it.duration.coerceAtMost(maxClip) }
        val suggested = when {
            clips.isEmpty() -> requested
            // Material is thin: do not force the user's budget, it would stretch clips.
            capacity < requested * 0.75 -> capacity
            // Material is rich and the user asked for very long clips.
            avg > maxClip -> (count * maxClip).coerceAtMost(capacity)
            else -> requested
        }.toInt().coerceAtLeast(minClip.toInt())

        val suggestedCount = if (requestedCount > 0) {
            requestedCount
        } else {
            (suggested / avg.coerceAtLeast(minClip)).toInt().coerceIn(1, 24)
        }

        val matches = kotlin.math.abs(suggested - requested) <= (requested * 0.10).coerceAtLeast(3.0)
        return Advice(
            requested = requested,
            suggested = if (matches) requested else suggested,
            requestedCount = requestedCount,
            suggestedCount = suggestedCount,
            reason = "",
            matches = matches
        )
    }

    /**
     * Folds the model's own recommendation in, but keeps it inside what the
     * material can support. A model that answers "300 s" for 40 s of usable
     * speech must not be obeyed.
     */
    fun fromModel(
        base: Advice,
        modelSeconds: Int,
        modelCount: Int,
        modelReason: String,
        clips: List<ClipSegment>,
        minClip: Double = 6.0,
        maxClip: Double = 90.0
    ): Advice {
        if (modelSeconds <= 0) return base.copy(reason = modelReason.take(400))
        val capacity = clips.filter { it.duration >= minClip }
            .sumOf { it.duration.coerceAtMost(maxClip) }
        val ceiling = if (capacity > 0) capacity else base.requested.toDouble()
        val clamped = modelSeconds.toDouble().coerceIn(minClip, ceiling).toInt()
        val matches = kotlin.math.abs(clamped - base.requested) <=
                (base.requested * 0.10).coerceAtLeast(3.0)
        return base.copy(
            suggested = if (matches) base.requested else clamped,
            suggestedCount = if (modelCount > 0) modelCount else base.suggestedCount,
            reason = modelReason.take(400),
            matches = matches
        )
    }

    /**
     * Applies a choice to the clip list: trims or drops clips until the total
     * fits [seconds]. Never invents clips; only shortens what exists.
     */
    fun apply(
        clips: List<ClipSegment>,
        seconds: Int,
        count: Int,
        minClip: Double = 4.0
    ): List<ClipSegment> {
        if (clips.isEmpty()) return clips
        val limited = count > 0
        val kept = mutableListOf<ClipSegment>()
        var total = 0.0
        for (c in clips.sortedByDescending { it.score }) {
            if (limited && kept.size >= count) continue
            val remaining = seconds - total
            if (remaining < minClip) continue
            val fitted = if (c.duration <= remaining) c else c.copy(end = c.start + remaining)
            if (fitted.duration < minClip) continue
            kept.add(fitted)
            total += fitted.duration
        }
        if (kept.isEmpty()) {
            // Never return nothing: keep the shortest clip, capped.
            val best = clips.minByOrNull { it.duration } ?: return clips
            val capped = if (best.duration > seconds) {
                best.copy(end = best.start + seconds)
            } else {
                best
            }
            return listOf(capped)
        }
        return kept.sortedBy { it.start }
    }
}
