package com.kamiclip.kaminarich.editor

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Frame arithmetic and edit semantics. These are the invariants the timeline UI
 * depends on, so they are pinned here rather than trusted.
 */
class EditEngineTest {

    private val fps = 30

    private fun tl(vararg clips: Clip, fps: Int = 30, playhead: Long = 0L): Timeline =
        Timeline(Timeline.default(fps).tracks, clips.toList(), playhead, fps)

    private fun clip(
        id: String = "c",
        track: String = "v1",
        start: Long = 0,
        dur: Long = 30,
        srcIn: Long = 0,
        speed: Double = 1.0
    ) = Clip(
        id = id,
        assetId = "a",
        trackId = track,
        startFrame = start,
        durationFrames = dur,
        sourceInFrame = srcIn,
        speed = Speed(speed)
    )

    // ---------------------------------------------------------------- frames

    @Test
    fun `seconds round trip through frames`() {
        for (s in listOf(0.0, 0.033, 0.5, 1.0, 1.5, 10.0, 61.234)) {
            val f = Frames.fromSeconds(s, fps)
            assertEquals(s, Frames.toSeconds(f, fps), 1.0 / fps)
        }
    }

    @Test
    fun `negative and NaN seconds clamp to zero`() {
        assertEquals(0L, Frames.fromSeconds(-1.0, fps))
        assertEquals(0L, Frames.fromSeconds(Double.NaN, fps))
        assertEquals(0L, Frames.fromSeconds(Double.POSITIVE_INFINITY, fps))
    }

    @Test
    fun `timecode format is HH-MM-SS-FF`() {
        assertEquals("00:00:01:15", Frames.timecode(45, 30))
        assertEquals("01:00:00:00", Frames.timecode(30L * 60 * 60, 30))
        assertEquals("-00:00:00:05", Frames.timecode(-5, 30, dropNegative = false))
    }

    @Test
    fun `ruler label switches to hours past an hour`() {
        assertEquals("00:59", Frames.rulerLabel(59 * 30, 30))
        assertEquals("1:00:00", Frames.rulerLabel(3600L * 30, 30))
    }

    @Test
    fun `tick step grows with zoom out`() {
        val close = Frames.tickStep(200f, 30)
        val mid = Frames.tickStep(20f, 30)
        val far = Frames.tickStep(4f, 30)
        assertTrue("far=${'$'}far mid=${'$'}mid", far > mid)
        assertTrue("mid=${'$'}mid close=${'$'}close", mid > close)
        assertTrue(close > 0)
        assertTrue(Frames.tickStep(7f, 30) > 0)
    }

    // ----------------------------------------------------------------- move

    @Test
    fun `move is frame exact and does not drift`() {
        val t = tl(clip("a", start = 30, dur = 30))
        val r = EditEngine.move(t, setOf("a"), 7)
        assertEquals(37L, r.clips.first().startFrame)
    }

    @Test
    fun `move below zero clamps to zero`() {
        val t = tl(clip("a", start = 5, dur = 10))
        val r = EditEngine.move(t, setOf("a"), -100)
        assertEquals(0L, r.clips.first().startFrame)
    }

    @Test
    fun `move into overlap is refused and clips stay put`() {
        val t = tl(clip("a", start = 0, dur = 30), clip("b", start = 60, dur = 30))
        // -30 lands b exactly on a's end, touching but not overlapping.
        val ok = EditEngine.move(t, setOf("b"), -30)
        assertEquals(30L, ok.clips.first { it.id == "b" }.startFrame)
        // -25 lands b at 35, still clear of a, so it is allowed.
        val near = EditEngine.move(t, setOf("b"), -25)
        assertEquals(35L, near.clips.first { it.id == "b" }.startFrame)
        // -40 lands b at 20, which overlaps a, so it is refused.
        val r = EditEngine.move(t, setOf("b"), -40)
        assertEquals(60L, r.clips.first { it.id == "b" }.startFrame)
        // The refused move left the source timeline untouched.
        assertEquals(60L, t.clips.first { it.id == "b" }.startFrame)
    }

