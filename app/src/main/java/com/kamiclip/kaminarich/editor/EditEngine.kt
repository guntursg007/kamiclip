package com.kamiclip.kaminarich.editor

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** What a drag on a clip does. Kept explicit so the timeline never guesses. */
enum class DragMode { MOVE, TRIM_START, TRIM_END }

/**
 * Pure timeline operations. No Android imports: this file is unit tested on the
 * JVM, which is why edits can be trusted to be frame exact.
 */
object EditEngine {

    const val MIN_CLIP_FRAMES = 2L

    // ---------------------------------------------------------------- snapping

    /** Every point a clip edge may snap to. Built once per drag. */
    fun snapTargets(timeline: Timeline, movingIds: Set<String>): List<Long> {
        val out = LinkedHashSet<Long>()
        out.add(0L)
        out.add(timeline.playheadFrame)
        for (c in timeline.clips) {
            if (c.id in movingIds) continue
            out.add(c.startFrame)
            out.add(c.endFrame)
        }
        return out.toList()
    }

    /**
     * Snaps a raw delta so that the dragged edges land on a target. Compares the
     * start edge and the end edge, picks whichever is closer, and returns the
     * corrected delta. Returns the input unchanged when nothing is near.
     */
    fun snapDelta(
        rawDelta: Long,
        startFrame: Long,
        durationFrames: Long,
        targets: List<Long>,
        tolerance: Long
    ): Long {
        if (tolerance <= 0) return rawDelta
        val newStart = startFrame + rawDelta
        val newEnd = newStart + durationFrames
        var best = rawDelta
        var bestDistance = tolerance + 1
        for (t in targets) {
            val dStart = abs(t - newStart)
            if (dStart < bestDistance) {
                bestDistance = dStart
                best = rawDelta + (t - newStart)
            }
            val dEnd = abs(t - newEnd)
            if (dEnd < bestDistance) {
                bestDistance = dEnd
                best = rawDelta + (t - newEnd)
            }
        }
        return if (bestDistance <= tolerance) best else rawDelta
    }

    fun snapFrame(frame: Long, targets: List<Long>, tolerance: Long): Long {
        if (tolerance <= 0) return frame
        var best = frame
        var bestDistance = tolerance + 1
        for (t in targets) {
            val d = abs(t - frame)
            if (d < bestDistance) {
                bestDistance = d
                best = t
            }
        }
        return if (bestDistance <= tolerance) best else frame
    }

    // ------------------------------------------------------------- collision

    /**
     * Whether [clip] may sit at [newStart] on its track. Overlap is refused only
     * against clips that are not being moved together.
     */
    fun isFree(
        timeline: Timeline,
        clip: Clip,
        newStart: Long,
        newDuration: Long,
        movingIds: Set<String>
    ): Boolean {
        if (newStart < 0) return false
        val newEnd = newStart + newDuration
        return timeline.clips.none { other ->
            other.id != clip.id &&
                other.id !in movingIds &&
                other.trackId == clip.trackId &&
                other.startFrame < newEnd && newStart < other.endFrame
        }
    }

    /**
     * First free start at or after [desired] for a clip of [duration]. Returns
     * null when the track is locked. Used by "add to timeline" so a drop never
     * silently lands on top of another clip.
     */
    fun firstFreeSlot(timeline: Timeline, trackId: String, duration: Long, desired: Long = 0L): Long? {
        val track = timeline.track(trackId) ?: return null
        if (track.locked) return null
        val occupied = timeline.clipsOn(trackId)
        var candidate = max(0L, desired)
        var guard = 0
        while (guard++ < 500) {
            val clash = occupied.firstOrNull { it.startFrame < candidate + duration && candidate < it.endFrame }
            if (clash == null) return candidate
            candidate = clash.endFrame
        }
        return null
    }

    // ------------------------------------------------------------------ move

    data class MoveResult(val clips: List<Clip>, val snapped: Boolean)

    /**
     * Moves clips by a delta, frame exact. Clips that would collide stay put and
     * the returned flag says so, so the UI can refuse instead of corrupting.
     */
    fun move(
        timeline: Timeline,
        ids: Set<String>,
        deltaFrames: Long,
        allowTrackChange: Boolean = false
    ): MoveResult {
        if (ids.isEmpty() || deltaFrames == 0L) return MoveResult(timeline.clips, false)
        val moving = timeline.clips.filter { it.id in ids }
        if (moving.isEmpty()) return MoveResult(timeline.clips, false)

        // A move that pushes any clip before zero is clamped, not rejected.
        val minStart = moving.minOf { it.startFrame }
        val delta = if (minStart + deltaFrames < 0) -minStart else deltaFrames

        val moved = moving.map { it.copy(startFrame = it.startFrame + delta) }
        val ok = moved.all { c ->
            val track = timeline.track(c.trackId)
            if (track?.locked == true) return@all false
            isFree(timeline, c, c.startFrame, c.durationFrames, ids)
        }
        if (!ok) return MoveResult(timeline.clips, false)
        return MoveResult(timeline.clips.map { c -> moved.firstOrNull { it.id == c.id } ?: c }, delta != deltaFrames)
    }

