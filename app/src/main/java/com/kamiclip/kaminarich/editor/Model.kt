package com.kamiclip.kaminarich.editor

import org.json.JSONArray
import org.json.JSONObject

/** What a timeline track is allowed to hold. */
enum class TrackType(val id: String) {
    VIDEO("video"),
    OVERLAY("overlay"),
    TEXT("text"),
    CAPTION("caption"),
    AUDIO("audio"),
    EFFECT("effect");

    companion object {
        fun from(id: String?): TrackType = values().firstOrNull { it.id == id } ?: VIDEO
    }
}

/** Blend modes ffmpeg can actually do. Anything else is not offered. */
enum class BlendMode(val id: String) {
    NORMAL("normal"),
    MULTIPLY("multiply"),
    SCREEN("screen"),
    OVERLAY("overlay"),
    ADD("add"),
    DIFFERENCE("difference");

    companion object {
        fun from(id: String?): BlendMode = values().firstOrNull { it.id == id } ?: NORMAL
    }
}

/**
 * Everything in here is applied by the renderer, not just carried around.
 * Values are normalised so the inspector, the preview and ffmpeg read the same
 * numbers.
 */
data class Transform(
    val positionX: Double = 0.5,
    val positionY: Double = 0.5,
    val scaleX: Double = 1.0,
    val scaleY: Double = 1.0,
    val rotation: Double = 0.0,
    val opacity: Double = 1.0,
    val blend: BlendMode = BlendMode.NORMAL,
    val cropLeft: Double = 0.0,
    val cropTop: Double = 0.0,
    val cropRight: Double = 0.0,
    val cropBottom: Double = 0.0,
    val fitFill: FillMode = FillMode.FIT
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("px", positionX)
        put("py", positionY)
        put("sx", scaleX)
        put("sy", scaleY)
        put("rot", rotation)
        put("op", opacity)
        put("blend", blend.id)
        put("cl", cropLeft)
        put("ct", cropTop)
        put("cr", cropRight)
        put("cb", cropBottom)
        put("fill", fitFill.id)
    }

    companion object {
        fun from(o: JSONObject?): Transform {
            if (o == null) return Transform()
            return Transform(
                positionX = o.optDouble("px", 0.5),
                positionY = o.optDouble("py", 0.5),
                scaleX = o.optDouble("sx", 1.0),
                scaleY = o.optDouble("sy", 1.0),
                rotation = o.optDouble("rot", 0.0),
                opacity = o.optDouble("op", 1.0).coerceIn(0.0, 1.0),
                blend = BlendMode.from(o.optString("blend", null)),
                cropLeft = o.optDouble("cl", 0.0).coerceIn(0.0, 0.45),
                cropTop = o.optDouble("ct", 0.0).coerceIn(0.0, 0.45),
                cropRight = o.optDouble("cr", 0.0).coerceIn(0.0, 0.45),
                cropBottom = o.optDouble("cb", 0.0).coerceIn(0.0, 0.45),
                fitFill = FillMode.from(o.optString("fill", null))
            )
        }
    }
}

enum class FillMode(val id: String) {
    FIT("fit"),
    FILL("fill"),
    STRETCH("stretch");

    companion object {
        fun from(id: String?): FillMode = values().firstOrNull { it.id == id } ?: FIT
    }
}