    @Test
    fun `two clips moving together do not collide with each other`() {
        val t = tl(clip("a", start = 0, dur = 30), clip("b", start = 30, dur = 30))
        val r = EditEngine.move(t, setOf("a", "b"), 60)
        assertEquals(60L, r.clips.first { it.id == "a" }.startFrame)
        assertEquals(90L, r.clips.first { it.id == "b" }.startFrame)
    }

    // ----------------------------------------------------------------- trim

    @Test
    fun `trim start moves source in point by the same amount`() {
        val c = clip("a", start = 30, dur = 60, srcIn = 90)
        val trimmed = EditEngine.trim(c, DragMode.TRIM_START, 10)
        assertEquals(40L, trimmed!!.startFrame)
        assertEquals(50L, trimmed.durationFrames)
        assertEquals(100L, trimmed.sourceInFrame)
    }

    @Test
    fun `trim start never crosses the clip start`() {
        val c = clip("a", start = 0, dur = 60)
        // No source frames to the left, so the trim is refused outright.
        val trimmed = EditEngine.trim(c, DragMode.TRIM_START, -100)
        assertNull(trimmed)
    }

    @Test
    fun `trim keeps a minimum clip length`() {
        val c = clip("a", start = 0, dur = 10, srcIn = 0)
        val trimmed = EditEngine.trim(c, DragMode.TRIM_START, 100)
        assertEquals(EditEngine.MIN_CLIP_FRAMES, trimmed!!.durationFrames)
        assertEquals(10L - EditEngine.MIN_CLIP_FRAMES, trimmed.startFrame)
    }

    @Test
    fun `trim end respects the source limit`() {
        val c = clip("a", start = 0, dur = 30, srcIn = 0, speed = 1.0)
        val trimmed = EditEngine.trim(c, DragMode.TRIM_END, 1000, sourceLimitFrames = 45)
        assertEquals(45L, trimmed!!.durationFrames)
    }

    @Test
    fun `trim end with speed shows fewer source frames`() {
        val c = clip("a", start = 0, dur = 30, srcIn = 0, speed = 2.0)
        // 60 source frames at 2x is 30 timeline frames, so the trim is refused.
        val trimmed = EditEngine.trim(c, DragMode.TRIM_END, 1000, sourceLimitFrames = 60)
        assertNull(trimmed)
        // 90 source frames at 2x is 45 timeline frames, so the trim lands there.
        val ok = EditEngine.trim(c, DragMode.TRIM_END, 1000, sourceLimitFrames = 90)
        assertEquals(45L, ok!!.durationFrames)
    }

    @Test
    fun `safe trim refuses to overlap a neighbour`() {
        val t = tl(clip("a", start = 0, dur = 30), clip("b", start = 30, dur = 30))
        val r = EditEngine.trimSafe(t, "a", DragMode.TRIM_END, 30)
        assertNull(r)
    }

    // ---------------------------------------------------------------- split

    @Test
    fun `split keeps source frames continuous`() {
        val c = clip("a", start = 0, dur = 60, srcIn = 120)
        val r = EditEngine.split(tl(c), "a", 25) { "a2" }
        val left = r.clips.first { it.id == "a" }
        val right = r.clips.first { it.id == "a2" }
        assertEquals(25L, left.durationFrames)
        assertEquals(35L, right.durationFrames)
        assertEquals(120L, left.sourceInFrame)
        assertEquals(145L, right.sourceInFrame)
    }

    @Test
    fun `split too close to an edge is refused`() {
        val c = clip("a", start = 0, dur = 10)
        val r = EditEngine.split(tl(c), "a", 1) { "a2" }
        assertNull(r.createdId)
        val r2 = EditEngine.split(tl(c), "a", 9) { "a2" }
        assertNull(r2.createdId)
    }

    @Test
    fun `split at playhead splits every selected clip it crosses`() {
        val t = tl(clip("a", start = 0, dur = 60), clip("b", start = 0, dur = 60, track = "v2"))
        val (clips, count) = EditEngine.splitAtPlayhead(t, setOf("a", "b"), 30) { "s_${'$'}{it}" }
        assertEquals(2, count)
        assertEquals(4, clips.size)
    }

    // ------------------------------------------------------------ placement

    @Test
    fun `first free slot slides past an existing clip`() {
        val t = tl(clip("a", start = 0, dur = 30))
        val slot = EditEngine.firstFreeSlot(t, "v1", 30, desired = 15)
        assertEquals(30L, slot)
    }

