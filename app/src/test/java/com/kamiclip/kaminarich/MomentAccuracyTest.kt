package com.kamiclip.kaminarich

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Quote anchoring, precise timestamps, and pause-removed speech parts. */
class MomentAccuracyTest {

    private val transcript = """
        [0.0] Halo semuanya selamat datang.
        [12.4] Gue kehilangan uang seratus juta dalam semalam.
        [25.9] Tapi ternyata ada hal yang tidak gue duga sama sekali.
        [3723.5] Ini bagian akhir video yang panjang.
    """.trimIndent()

    @Test
    fun `precise second timestamps parse, including past one hour`() {
        val lines = BoundarySnapper.parseTranscript(transcript, 4000.0)
        assertEquals(4, lines.size)
        assertEquals(12.4, lines[1].start, 0.001)
        assertEquals(3723.5, lines[3].start, 0.001)
    }

    @Test
    fun `legacy minute timestamps still parse`() {
        val lines = BoundarySnapper.parseTranscript("[01:30] Halo dunia.", 200.0)
        assertEquals(90.0, lines[0].start, 0.001)
    }

    @Test
    fun `exact quote anchors to its measured cue time`() {
        val lines = BoundarySnapper.parseTranscript(transcript, 4000.0)
        val hit = BoundarySnapper.findQuote(
            lines, "Gue kehilangan uang seratus juta dalam semalam.", near = 99.0
        )
        assertEquals(12.4, hit!!.start, 0.001)
    }

    @Test
    fun `invented quote does not anchor`() {
        val lines = BoundarySnapper.parseTranscript(transcript, 4000.0)
        assertNull(
            BoundarySnapper.findQuote(lines, "Kalimat ini tidak pernah diucapkan siapa pun.")
        )
    }

    @Test
    fun `speech parts shorten a long pause to a breath`() {
        val clip = ClipSegment(
            start = 10.0, end = 30.0, title = "t", reason = "", score = 1.0,
            category = "insight"
        )
        val parts = AutoCutter.speechParts(clip, listOf(18.0 to 22.0))
        assertEquals(2, parts.size)
        assertEquals(10.0, parts[0].start, 0.001)
        assertEquals(18.15, parts[0].end, 0.001)
        assertEquals(21.85, parts[1].start, 0.001)
        assertEquals(30.0, parts[1].end, 0.001)
        val removed = clip.duration - parts.sumOf { it.duration }
        assertTrue("removed $removed", removed > 3.5)
    }

    @Test
    fun `clip without long pauses stays whole`() {
        val clip = ClipSegment(
            start = 0.0, end = 20.0, title = "t", reason = "", score = 1.0,
            category = "insight"
        )
        assertEquals(1, AutoCutter.speechParts(clip, listOf(5.0 to 5.2)).size)
    }
}
