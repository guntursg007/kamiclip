package com.kamiclip.kaminarich.editor

import org.json.JSONObject

/**
 * Undo/redo over the immutable timeline. Each entry is a whole timeline plus the
 * selection at that moment, so an undo restores exactly what the user saw,
 * including which clip was selected.
 */
class History(private val limit: Int = 200) {

    data class Entry(val label: String, val timeline: Timeline, val selection: Set<String>)

    private val undoStack = ArrayDeque<Entry>()
    private val redoStack = ArrayDeque<Entry>()

    var current: Entry? = null
        private set

    val canUndo: Boolean get() = undoStack.isNotEmpty()
    val canRedo: Boolean get() = redoStack.isNotEmpty()
    val undoLabel: String? get() = undoStack.lastOrNull()?.label
    val redoLabel: String? get() = redoStack.lastOrNull()?.label

    fun reset(timeline: Timeline, selection: Set<String> = emptySet()) {
        undoStack.clear()
        redoStack.clear()
        current = Entry("init", timeline, selection)
    }

    /** Records a new state. Anything redoable is discarded, as in every editor. */
    fun push(label: String, timeline: Timeline, selection: Set<String>) {
        val prev = current
        if (prev != null) {
            if (prev.timeline == timeline && prev.selection == selection) return
            undoStack.addLast(prev)
            while (undoStack.size > limit) undoStack.removeFirst()
        }
        redoStack.clear()
        current = Entry(label, timeline, selection)
    }

    fun undo(): Entry? {
        val prev = undoStack.removeLastOrNull() ?: return null
        current?.let { redoStack.addLast(it) }
        current = prev
        return prev
    }

    fun redo(): Entry? {
        val next = redoStack.removeLastOrNull() ?: return null
        current?.let { undoStack.addLast(it) }
        current = next
        return next
    }

    fun sizes(): Pair<Int, Int> = undoStack.size to redoStack.size
}

/**
 * A saved project file. Media stays where it is on disk; only references are
 * stored, so a project never duplicates a video.
 */
data class Project(
    val id: String,
    val name: String,
    val width: Int = 1080,
    val height: Int = 1920,
    val fps: Int = 30,
    val background: String = "#000000",
    val timeline: Timeline = Timeline.default(fps),
    val assets: List<MediaAsset> = emptyList(),
    val suggestions: List<AiSuggestion> = emptyList(),
    val export: ExportSettings = ExportSettings(),
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = 0L
) {
    fun withTimeline(t: Timeline): Project = copy(timeline = t, updatedAt = System.currentTimeMillis())

    fun asset(id: String): MediaAsset? = assets.firstOrNull { it.id == id }

    fun toJson(): JSONObject = JSONObject().apply {
        put("schema", SCHEMA)
        put("id", id)
        put("name", name)
        put("width", width)
        put("height", height)
        put("fps", fps)
        put("background", background)
        put("timeline", timeline.toJson())
        val a = org.json.JSONArray()
        assets.forEach { a.put(it.toJson()) }
        put("assets", a)
        put("suggestions", AiSuggestion.arrayJson(suggestions))
        put("export", export.toJson())
        put("createdAt", createdAt)
        put("updatedAt", updatedAt)
    }

    companion object {
        const val SCHEMA = 1

        fun create(name: String = "Untitled Project", width: Int = 1080, height: Int = 1920, fps: Int = 30): Project =
            Project(
                id = "p_" + System.currentTimeMillis().toString(36) + "_" + (1000..9999).random(),
                name = name,
                width = width,
                height = height,
                fps = fps,
                timeline = Timeline.default(fps)
            )

        fun from(o: JSONObject): Project {
            val fps = o.optInt("fps", 30).coerceIn(1, 240)
            val assets = org.json.JSONArray(o.optString("assets", "[]") ?: "[]").let { arr ->
                (0 until arr.length()).map { MediaAsset.from(arr.getJSONObject(it)) }
            }
            val suggestions = org.json.JSONArray(o.optString("suggestions", "[]") ?: "[]").let { arr ->
                (0 until arr.length()).map { AiSuggestion.from(arr.getJSONObject(it)) }
            }
            val id = o.optString("id", "") ?: ""
            return Project(
                id = id.ifBlank { "p_" + System.currentTimeMillis().toString(36) + "_" + (1000..9999).random() },
                name = o.optString("name", "Untitled Project") ?: "Untitled Project",
                width = o.optInt("width", 1080).coerceIn(16, 7680),
                height = o.optInt("height", 1920).coerceIn(16, 7680),
                fps = fps,
                background = o.optString("background", "#000000") ?: "#000000",
                timeline = o.optJSONObject("timeline")?.let { Timeline.from(it, fps) }
                    ?: Timeline.default(fps),
                assets = assets,
                suggestions = suggestions,
                export = ExportSettings.from(o.optJSONObject("export")),
                createdAt = o.optLong("createdAt", System.currentTimeMillis()),
                updatedAt = o.optLong("updatedAt", 0L)
            )
        }
    }
}

enum class ExportResolution(val label: String, val short: Int, val tall: Int) {
    P480("480p", 854, 480),
    P720("720p", 1280, 720),
    P1080("1080p", 1920, 1080),
    P1440("1440p", 2560, 1440),
    P2160("4K", 3840, 2160);

    companion object {
        fun from(name: String?): ExportResolution = values().firstOrNull { it.name == name } ?: P1080
    }
}

enum class ExportQuality(val id: Int) {
    DRAFT(23),
    STANDARD(20),
    HIGH(17),
    CUSTOM(18);

    companion object {
        fun from(name: String?): ExportQuality = values().firstOrNull { it.name == name } ?: HIGH
    }
}

/** Everything the export dialog collects, stored with the project. */
data class ExportSettings(
    val resolution: ExportResolution = ExportResolution.P1080,
    val fps: Int = 30,
    val useProjectFps: Boolean = true,
    val format: String = "mp4",
    val codec: String = "h264",
    val quality: ExportQuality = ExportQuality.HIGH,
    val customBitrateKbps: Int = 8000,
    val filename: String = "",
    val includeAudio: Boolean = true,
    val rangeOnly: Boolean = false,
    val rangeStartFrame: Long = 0L,
    val rangeEndFrame: Long = 0L
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("res", resolution.name)
        put("fps", fps)
        put("useProjectFps", useProjectFps)
        put("format", format)
        put("codec", codec)
        put("quality", quality.name)
        put("bitrate", customBitrateKbps)
        put("filename", filename)
        put("audio", includeAudio)
        put("rangeOnly", rangeOnly)
        put("rs", rangeStartFrame)
        put("re", rangeEndFrame)
    }

    companion object {
        fun from(o: JSONObject?): ExportSettings {
            if (o == null) return ExportSettings()
            return ExportSettings(
                resolution = ExportResolution.from(o.optString("res", null)),
                fps = o.optInt("fps", 30).coerceIn(1, 120),
                useProjectFps = o.optBoolean("useProjectFps", true),
                format = o.optString("format", "mp4") ?: "mp4",
                codec = o.optString("codec", "h264") ?: "h264",
                quality = ExportQuality.from(o.optString("quality", "HIGH") ?: "HIGH"),
                customBitrateKbps = o.optInt("bitrate", 8000).coerceIn(500, 120000),
                filename = o.optString("filename", "") ?: "",
                includeAudio = o.optBoolean("audio", true),
                rangeOnly = o.optBoolean("rangeOnly", false),
                rangeStartFrame = o.optLong("rs", 0L),
                rangeEndFrame = o.optLong("re", 0L)
            )
        }
    }
}