    /** Moves a clip to another compatible track, keeping its start time. */
    fun moveToTrack(timeline: Timeline, clipId: String, trackId: String): List<Clip> {
        val clip = timeline.clips.firstOrNull { it.id == clipId } ?: return timeline.clips
        val from = timeline.track(clip.trackId) ?: return timeline.clips
        val to = timeline.track(trackId) ?: return timeline.clips
        if (to.locked) return timeline.clips
        if (!accepts(to, clip)) return timeline.clips
        if (from.type != to.type && from.acceptsAnyAudioOrVideo() != to.acceptsAnyAudioOrVideo()) return timeline.clips
        if (!isFree(timeline, clip, clip.startFrame, clip.durationFrames, setOf(clipId))) return timeline.clips
        return timeline.clips.map { if (it.id == clipId) it.copy(trackId = trackId) else it }
    }

    private fun Track.acceptsAnyAudioOrVideo(): Boolean =
        type != TrackType.TEXT && type != TrackType.CAPTION && type != TrackType.EFFECT

    fun accepts(track: Track, clip: Clip): Boolean = when (track.type) {
        TrackType.VIDEO, TrackType.OVERLAY -> true
        TrackType.AUDIO -> true
        TrackType.TEXT, TrackType.CAPTION -> true
        TrackType.EFFECT -> true
    }

    // ------------------------------------------------------------------ trim

    /**
     * Trims an edge. The source in-point moves with the start edge, so the clip
     * keeps showing the same media; the out-point is never allowed to exceed the
     * asset length when [sourceLimitFrames] is known.
     */
    fun trim(
        clip: Clip,
        edge: DragMode,
        deltaFrames: Long,
        sourceLimitFrames: Long = 0L
    ): Clip? {
        when (edge) {
            DragMode.TRIM_START -> {
                if (deltaFrames == 0L) return clip
                // Positive delta shortens from the left; negative extends left.
                var d = deltaFrames
                if (clip.durationFrames - d < MIN_CLIP_FRAMES) d = clip.durationFrames - MIN_CLIP_FRAMES
                if (clip.sourceInFrame + d < 0) d = -clip.sourceInFrame
                if (clip.startFrame + d < 0) d = -clip.startFrame
                if (d == 0L) return null
                return clip.copy(
                    startFrame = clip.startFrame + d,
                    durationFrames = clip.durationFrames - d,
                    sourceInFrame = clip.sourceInFrame + d
                )
            }
            DragMode.TRIM_END -> {
                if (deltaFrames == 0L) return clip
                var dur = clip.durationFrames + deltaFrames
                if (dur < MIN_CLIP_FRAMES) dur = MIN_CLIP_FRAMES
                if (sourceLimitFrames > 0) {
                    val maxVisible = ((sourceLimitFrames - clip.sourceInFrame) / clip.speed.value).toLong()
                    if (maxVisible >= MIN_CLIP_FRAMES && dur > maxVisible) dur = maxVisible
                }
                if (dur == clip.durationFrames) return null
                return clip.copy(durationFrames = dur)
            }
            DragMode.MOVE -> return null
        }
    }

    /** Trims, then refuses the result if it now overlaps a neighbour. */
    fun trimSafe(
        timeline: Timeline,
        clipId: String,
        edge: DragMode,
        deltaFrames: Long,
        sourceLimitFrames: Long = 0L
    ): List<Clip>? {
        val clip = timeline.clips.firstOrNull { it.id == clipId } ?: return null
        if (timeline.track(clip.trackId)?.locked == true) return null
        val trimmed = trim(clip, edge, deltaFrames, sourceLimitFrames) ?: return null
        if (!isFree(timeline, trimmed, trimmed.startFrame, trimmed.durationFrames, setOf(clipId))) return null
        return timeline.clips.map { if (it.id == clipId) trimmed else it }
    }

    // ----------------------------------------------------------------- split

    data class SplitResult(val clips: List<Clip>, val createdId: String?)

    /**
     * Splits a clip at [frame]. Both halves keep the original asset and their
     * source offsets stay continuous, so playback joins without a jump.
     */
    fun split(timeline: Timeline, clipId: String, frame: Long, newId: () -> String): SplitResult {
        val clip = timeline.clips.firstOrNull { it.id == clipId } ?: return SplitResult(timeline.clips, null)
        if (frame <= clip.startFrame + MIN_CLIP_FRAMES - 1) return SplitResult(timeline.clips, null)
        if (frame >= clip.endFrame - MIN_CLIP_FRAMES + 1) return SplitResult(timeline.clips, null)

        val leftFrames = frame - clip.startFrame
        val left = clip.copy(durationFrames = leftFrames)
        val right = clip.copy(
            id = newId(),
            startFrame = frame,
            durationFrames = clip.durationFrames - leftFrames,
            sourceInFrame = clip.sourceInFrame + (leftFrames * clip.speed.value).toLong(),
            // The fade and the AI tag belong to the head only; the transition
            // belongs to the tail, otherwise it would play twice.
            audio = rightAudio(clip.audio),
            transitionInFrames = 0
        )
        val out = ArrayList<Clip>(timeline.clips.size + 1)
        timeline.clips.forEach {
            if (it.id == clipId) {
                out.add(left)
                out.add(right)
            } else {
                out.add(it)
            }
        }
        return SplitResult(out, right.id)
    }