/** Colours are stored as #RRGGBB strings so both the UI and ffmpeg parse them. */
data class TextStyle(
    val text: String = "",
    val fontFamily: String = "sans",
    val fontSize: Int = 48,
    val bold: Boolean = true,
    val color: String = "#FFFFFF",
    val align: TextAlign = TextAlign.CENTER,
    val background: Boolean = false,
    val backgroundColor: String = "#000000",
    val backgroundOpacity: Double = 0.55,
    val strokeWidth: Int = 2,
    val strokeColor: String = "#000000",
    val shadow: Boolean = true
) {
    init {
        // Null must never reach ffmpeg, which treats it as an unset argument.
        requireNotNull(text) { "text must not be null" }
        requireNotNull(fontFamily) { "fontFamily must not be null" }
        requireNotNull(color) { "color must not be null" }
        requireNotNull(backgroundColor) { "backgroundColor must not be null" }
        requireNotNull(strokeColor) { "strokeColor must not be null" }
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("text", text ?: "")
        put("font", fontFamily ?: "sans")
        put("size", fontSize)
        put("bold", bold)
        put("color", color)
        put("align", align.id)
        put("bg", background)
        put("bgColor", backgroundColor)
        put("bgOp", backgroundOpacity)
        put("strokeW", strokeWidth)
        put("strokeColor", strokeColor)
        put("shadow", shadow)
    }

    companion object {
        fun from(o: JSONObject?): TextStyle {
            if (o == null) return TextStyle()
            return TextStyle(
                text = o.optString("text", "") ?: "",
                fontFamily = o.optString("font", "sans") ?: "sans",
                fontSize = o.optInt("size", 48).coerceIn(8, 400),
                bold = o.optBoolean("bold", true),
                color = o.optString("color", "#FFFFFF") ?: "#FFFFFF",
                align = TextAlign.from(o.optString("align", null)),
                background = o.optBoolean("bg", false),
                backgroundColor = o.optString("bgColor", "#000000") ?: "#000000",
                backgroundOpacity = o.optDouble("bgOp", 0.55),
                strokeWidth = o.optInt("strokeW", 2).coerceIn(0, 12),
                strokeColor = o.optString("strokeColor", "#000000") ?: "#000000",
                shadow = o.optBoolean("shadow", true)
            )
        }
    }
}

enum class TextAlign(val id: String) {
    LEFT("left"),
    CENTER("center"),
    RIGHT("right");

    companion object {
        fun from(id: String?): TextAlign = values().firstOrNull { it.id == id } ?: CENTER
    }
}

/** Audio settings per clip, not per track, so one clip can be ducked. */
data class AudioSettings(
    val volume: Double = 1.0,
    val fadeIn: Double = 0.0,
    val fadeOut: Double = 0.0,
    val muted: Boolean = false,
    val balance: Double = 0.0
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("vol", volume)
        put("fi", fadeIn)
        put("fo", fadeOut)
        put("mute", muted)
        put("bal", balance)
    }

    companion object {
        fun from(o: JSONObject?): AudioSettings {
            if (o == null) return AudioSettings()
            return AudioSettings(
                volume = o.optDouble("vol", 1.0).coerceIn(0.0, 4.0),
                fadeIn = o.optDouble("fi", 0.0).coerceIn(0.0, 30.0),
                fadeOut = o.optDouble("fo", 0.0).coerceIn(0.0, 30.0),
                muted = o.optBoolean("mute", false),
                balance = o.optDouble("bal", 0.0).coerceIn(-1.0, 1.0)
            )
        }
    }
}

/** Speed is a rational so audio pitch correction stays predictable. */
data class Speed(val value: Double = 1.0) {
    init {
        require(value >= 0.1) { "speed below 0.1 is not renderable" }
    }

    fun toJson(): JSONObject = JSONObject().apply { put("speed", value) }

    companion object {
        fun from(o: JSONObject?): Speed = Speed(o?.optDouble("speed", 1.0) ?: 1.0)
    }
}

