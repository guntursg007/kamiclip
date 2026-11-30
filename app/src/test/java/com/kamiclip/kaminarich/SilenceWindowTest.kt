package com.kamiclip.kaminarich

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Videos without subtitles have no sentence edges, so the cut points must come
 * from measured audio pauses. These tests pin the guarantees that make that
 * usable: the anchor stays inside the clip, the clip is long enough, and it
 * never runs past the end of the video.
 */
class SilenceWindowTest {

    private val pauses = listOf(
        5.0 to 6.2,
        14.0 to 15.4,
        28.5 to 30.0,
        44.0 to 45.0
    )

    @Test
    fun windowOpensAtAPauseEndAndClosesAtTheNextPauseStart() {
        val win = BoundarySnapper.silenceWindow(22.0, pauses, 60.0)
        assertNotNull(win)
        val (start, end) = win!!
        assertTrue("start $start should be 15.4", kotlin.math.abs(start - 15.4) < 0.01)
        assertTrue("end $end should be 28.5", kotlin.math.abs(end - 28.5) < 0.01)
    }

    @Test
    fun anchorIsAlwaysInsideTheClip() {
        for (i in 0..120) {
            val t = i * 0.5
            val win = BoundarySnapper.silenceWindow(t, pauses, 60.0) ?: continue
            assertTrue("anchor $t below start ${win.first}", win.first <= t + 0.01)
            assertTrue("anchor $t above end ${win.second}", win.second >= t - 0.01)
        }
    }

    @Test
    fun clipIsNeverShorterThanTheMinimum() {
        for (i in 0..120) {
            val t = i * 0.5
            val win = BoundarySnapper.silenceWindow(t, pauses, 60.0, minLen = 8.0) ?: continue
            assertTrue("length ${win.second - win.first} at $t", win.second - win.first >= 8.0 - 0.01)
        }
    }

    @Test
    fun clipNeverRunsPastTheEndOfTheVideo() {
        val win = BoundarySnapper.silenceWindow(58.0, pauses, 60.0, minLen = 8.0)
        assertNotNull(win)
        assertTrue(win!!.second <= 60.0)
        assertTrue(win.first >= 0.0)
    }

    @Test
    fun clipNeverStartsBeforeZero() {
        val win = BoundarySnapper.silenceWindow(0.5, pauses, 60.0, minLen = 8.0)
        assertNotNull(win)
        assertTrue(win!!.first >= 0.0)
        assertTrue(win.second > win.first)
    }

    @Test
    fun noPausesStillProducesAWindow() {
        val win = BoundarySnapper.silenceWindow(30.0, emptyList(), 60.0, minLen = 8.0)
        assertNotNull(win)
        assertTrue(win!!.second - win.first >= 8.0 - 0.01)
        assertTrue(win.first <= 30.0 && win.second >= 30.0)
    }

    @Test
    fun maximumLengthIsRespected() {
        // Only one pause far away, so the natural window would be huge.
        val win = BoundarySnapper.silenceWindow(30.0, listOf(1.0 to 2.0), 600.0, minLen = 8.0, maxLen = 45.0)
        assertNotNull(win)
        assertTrue("length ${win!!.second - win.first}", win.second - win.first <= 45.0 + 0.01)
    }

    @Test
    fun degenerateDurationReturnsNull() {
        assertNull(BoundarySnapper.silenceWindow(5.0, pauses, 0.0))
    }

    @Test
    fun shortVideoStillGetsAClip() {
        val win = BoundarySnapper.silenceWindow(2.0, emptyList(), 5.0, minLen = 8.0)
        assertNotNull(win)
        assertTrue(win!!.first >= 0.0)
        assertTrue(win.second <= 5.0)
        assertTrue(win.second > win.first)
    }
}
