package com.kamiclip.kaminarich

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Strict mode must deliver the exact count the user asked for, or say honestly
 * how many are missing. It must never invent a clip outside the video.
 */
class StrictSelectorTest {

    private fun clip(start: Double, end: Double, score: Double = 50.0, title: String = "c") =
        ClipSegment(
            start = start,
            end = end,
            title = title,
            reason = "",
            category = "insight",
            score = score
        )

    @Test
    fun `enough clips means exactly the requested count`() {
        val clips = listOf(
            clip(0.0, 10.0, 90.0),
            clip(20.0, 30.0, 80.0),
            clip(40.0, 50.0, 70.0),
            clip(60.0, 70.0, 60.0)
        )
        val r = StrictSelector.enforce(clips, target = 3)
        assertEquals(3, r.clips.size)
        assertEquals(0, r.shortfall)
        // Highest scores win.
        assertTrue(r.clips.any { it.start == 0.0 })
        assertTrue(r.clips.any { it.start == 20.0 })
        assertTrue(r.clips.none { it.start == 60.0 })
    }

    @Test
    fun `moderate overlap is allowed before the count is missed`() {
        val clips = listOf(
            clip(0.0, 20.0, 90.0),
            clip(8.0, 28.0, 80.0),
            clip(100.0, 110.0, 70.0)
        )
        // 8-28 shares 12 of 20 s with 0-20: heavy but not a duplicate.
        val r = StrictSelector.enforce(clips, target = 3)
        assertEquals(3, r.clips.size)
        assertEquals(0, r.shortfall)
    }

    @Test
    fun `near duplicates are not counted as two clips`() {
        val clips = listOf(
            clip(0.0, 20.0, 90.0),
            clip(2.0, 22.0, 80.0),
            clip(100.0, 110.0, 70.0)
        )
        // 2-22 overlaps 0-20 by 90 percent: that is one moment, not two.
        val r = StrictSelector.enforce(clips, target = 3)
        assertEquals(2, r.clips.size)
        assertEquals(1, r.shortfall)
    }

    @Test
    fun `a long clip is split at a real pause to reach the count`() {
        val clips = listOf(clip(0.0, 40.0, 90.0))
        val r = StrictSelector.enforce(
            clips = clips,
            target = 2,
            minLen = 4.0,
            silences = listOf(19.0 to 21.0),
            duration = 40.0
        )
        assertEquals(2, r.clips.size)
        assertEquals(1, r.split)
        assertEquals(0, r.shortfall)
        // Both halves survive the minimum length.
        assertTrue(r.clips.all { it.duration >= 4.0 })
    }

    @Test
    fun `no pause inside means an honest shortfall, not a fake clip`() {
        val clips = listOf(clip(0.0, 40.0, 90.0))
        val r = StrictSelector.enforce(
            clips = clips,
            target = 3,
            minLen = 4.0,
            silences = emptyList(),
            duration = 40.0
        )
        assertEquals(1, r.clips.size)
        assertEquals(2, r.shortfall)
    }

    @Test
    fun `target zero keeps everything and reports no shortfall`() {
        val clips = listOf(clip(0.0, 10.0), clip(20.0, 30.0))
        val r = StrictSelector.enforce(clips, target = 0)
        assertEquals(2, r.clips.size)
        assertEquals(0, r.shortfall)
    }

    @Test
    fun `empty input reports the whole target as missing`() {
        val r = StrictSelector.enforce(emptyList(), target = 5)
        assertTrue(r.clips.isEmpty())
        assertEquals(5, r.shortfall)
    }

    @Test
    fun `clips are clamped to the video length`() {
        val clips = listOf(clip(0.0, 50.0), clip(60.0, 90.0))
        val r = StrictSelector.enforce(clips, target = 2, duration = 45.0)
        assertTrue(r.clips.all { it.end <= 45.0 + 0.001 })
        assertTrue(r.clips.all { it.start >= 0.0 })
    }

    @Test
    fun `result is ordered by time`() {
        val clips = listOf(
            clip(50.0, 60.0, 60.0),
            clip(0.0, 10.0, 90.0),
            clip(20.0, 30.0, 80.0)
        )
        val r = StrictSelector.enforce(clips, target = 3)
        assertEquals(r.clips.sortedBy { it.start }, r.clips)
    }
}
