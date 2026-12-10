package com.kamiclip.kaminarich

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Custom prompt, presets, and reaction boundary anchoring. */
class PromptPresetTest {

    @Test
    fun `reaction preset tells AI to keep the laugh`() {
        val t = PromptPresets.REACTION.instruction
        assertTrue(t.contains("ketawa"))
        assertTrue(t.contains("Jangan potong sebelum ketawa"))
        assertEquals(PromptPresets.REACTION, PromptPresets.matching(t))
    }

    @Test
    fun `custom prompt is injected, empty prompt injects nothing`() {
        assertEquals("", PromptPresets.instructionBlock("  "))
        val block = PromptPresets.instructionBlock("ambil momen + ketawa")
        assertTrue(block.contains("ambil momen + ketawa"))
        assertTrue(block.contains("INSTRUKSI KHUSUS PENGGUNA"))
    }

    @Test
    fun `reaction mode detected from user words and category`() {
        assertTrue(PromptPresets.isReactionMode("ambil yang ada ketawanya"))
        assertTrue(PromptPresets.isReactionMode("", "reaction"))
        assertFalse(PromptPresets.isReactionMode("ambil insight bisnis"))
        assertEquals("", PromptPresets.reactionBoundaryRules("ambil insight bisnis"))
        assertTrue(
            PromptPresets.reactionBoundaryRules("video reaction")
                .contains("SEBELUM video/konten yang direaksi tampil")
        )
    }

    @Test
    fun `reaction end extends past laugh peak after proposed end`() {
        // Model wanted to stop at 50, laugh peaks at 53: end must pass it.
        val end = BoundarySnapper.reactionEnd(
            end = 50.0,
            energyPeaks = listOf(53.0 to 0.9),
            sceneCuts = emptyList(),
            duration = 600.0,
            maxEnd = 90.0
        )
        assertEquals(55.5, end, 0.001)
    }

    @Test
    fun `reaction end chains waves of laughter`() {
        val end = BoundarySnapper.reactionEnd(
            end = 50.0,
            energyPeaks = listOf(53.0 to 0.9, 58.0 to 0.8),
            sceneCuts = emptyList(),
            duration = 600.0,
            maxEnd = 90.0
        )
        assertEquals(60.5, end, 0.001)
    }

    @Test
    fun `reaction end stops at scene cut before next segment`() {
        val end = BoundarySnapper.reactionEnd(
            end = 50.0,
            energyPeaks = listOf(53.0 to 0.9),
            sceneCuts = listOf(54.5),
            duration = 600.0,
            maxEnd = 90.0
        )
        assertEquals(54.5, end, 0.001)
    }

    @Test
    fun `reaction end respects hard cap and duration`() {
        val end = BoundarySnapper.reactionEnd(
            end = 50.0,
            energyPeaks = listOf(53.0 to 0.9),
            sceneCuts = emptyList(),
            duration = 600.0,
            maxEnd = 54.0
        )
        assertEquals(54.0, end, 0.001)
    }

    @Test
    fun `reaction start opens before reacted content appears`() {
        // Scene cut at 100 = new video enters; clip opens just before it.
        assertEquals(99.2, BoundarySnapper.reactionStart(101.0, listOf(100.0)), 0.001)
        // No cut nearby: small lead-in.
        assertEquals(98.8, BoundarySnapper.reactionStart(100.0, emptyList()), 0.001)
    }
}
