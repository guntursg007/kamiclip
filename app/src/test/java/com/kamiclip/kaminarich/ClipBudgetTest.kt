package com.kamiclip.kaminarich

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The duration budget is a hard limit, and a clip count of 0 means "no limit":
 * the AI decides how many clips fit. Both rules are enforced here, not in the UI.
 */
class ClipBudgetTest {

    private fun clip(start: Double, end: Double, score: Double, title: String = "c") =
        ClipSegment(
            start = start,
            end = end,
            title = title,
            reason = "",
            category = "insight",
            score = score,
            storyCompleteness = 80,
            hookStrength = 70,
            contextClarity = 75,
            engagement = 70,
            emotionalImpact = 60,
            standaloneQuality = 70,
            qualityStatus = "ok",
            rejectionReasons = ""
        )

    @Test
    fun unlimitedCountKeepsEveryClipThatFitsTheDuration() {
        val candidates = (1..10).map { clip(it * 10.0, it * 10.0 + 5.0, 90.0 - it) }
        val result = ClipBudget.fit(candidates, maxCount = 0, maxTotal = 100.0)
        // 10 clips of 5 s = 50 s, well inside 100 s: nothing is dropped for count.
        assertEquals(10, result.clips.size)
        assertEquals(0, result.dropped)
        assertEquals(50.0, result.totalSeconds, 0.001)
    }

    @Test
    fun unlimitedCountStillHonoursTheDurationLimit() {
        val candidates = (1..10).map { clip(it * 10.0, it * 10.0 + 5.0, 90.0 - it) }
        val result = ClipBudget.fit(candidates, maxCount = 0, maxTotal = 22.0)
        assertTrue("total ${result.totalSeconds} exceeds budget", result.totalSeconds <= 22.0)
        assertEquals(4, result.clips.size)
        assertEquals(6, result.dropped)
    }

    @Test
    fun countLimitStillAppliesWhenSet() {
        val candidates = (1..10).map { clip(it * 10.0, it * 10.0 + 5.0, 90.0 - it) }
        val result = ClipBudget.fit(candidates, maxCount = 3, maxTotal = 1000.0)
        assertEquals(3, result.clips.size)
        assertEquals(7, result.dropped)
    }

    @Test
    fun trimIsUsedWhenAClipWouldOvershootTheBudget() {
        val candidates = listOf(
            clip(0.0, 40.0, 95.0, "long"),
            clip(50.0, 55.0, 90.0, "short")
        )
        val result = ClipBudget.fit(candidates, maxCount = 0, maxTotal = 30.0) { c, remaining ->
            c.copy(end = c.start + remaining)
        }
        assertEquals(1, result.clips.size)
        assertEquals("long", result.clips.first().title)
        assertEquals(30.0, result.clips.first().end - result.clips.first().start, 0.001)
        assertEquals(1, result.dropped)
    }

    @Test
    fun droppedWhenNoCleanTrimExists() {
        val candidates = listOf(clip(0.0, 40.0, 95.0))
        val result = ClipBudget.fit(candidates, maxCount = 0, maxTotal = 10.0) { _, _ -> null }
        assertTrue(result.clips.isEmpty())
        assertEquals(1, result.dropped)
    }

    @Test
    fun clipsComeBackInTimelineOrder() {
        val candidates = listOf(
            clip(100.0, 110.0, 99.0, "late"),
            clip(0.0, 10.0, 50.0, "early")
        )
        val result = ClipBudget.fit(candidates, maxCount = 0, maxTotal = 100.0)
        assertEquals(listOf("early", "late"), result.clips.map { it.title })
    }
}
