package com.kamiclip.kaminarich

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Auto cut is measured, not guessed: every scene must come from a real pause in
 * the audio, and the removed time must equal the pauses that were cut.
 */
class AutoCutterTest {

    @Test
    fun `no pauses means one scene covering the whole video`() {
        val plan = AutoCutter.plan(duration = 60.0, silences = emptyList())
        assertEquals(1, plan.scenes.size)
        assertEquals(0.0, plan.scenes[0].start, 0.001)
        assertEquals(60.0, plan.scenes[0].end, 0.001)
        assertEquals(0, plan.pauseCount)
    }

    @Test
    fun `each long pause splits the video into a scene per speech block`() {
        val plan = AutoCutter.plan(
            duration = 30.0,
            silences = listOf(8.0 to 10.0, 18.0 to 20.0)
        )
        assertEquals(3, plan.scenes.size)
        assertEquals(2, plan.pauseCount)
        // Speech blocks: 0-8, 10-18, 20-30, each padded by 0.10 s on both
        // sides but never overlapping its neighbour.
        assertEquals(0.0, plan.scenes[0].start, 0.001)
        assertEquals(8.1, plan.scenes[0].end, 0.001)
        assertEquals(9.9, plan.scenes[1].start, 0.001)
        assertEquals(18.1, plan.scenes[1].end, 0.001)
        assertEquals(19.9, plan.scenes[2].start, 0.001)
        assertEquals(30.0, plan.scenes[2].end, 0.001)
    }

    @Test
    fun `scenes never overlap and never leave the video`() {
        val plan = AutoCutter.plan(
            duration = 40.0,
            silences = listOf(5.0 to 6.0, 12.0 to 13.5, 25.0 to 26.0, 38.0 to 40.0)
        )
        var previousEnd = 0.0
        for (s in plan.scenes) {
            assertTrue("start ${s.start} before previous end $previousEnd", s.start >= previousEnd - 0.001)
            assertTrue("end ${s.end} past duration", s.end <= 40.0 + 0.001)
            assertTrue("negative length", s.end > s.start)
            previousEnd = s.end
        }
    }

    @Test
    fun `short pauses are kept because cutting them clips speech`() {
        val plan = AutoCutter.plan(
            duration = 20.0,
            silences = listOf(9.0 to 9.1, 15.0 to 19.0),
            minGap = 0.30
        )
        // 9.0-9.1 is 0.1 s: below minGap, so it is not a cut point. The tail
        // after the real pause is 1.0 s, below minScene, so it is a blip.
        assertEquals(1, plan.pauseCount)
        assertEquals(1, plan.scenes.size)
        assertEquals(0.0, plan.scenes[0].start, 0.001)
    }

    @Test
    fun `removed seconds match the pauses that were cut`() {
        val plan = AutoCutter.plan(
            duration = 100.0,
            silences = listOf(10.0 to 14.0, 40.0 to 45.0, 70.0 to 72.0)
        )
        val kept = plan.scenes.sumOf { it.duration }
        assertEquals(kept, plan.keptSeconds, 0.01)
        assertEquals(100.0 - kept, plan.removedSeconds, 0.01)
        // 4 + 5 + 2 seconds of pause, minus the pad added back on each side.
        assertTrue(plan.removedSeconds > 5.0)
    }

    @Test
    fun `blips between pauses are dropped instead of becoming scenes`() {
        val plan = AutoCutter.plan(
            duration = 30.0,
            silences = listOf(10.0 to 11.0, 11.5 to 13.0),
            minScene = 1.2
        )
        // 11.0-11.5 is half a second of noise between two pauses.
        assertEquals(2, plan.scenes.size)
    }

    @Test
    fun `scene count is capped so the render stays possible`() {
        val pauses = (1 until 200).map { it * 2.0 to it * 2.0 + 1.0 }
        val plan = AutoCutter.plan(duration = 400.0, silences = pauses, maxScenes = 10)
        assertTrue("got ${plan.scenes.size} scenes", plan.scenes.size <= 10)
        assertTrue(plan.skippedPauses > 0)
    }

    @Test
    fun `zero duration yields nothing instead of a broken scene`() {
        val plan = AutoCutter.plan(duration = 0.0, silences = listOf(1.0 to 2.0))
        assertTrue(plan.scenes.isEmpty())
        assertEquals(0.0, plan.keptSeconds, 0.001)
    }
}