data class Clip(
    val id: String,
    val assetId: String,
    val trackId: String,
    val startFrame: Long,
    val durationFrames: Long,
    /** First frame of the source media that this clip shows. */
    val sourceInFrame: Long,
    val speed: Speed = Speed(1.0),
    val transform: Transform = Transform(),
    val audio: AudioSettings = AudioSettings(),
    val text: TextStyle = TextStyle(),
    val name: String = "",
    val color: String = "#3B82F6",
    val effectId: String = "",
    val transitionIn: String = "",
    val transitionInFrames: Long = 0,
    val aiGenerated: Boolean = false,
    val aiTitle: String = "",
    val aiReason: String = ""
) {
    val endFrame: Long get() = startFrame + durationFrames

    /** Frames consumed from the source for the visible span. */
    val sourceOutFrame: Long get() = sourceInFrame + (durationFrames * speed.value).toLong()

    fun overlaps(start: Long, end: Long): Boolean = startFrame < end && start < endFrame

    fun durationSeconds(fps: Int): Double = Frames.toSeconds(durationFrames, fps)

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("assetId", assetId)
        put("trackId", trackId)
        put("start", startFrame)
        put("dur", durationFrames)
        put("srcIn", sourceInFrame)
        put("speed", speed.toJson())
        put("transform", transform.toJson())
        put("audio", audio.toJson())
        put("text", text.toJson())
        put("name", name)
        put("color", color)
        put("effect", effectId)
        put("trIn", transitionIn)
        put("trInF", transitionInFrames)
        put("ai", aiGenerated)
        put("aiTitle", aiTitle)
        put("aiReason", aiReason)
    }

    companion object {
        fun from(o: JSONObject): Clip = Clip(
            id = o.getString("id"),
            assetId = o.optString("assetId", "") ?: "",
            trackId = o.optString("trackId", "") ?: "",
            startFrame = o.optLong("start", 0L),
            durationFrames = o.optLong("dur", 1L).coerceAtLeast(1L),
            sourceInFrame = o.optLong("srcIn", 0L).coerceAtLeast(0L),
            speed = Speed.from(o.optJSONObject("speed")),
            transform = Transform.from(o.optJSONObject("transform")),
            audio = AudioSettings.from(o.optJSONObject("audio")),
            text = TextStyle.from(o.optJSONObject("text")),
            name = o.optString("name", "") ?: "",
            color = o.optString("color", "#3B82F6") ?: "#3B82F6",
            effectId = o.optString("effect", "") ?: "",
            transitionIn = o.optString("trIn", "") ?: "",
            transitionInFrames = o.optLong("trInF", 0L),
            aiGenerated = o.optBoolean("ai", false),
            aiTitle = o.optString("aiTitle", "") ?: "",
            aiReason = o.optString("aiReason", "") ?: ""
        )
    }
}

data class Track(
    val id: String,
    val type: TrackType,
    val name: String,
    val index: Int,
    val muted: Boolean = false,
    val locked: Boolean = false,
    val hidden: Boolean = false,
    val expanded: Boolean = true
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("type", type.id)
        put("name", name)
        put("index", index)
        put("muted", muted)
        put("locked", locked)
        put("hidden", hidden)
        put("expanded", expanded)
    }

    companion object {
        fun from(o: JSONObject): Track = Track(
            id = o.getString("id"),
            type = TrackType.from(o.optString("type", null)),
            name = o.optString("name", "Track") ?: "Track",
            index = o.optInt("index", 0),
            muted = o.optBoolean("muted", false),
            locked = o.optBoolean("locked", false),
            hidden = o.optBoolean("hidden", false),
            expanded = o.optBoolean("expanded", true)
        )
    }
}

/** An imported file in the media bin. Never duplicated: one path per asset. */
data class MediaAsset(
    val id: String,
    val path: String,
    val displayName: String,
    val kind: AssetKind,
    val durationSeconds: Double = 0.0,
    val width: Int = 0,
    val height: Int = 0,
    val frameRate: Double = 0.0,
    val hasAudio: Boolean = false,
    val sizeBytes: Long = 0L,
    val thumbnailPath: String = "",
    val sourceUrl: String = "",
    val addedAt: Long = System.currentTimeMillis()
) {
    val isVisual: Boolean get() = kind == AssetKind.VIDEO || kind == AssetKind.IMAGE

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("path", path)
        put("name", displayName)
        put("kind", kind.id)
        put("dur", durationSeconds)
        put("w", width)
        put("h", height)
        put("fps", frameRate)
        put("audio", hasAudio)
        put("size", sizeBytes)
        put("thumb", thumbnailPath)
        put("url", sourceUrl)
        put("added", addedAt)
    }

    companion object {
        fun from(o: JSONObject): MediaAsset = MediaAsset(
            id = o.getString("id"),
            path = o.getString("path"),
            displayName = o.optString("name", "media") ?: "media",
            kind = AssetKind.from(o.optString("kind", null)),
            durationSeconds = o.optDouble("dur", 0.0),
            width = o.optInt("w", 0),
            height = o.optInt("h", 0),
            frameRate = o.optDouble("fps", 0.0),
            hasAudio = o.optBoolean("audio", false),
            sizeBytes = o.optLong("size", 0L),
            thumbnailPath = o.optString("thumb", "") ?: "",
            sourceUrl = o.optString("url", "") ?: "",
            addedAt = o.optLong("added", System.currentTimeMillis())
        )
    }
}