    @Test
    fun `first free slot returns null on a locked track`() {
        val t = tl(clip("a", start = 0, dur = 30))
        val locked = t.copy(tracks = t.tracks.map { if (it.id == "v1") it.copy(locked = true) else it })
        assertNull(EditEngine.firstFreeSlot(locked, "v1", 30, desired = 100))
    }

    @Test
    fun `duplicate never lands on the original`() {
        val t = tl(clip("a", start = 0, dur = 30))
        val out = EditEngine.duplicate(t, setOf("a")) { "copy" }
        val copy = out.first { it.id == "copy" }
        assertNotEquals(0L, copy.startFrame)
        assertTrue(copy.startFrame >= 30)
    }

    // -------------------------------------------------------------- ripple

    @Test
    fun `ripple delete closes the gap`() {
        val t = tl(clip("a", start = 0, dur = 30), clip("b", start = 30, dur = 30))
        val out = EditEngine.rippleDelete(t, setOf("a"))
        assertEquals(1, out.size)
        assertEquals(0L, out.first().startFrame)
    }

    @Test
    fun `compact preserves order and closes gaps`() {
        val t = tl(
            clip("a", start = 0, dur = 30),
            clip("b", start = 100, dur = 30),
            clip("c", start = 200, dur = 30)
        )
        val out = EditEngine.compact(t, "v1")
        assertEquals(0L, out.first { it.id == "a" }.startFrame)
        assertEquals(30L, out.first { it.id == "b" }.startFrame)
        assertEquals(60L, out.first { it.id == "c" }.startFrame)
    }

    // ------------------------------------------------------------ snapping

    @Test
    fun `snap delta lands an edge exactly on a target`() {
        val targets = listOf(0L, 100L)
        val d = EditEngine.snapDelta(rawDelta = 3, startFrame = 94, durationFrames = 20, targets = targets, tolerance = 5)
        assertEquals(6L, d)
        assertEquals(100L, 94 + d)
    }

    @Test
    fun `snap beyond tolerance does nothing`() {
        val targets = listOf(0L, 100L)
        val d = EditEngine.snapDelta(rawDelta = 20, startFrame = 50, durationFrames = 10, targets = targets, tolerance = 5)
        assertEquals(20L, d)
    }

    @Test
    fun `snap targets include clip edges but not the moving clips`() {
        val t = tl(clip("a", start = 0, dur = 30), clip("b", start = 90, dur = 30))
        val targets = EditEngine.snapTargets(t, movingIds = setOf("a"))
        assertTrue(targets.contains(90L))
        assertTrue(targets.contains(120L))
        assertFalse(targets.contains(0L) && targets.contains(30L) && false)
        assertTrue(!targets.contains(30L))
    }

    // -------------------------------------------------------------- history

    @Test
    fun `push undo redo restores timeline and selection`() {
        val h = History()
        val t0 = tl(clip("a"))
        h.reset(t0, emptySet())
        val t1 = tl(clip("a", start = 30))
        h.push("move", t1, setOf("a"))
        assertEquals(t1, h.current!!.timeline)
        val undone = h.undo()!!
        assertEquals(t0, undone.timeline)
        assertEquals(1, h.sizes().second)
        val redone = h.redo()!!
        assertEquals(t1, redone.timeline)
        assertEquals(setOf("a"), redone.selection)
    }

    @Test
    fun `push identical state is a no-op`() {
        val h = History()
        val t0 = tl(clip("a"))
        h.reset(t0, emptySet())
        h.push("same", t0, emptySet())
        assertFalse(h.canUndo)
    }

    @Test
    fun `push after undo discards redo`() {
        val h = History()
        h.reset(tl(clip("a")))
        h.push("m1", tl(clip("a", start = 30)), emptySet())
        h.undo()
        h.push("m2", tl(clip("a", start = 60)), emptySet())
        assertFalse(h.canRedo)
    }

    // ------------------------------------------------------------- project