    private fun rightAudio(a: AudioSettings): AudioSettings = a.copy(fadeIn = 0.0)

    /** Splits every selected clip that the playhead crosses. */
    fun splitAtPlayhead(
        timeline: Timeline,
        ids: Set<String>,
        frame: Long,
        newId: () -> String
    ): Pair<List<Clip>, Int> {
        var clips = timeline.clips
        var count = 0
        for (id in ids) {
            val r = split(Timeline(timeline.tracks, clips, frame, timeline.fps), id, frame, newId)
            if (r.createdId != null) {
                clips = r.clips
                count++
            }
        }
        return clips to count
    }

    // ------------------------------------------------------------------ add

    /**
     * Places a clip without overlapping: keeps the requested start when free,
     * otherwise slides it to the next gap.
     */
    fun place(timeline: Timeline, clip: Clip): Clip? {
        val slot = firstFreeSlot(timeline, clip.trackId, clip.durationFrames, clip.startFrame) ?: return null
        return clip.copy(startFrame = slot)
    }

    /** Duplicates clips, offset so the copy does not land under the original. */
    fun duplicate(timeline: Timeline, ids: Set<String>, newId: (Clip) -> String): List<Clip> {
        val out = timeline.clips.toMutableList()
        for (clip in timeline.clips.filter { it.id in ids }) {
            val copy = clip.copy(id = newId(clip))
            val slot = firstFreeSlot(
                Timeline(timeline.tracks, out, timeline.playheadFrame, timeline.fps),
                copy.trackId,
                copy.durationFrames,
                copy.endFrame
            ) ?: continue
            out.add(copy.copy(startFrame = slot))
        }
        return out
    }

    // ------------------------------------------------------------- utilities

    /** Ripple delete: closes the gap so the cut does not leave a black frame. */
    fun rippleDelete(timeline: Timeline, ids: Set<String>): List<Clip> {
        val removed = timeline.clips.filter { it.id in ids }
        if (removed.isEmpty()) return timeline.clips
        var clips = timeline.clips.filter { it.id !in ids }
        for (gone in removed.sortedBy { it.startFrame }) {
            val shift = gone.durationFrames
            clips = clips.map { c ->
                if (c.trackId == gone.trackId && c.startFrame >= gone.endFrame) {
                    c.copy(startFrame = max(0L, c.startFrame - shift))
                } else {
                    c
                }
            }
        }
        return clips
    }

    /** Closes every gap on a track, preserving order. */
    fun compact(timeline: Timeline, trackId: String): List<Clip> {
        val ordered = timeline.clipsOn(trackId)
        var cursor = 0L
        val newFrames = HashMap<String, Long>()
        for (c in ordered) {
            newFrames[c.id] = cursor
            cursor += c.durationFrames
        }
        return timeline.clips.map { c ->
            val f = newFrames[c.id] ?: return@map c
            c.copy(startFrame = f)
        }
    }

    /** Nearest cut point on the track, used by the trim tool and by frame step. */
    fun nearestEdge(timeline: Timeline, trackId: String, frame: Long): Long? {
        var best: Long? = null
        var bestDistance = Long.MAX_VALUE
        for (c in timeline.clipsOn(trackId)) {
            for (edge in longArrayOf(c.startFrame, c.endFrame)) {
                val d = abs(edge - frame)
                if (d < bestDistance) {
                    bestDistance = d
                    best = edge
                }
            }
        }
        return best
    }

    /** Duration in frames a source occupies at a speed, used when adding media. */
    fun durationAfterSpeed(sourceFrames: Long, speed: Double): Long {
        val safe = if (speed <= 0.05) 0.05 else speed
        return max(MIN_CLIP_FRAMES, (sourceFrames / safe).toLong())
    }

    fun clampPlayhead(timeline: Timeline, frame: Long): Long {
        val end = max(timeline.contentEndFrame(), 1L)
        return min(max(0L, frame), end)
    }

    /** Zoom-safe snap tolerance: 8 px converted to frames. */
    fun snapToleranceFrames(pixelsPerSecond: Float, fps: Int, px: Float = 8f): Long {
        if (pixelsPerSecond <= 0.01f) return 0
        val seconds = px / pixelsPerSecond
        return max(1L, (seconds * fps).toLong())
    }
}
