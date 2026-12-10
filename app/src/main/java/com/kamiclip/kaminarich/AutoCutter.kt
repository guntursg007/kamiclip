package com.kamiclip.kaminarich

/**
 * Auto cut: removes every measured pause and keeps only the speech blocks.
 *
 * This is not an LLM guess. The pauses come from ffmpeg `silencedetect` on the
 * real audio track, so the cut points are measured. The result is a plan of
 * scenes that, concatenated, play back with the dead air gone.
 *
 * Pure logic: no Android, no ffmpeg, so it is unit-testable.
 */
object AutoCutter {

    data class Plan(
        val scenes: List<ClipSegment>,
        val pauseCount: Int,
        val removedSeconds: Double,
        val keptSeconds: Double,
        /** Pauses left in because there were more pauses than scenes allowed. */
        val skippedPauses: Int = 0
    )

    /**
     * [minGap] is the shortest pause worth cutting: anything shorter is normal
     * breathing between words, and cutting it makes speech sound clipped.
     * [minScene] drops blips that are only noise between two pauses.
     * [pad] keeps a little air on each side so consonants are not clipped.
     */
    fun plan(
        duration: Double,
        silences: List<Pair<Double, Double>>,
        minScene: Double = 1.2,
        minGap: Double = 0.30,
        pad: Double = 0.10,
        maxScenes: Int = 60,
        label: (Int) -> String = { i -> "Scene ${i + 1}" }
    ): Plan {
        if (duration <= 0) return Plan(emptyList(), 0, 0.0, 0.0)

        // Only pauses long enough to be worth cutting.
        val eligible = silences
            .filter { it.second > it.first }
            .map { it.first.coerceIn(0.0, duration) to it.second.coerceIn(0.0, duration) }
            .filter { it.second - it.first >= minGap }

        // Every pause cannot always be cut: N pauses make N+1 scenes, and each
        // scene is a separate file. Keep the longest pauses and let the short
        // ones stay, so the output stays renderable instead of exploding.
        val limit = maxScenes.coerceAtLeast(1)
        val ranked = eligible.sortedByDescending { it.second - it.first }
        val cutSet = ranked.take((limit - 1).coerceAtLeast(0)).toSet()
        val skipped = (eligible.size - cutSet.size).coerceAtLeast(0)
        val cuts = eligible.filter { it in cutSet }.sortedBy { it.first }

        // Speech is everything the pauses do not cover.
        val speech = mutableListOf<Pair<Double, Double>>()
        var cursor = 0.0
        for (c in cuts) {
            if (c.first > cursor) speech.add(cursor to c.first)
            cursor = maxOf(cursor, c.second)
        }
        if (cursor < duration) speech.add(cursor to duration)

        // A block shorter than minScene is a blip between two pauses, not speech.
        val blocks = speech.filter { it.second - it.first >= minScene }
        if (blocks.isEmpty()) return Plan(emptyList(), cuts.size, 0.0, 0.0, skipped)

        // Pad each block, but never let neighbours overlap or leave the video.
        val scenes = mutableListOf<ClipSegment>()
        blocks.forEachIndexed { i, b ->
            val prevEnd = blocks.getOrNull(i - 1)?.second
            val nextStart = blocks.getOrNull(i + 1)?.first
            var start = (b.first - pad).coerceAtLeast(0.0)
            var end = (b.second + pad).coerceAtMost(duration)
            if (prevEnd != null) start = start.coerceAtLeast(prevEnd)
            if (nextStart != null) end = end.coerceAtMost(nextStart)
            if (end - start < 0.2) return@forEachIndexed
            scenes.add(
                ClipSegment(
                    start = start,
                    end = end,
                    title = label(i),
                    reason = "",
                    score = 100.0 - i * 0.01,
                    category = "scene",
                    // Measured, not scored by a model: the story gates do not apply.
                    qualityStatus = "ok"
                )
            )
        }
        if (scenes.isEmpty()) return Plan(emptyList(), cuts.size, 0.0, 0.0, skipped)

        val kept = scenes.sumOf { it.duration }
        return Plan(
            scenes = scenes,
            pauseCount = cuts.size,
            removedSeconds = (duration - kept).coerceAtLeast(0.0),
            keptSeconds = kept,
            skippedPauses = skipped
        )
    }
    /**
     * Speech parts inside one chosen clip, for the pause-removed render.
     * A pause longer than [minGap] is shortened to [keep] seconds of air
     * (0.15 s each side) instead of vanishing, so speech does not sound
     * clipped. Concept follows auto-editor's margin padding (Unlicense),
     * reimplemented here.
     */
    fun speechParts(
        clip: ClipSegment,
        silences: List<Pair<Double, Double>>,
        minGap: Double = 0.45,
        keep: Double = 0.30
    ): List<ClipSegment> {
        val cuts = silences
            .filter { it.second > clip.start && it.first < clip.end }
            .map { maxOf(it.first, clip.start) to minOf(it.second, clip.end) }
            .filter { it.second - it.first >= minGap }
            .sortedBy { it.first }
        if (cuts.isEmpty()) return listOf(clip)
        val parts = mutableListOf<ClipSegment>()
        var cursor = clip.start
        for (c in cuts) {
            val end = (c.first + keep / 2).coerceAtMost(clip.end)
            if (end - cursor >= 0.25) parts.add(clip.copy(start = cursor, end = end))
            cursor = maxOf(cursor, (c.second - keep / 2).coerceAtLeast(clip.start))
        }
        if (clip.end - cursor >= 0.25) parts.add(clip.copy(start = cursor, end = clip.end))
        return parts.ifEmpty { listOf(clip) }
    }


}
