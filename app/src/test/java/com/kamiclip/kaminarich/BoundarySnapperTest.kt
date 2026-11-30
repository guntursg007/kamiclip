package com.kamiclip.kaminarich

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Proves the boundary rules: a proposed timestamp must land on a sentence edge
 * or a measured pause, never inside a spoken cue.
 */
class BoundarySnapperTest {

    private val transcript = """
        [00:00] Halo semuanya, hari ini kita ngobrol santai.
        [00:06] Gue punya pengalaman menarik waktu itu
        [00:11] kehilangan uang seratus juta dalam semalam.
        [00:18] Awalnya gue pikir semuanya sudah selesai.
        [00:25] Tapi ternyata ada hal yang nggak gue duga sama sekali
        [00:31] dan itu mengubah cara gue melihat risiko.
        [00:39] Jadi begitulah ceritanya.
    """.trimIndent()

    private val duration = 45.0
    private val lines = BoundarySnapper.parseTranscript(transcript, duration)

    @Test
    fun transcriptCuesGetMeasuredEnds() {
        assertEquals(7, lines.size)
        assertEquals(0.0, lines.first().start, 0.001)
        // 7 words at 0.34 s/word, capped by the next cue at 6.0.
        assertEquals(2.38, lines.first().end, 0.001)
        assertEquals(6.0, lines[1].start, 0.001)
        assertEquals(8.04, lines[1].end, 0.001)
    }

    @Test
    fun cueEndNeverOverlapsNextCue() {
        lines.zipWithNext().forEach { (a, b) ->
            assertTrue("cue ${a.text} overlaps", a.end <= b.start + 0.001)
        }
    }

    @Test
    fun sentenceFinalPunctuationDetected() {
        assertTrue(BoundarySnapper.endsSentence("kehilangan uang seratus juta dalam semalam."))
        assertTrue(BoundarySnapper.endsSentence("Tapi ternyata ada hal yang nggak gue duga?"))
        assertFalse(BoundarySnapper.endsSentence("Gue punya pengalaman menarik waktu itu"))
    }

    @Test
    fun startMovesBackToSentenceBeginning() {
        // Model said 9.0, which is in the pause after a finished sentence.
        assertEquals(6.0, BoundarySnapper.snapStart(9.0, lines, emptyList(), duration), 0.001)
    }

    @Test
    fun startKeepsEarlierLineWhenSentenceSpansCues() {
        // 12.0 sits inside "kehilangan uang...", which belongs to the 6.0 sentence.
        assertEquals(6.0, BoundarySnapper.snapStart(12.0, lines, emptyList(), duration), 0.001)
    }

    @Test
    fun endNeverLandsInsideTheNextCue() {
        // Model said 12.0, mid-sentence. Must close the thought, not cut at 12.
        val snapped = BoundarySnapper.snapEnd(12.0, lines, emptyList(), duration)
        assertTrue("too early: $snapped", snapped >= lines[2].end)
        assertTrue("runs into next cue: $snapped", snapped <= lines[3].start)
    }

    @Test
    fun endExtendsAcrossCueBoundaryWithoutPunctuation() {
        // "Tapi ternyata ... sama sekali" has no period, so the next cue must join.
        val snapped = BoundarySnapper.snapEnd(27.0, lines, emptyList(), duration)
        assertTrue("stopped before thought closed: $snapped", snapped >= lines[5].end)
        assertTrue("runs into next cue: $snapped", snapped <= lines[6].start)
    }

    @Test
    fun measuredSilenceIsPreferredOverCueGap() {
        val silences = listOf(17.2 to 18.0, 38.4 to 39.0)
        assertEquals(17.2, BoundarySnapper.snapStart(18.0, lines, silences, duration), 0.001)
        assertEquals(39.0, BoundarySnapper.snapEnd(38.5, lines, silences, duration), 0.001)
    }

    @Test
    fun neverExceedsVideoDuration() {
        val snapped = BoundarySnapper.snapEnd(100.0, lines, emptyList(), duration)
        assertTrue(snapped <= duration)
        assertTrue(snapped > 0.0)
    }

    @Test
    fun emptyTranscriptFallsBackSafely() {
        assertEquals(10.0, BoundarySnapper.snapStart(10.0, emptyList(), emptyList(), 60.0), 0.001)
        assertEquals(10.0, BoundarySnapper.snapEnd(10.0, emptyList(), emptyList(), 60.0), 0.001)
    }

    @Test
    fun startNeverGoesBelowZero() {
        assertEquals(0.0, BoundarySnapper.snapStart(0.5, lines, emptyList(), duration), 0.001)
    }
}
