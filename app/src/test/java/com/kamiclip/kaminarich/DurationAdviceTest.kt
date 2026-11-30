package com.kamiclip.kaminarich

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The AI may recommend a duration, but the recommendation must stay inside what
 * the material can fill. These tests pin the clamp, not the model's opinion.
 */
class DurationAdviceTest {

    private fun clip(start: Double, end: Double, score: Double = 70.0) =
        ClipSegment(
            start = start,
            end = end,
            title = "c",
            reason = "",
            category = "insight",
            score = score
        )

    @Test
    fun `rich material keeps the requested budget`() {
        val clips = listOf(clip(0.0, 30.0), clip(40.0, 70.0), clip(80.0, 110.0))
        val a = DurationAdvice.compute(requested = 60, requestedCount = 3, clips = clips)
        assertEquals(60, a.suggested)
        assertTrue(a.matches)
    }

    @Test
    fun `thin material gets a shorter suggestion`() {
        // 25 s of usable clips against a 90 s request.
        val clips = listOf(clip(0.0, 12.0), clip(20.0, 33.0))
        val a = DurationAdvice.compute(requested = 90, requestedCount = 2, clips = clips)
        assertTrue("suggested ${a.suggested}", a.suggested < 90)
        assertFalse(a.matches)
    }

    @Test
    fun `model suggestion is clamped to what the clips can fill`() {
        val clips = listOf(clip(0.0, 20.0), clip(30.0, 50.0))
        val base = DurationAdvice.compute(requested = 40, requestedCount = 2, clips = clips)
        // The model asks for 300 s from 40 s of material.
        val a = DurationAdvice.fromModel(base, 300, 2, "longer", clips)
        assertTrue("clamped to ${a.suggested}", a.suggested <= 40)
    }

    @Test
    fun `model suggestion below the minimum clip length is raised`() {
        val clips = listOf(clip(0.0, 30.0))
        val base = DurationAdvice.compute(requested = 30, requestedCount = 1, clips = clips)
        val a = DurationAdvice.fromModel(base, 1, 1, "too short", clips)
        assertTrue("suggested ${a.suggested}", a.suggested >= 6)
    }

    @Test
    fun `zero from the model keeps the deterministic advice`() {
        val clips = listOf(clip(0.0, 30.0), clip(40.0, 70.0))
        val base = DurationAdvice.compute(requested = 60, requestedCount = 2, clips = clips)
        val a = DurationAdvice.fromModel(base, 0, 0, "no opinion", clips)
        assertEquals(base.suggested, a.suggested)
        assertEquals("no opinion", a.reason)
    }

    @Test
    fun `choice selects the matching budget`() {
        val clips = listOf(clip(0.0, 10.0))
        val base = DurationAdvice.compute(requested = 120, requestedCount = 2, clips = clips)
        val a = DurationAdvice.fromModel(base, 25, 2, "thin material", clips)
        assertEquals(120, a.seconds(DurationAdvice.Choice.REQUESTED))
        assertEquals(a.suggested, a.seconds(DurationAdvice.Choice.SUGGESTED))
    }

    @Test
    fun `apply trims the total to the chosen seconds`() {
        val clips = listOf(
            clip(0.0, 30.0, 90.0),
            clip(40.0, 70.0, 80.0),
            clip(80.0, 110.0, 70.0)
        )
        val out = DurationAdvice.apply(clips, seconds = 45, count = 3)
        assertTrue("total ${out.sumOf { it.duration }}", out.sumOf { it.duration } <= 45.0)
        assertTrue(out.isNotEmpty())
    }

    @Test
    fun `apply respects the clip count`() {
        val clips = listOf(
            clip(0.0, 10.0, 90.0),
            clip(20.0, 30.0, 80.0),
            clip(40.0, 50.0, 70.0)
        )
        val out = DurationAdvice.apply(clips, seconds = 60, count = 2)
        assertEquals(2, out.size)
    }

    @Test
    fun `apply never returns an empty list`() {
        val clips = listOf(clip(0.0, 30.0))
        val out = DurationAdvice.apply(clips, seconds = 5, count = 1)
        assertEquals(1, out.size)
        assertTrue(out[0].duration <= 5.0 + 0.001)
    }

    @Test
    fun `unlimited count derives a count from the suggestion`() {
        val clips = (0 until 6).map { clip(it * 20.0, it * 20.0 + 15.0) }
        val a = DurationAdvice.compute(requested = 90, requestedCount = 0, clips = clips)
        assertTrue("count ${a.suggestedCount}", a.suggestedCount in 1..24)
    }

    @Test
    fun `no clips keeps the request instead of inventing a budget`() {
        val a = DurationAdvice.compute(requested = 60, requestedCount = 5, clips = emptyList())
        assertEquals(60, a.suggested)
        assertTrue(a.matches)
    }
}