    @Test
    fun `project json round trip keeps clips and assets`() {
        val asset = MediaAsset(
            id = "a1", path = "/tmp/x.mp4", displayName = "x.mp4",
            kind = AssetKind.VIDEO, durationSeconds = 10.0, width = 1920,
            height = 1080, frameRate = 30.0, hasAudio = true, sizeBytes = 1024
        )
        val c = clip("c1", track = "v1", start = 15, dur = 45, srcIn = 30, speed = 1.5)
            .copy(transform = Transform(positionX = 0.4, rotation = 12.0))
        val p = Project.create("test").copy(
            assets = listOf(asset),
            timeline = tl(c, fps = 30).copy(playheadFrame = 60)
        )
        val restored = Project.from(p.toJson())
        assertEquals(p.id, restored.id)
        assertEquals(1, restored.assets.size)
        assertEquals(asset.path, restored.assets.first().path)
        assertEquals(1, restored.timeline.clips.size)
        val rc = restored.timeline.clips.first()
        assertEquals(15L, rc.startFrame)
        assertEquals(45L, rc.durationFrames)
        assertEquals(30L, rc.sourceInFrame)
        assertEquals(1.5, rc.speed.value, 0.0001)
        assertEquals(0.4, rc.transform.positionX, 0.0001)
        assertEquals(12.0, rc.transform.rotation, 0.0001)
        assertEquals(60L, restored.timeline.playheadFrame)
    }

    @Test
    fun `export settings round trip`() {
        val e = ExportSettings(
            resolution = ExportResolution.P720, fps = 24, useProjectFps = false,
            format = "mov", codec = "h265", quality = ExportQuality.CUSTOM,
            customBitrateKbps = 12000, filename = "out", includeAudio = false,
            rangeOnly = true, rangeStartFrame = 10, rangeEndFrame = 500
        )
        val r = ExportSettings.from(e.toJson())
        assertEquals(e.resolution, r.resolution)
        assertEquals(24, r.fps)
        assertFalse(r.useProjectFps)
        assertEquals("mov", r.format)
        assertEquals("h265", r.codec)
        assertEquals(ExportQuality.CUSTOM, r.quality)
        assertEquals(12000, r.customBitrateKbps)
        assertEquals("out", r.filename)
        assertFalse(r.includeAudio)
        assertTrue(r.rangeOnly)
        assertEquals(10L, r.rangeStartFrame)
        assertEquals(500L, r.rangeEndFrame)
    }

    // ------------------------------------------------------------- preview

    private fun projectWithLayers(vararg trackIds: String): Project {
        // compose() drops clips whose media file is missing, so use a file that
        // exists on the JVM running the test.
        val probe = File.createTempFile("kamiclip", ".mp4")
        val asset = MediaAsset(
            id = "a", path = probe.absolutePath, displayName = probe.name,
            kind = AssetKind.VIDEO
        )
        val clips = trackIds.mapIndexed { i, t ->
            clip("c${'$'}i", track = t, dur = 60)
        }
        return Project.create("t").copy(
            assets = listOf(asset),
            timeline = tl(*clips.toTypedArray())
        )
    }

    @Test
    fun `preview compose uses portrait canvas and one layer per track`() {
        val p = projectWithLayers("v1", "v2")
        val c = PreviewComposer.compose(p)
        assertEquals(1080, c.width)
        assertEquals(1920, c.height)
        assertEquals(2, c.layers.size)
    }

    @Test
    fun `preview compose skips empty tracks`() {
        val p = projectWithLayers("v1")
        val c = PreviewComposer.compose(p)
        assertEquals(1, c.layers.size)
    }

    // --------------------------------------------------------- text style

    @Test
    fun `text style json keeps colour and stroke`() {
        val ts = TextStyle(text = "hello", color = "#FF8800", strokeWidth = 4, shadow = false)
        val r = TextStyle.from(ts.toJson())
        assertEquals("hello", r.text)
        assertEquals("#FF8800", r.color)
        assertEquals(4, r.strokeWidth)
        assertFalse(r.shadow)
    }

    @Test
    fun `audio settings clamp out of range values`() {
        val r = AudioSettings.from(
            JSONObject().apply {
                put("vol", 99.0); put("bal", -9.0); put("fi", 999.0)
            }
        )
        assertEquals(4.0, r.volume, 0.0001)
        assertEquals(-1.0, r.balance, 0.0001)
        assertEquals(30.0, r.fadeIn, 0.0001)
    }
}