enum class AssetKind(val id: String) {
    VIDEO("video"),
    AUDIO("audio"),
    IMAGE("image");

    companion object {
        fun from(id: String?): AssetKind = values().firstOrNull { it.id == id } ?: VIDEO
    }
}

/** Recommended-budget advice carried by the AI suggestions, kept per project. */
data class AiSuggestion(
    val id: String,
    val assetId: String,
    val title: String,
    val reason: String,
    val startFrame: Long,
    val durationFrames: Long,
    val score: Double,
    val reasonShort: String = ""
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("assetId", assetId)
        put("title", title)
        put("reason", reason)
        put("start", startFrame)
        put("dur", durationFrames)
        put("score", score)
    }

    companion object {
        fun from(o: JSONObject): AiSuggestion = AiSuggestion(
            o.getString("id"),
            o.optString("assetId", "") ?: "",
            o.optString("title", "") ?: "",
            o.optString("reason", "") ?: "",
            o.optLong("start", 0L),
            o.optLong("dur", 1L),
            o.optDouble("score", 0.0)
        )

        fun arrayJson(list: List<AiSuggestion>): JSONArray {
            val a = JSONArray()
            list.forEach { a.put(it.toJson()) }
            return a
        }
    }
}

/**
 * The whole editable composition. Immutable: every edit produces a new value,
 * which is what makes undo/redo a matter of keeping old values.
 */
data class Timeline(
    val tracks: List<Track>,
    val clips: List<Clip>,
    val playheadFrame: Long = 0L,
    val fps: Int = 30
) {
    fun track(id: String): Track? = tracks.firstOrNull { it.id == id }

    fun clipsOn(trackId: String): List<Clip> =
        clips.filter { it.trackId == trackId }.sortedBy { it.startFrame }

    fun clipsAt(frame: Long): List<Clip> =
        clips.filter { frame >= it.startFrame && frame < it.endFrame }

    /** End of the last clip, used for the timeline length and the ruler. */
    fun contentEndFrame(): Long = clips.maxOfOrNull { it.endFrame } ?: 0L

    fun visibleClips(): List<Clip> = clips.filter { c ->
        val t = track(c.trackId) ?: return@filter true
        !t.hidden
    }

    fun clipAt(trackId: String, frame: Long): Clip? =
        clipsOn(trackId).firstOrNull { frame >= it.startFrame && frame < it.endFrame }

    fun toJson(): JSONObject = JSONObject().apply {
        put("fps", fps)
        put("playhead", playheadFrame)
        val t = JSONArray()
        tracks.forEach { t.put(it.toJson()) }
        put("tracks", t)
        val c = JSONArray()
        clips.forEach { c.put(it.toJson()) }
        put("clips", c)
    }

    companion object {
        fun from(o: JSONObject, fallbackFps: Int = 30): Timeline {
            val fps = o.optInt("fps", fallbackFps).coerceIn(1, 240)
            val tracks = JSONArray(o.optString("tracks", "[]") ?: "[]").let { arr ->
                (0 until arr.length()).map { Track.from(arr.getJSONObject(it)) }
            }
            val clips = JSONArray(o.optString("clips", "[]") ?: "[]").let { arr ->
                (0 until arr.length()).map { Clip.from(arr.getJSONObject(it)) }
                    .filter { t -> tracks.any { it.id == t.trackId } }
            }
            val playhead = o.optLong("playhead", 0L)
                .coerceIn(0L, maxOf(0L, clips.maxOfOrNull { it.endFrame } ?: 0L))
            return Timeline(tracks, clips, playhead, fps)
        }

        /** Tracks a new project starts with: three video layers, two audio, one caption. */
        fun default(fps: Int = 30): Timeline {
            val tracks = listOf(
                Track("v2", TrackType.OVERLAY, "Overlay", 0),
                Track("v1", TrackType.VIDEO, "Video 1", 1),
                Track("a1", TrackType.AUDIO, "Audio 1", 2),
                Track("a2", TrackType.AUDIO, "Audio 2", 3),
                Track("t1", TrackType.TEXT, "Text", 4),
                Track("c1", TrackType.CAPTION, "Captions", 5)
            )
            return Timeline(tracks, emptyList(), 0L, fps)
        }
    }
}
