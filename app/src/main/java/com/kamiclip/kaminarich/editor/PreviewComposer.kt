package com.kamiclip.kaminarich.editor

import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * Layered previews: each video/overlay track becomes its own normalised mp4
 * layer, then ffmpeg overlays them onto the base. This is what the preview shows
 * while editing, and it uses the same numbers as [EditorExporter].
 */
object PreviewComposer {

    data class Layer(
        val path: String,
        val startSeconds: Double,
        val durationSeconds: Double,
        val opacity: Double,
        val blend: BlendMode
    )

    data class Composition(
        val layers: List<Layer>,
        val width: Int,
        val height: Int,
        val fps: Int,
        val background: String
    )

    /**
     * Groups timeline clips into render units per track. Overlay tracks get one
     * layer each; the lowest video track is the base.
     */
    fun compose(project: Project): Composition {
        val videoTracks = project.timeline.tracks
            .filter { it.type == TrackType.VIDEO || it.type == TrackType.OVERLAY }
            .sortedByDescending { it.index }   // index 0 is the topmost in the UI
        val layers = ArrayList<Layer>()
        videoTracks.forEachIndexed { i, t ->
            val clips = project.timeline.clipsOn(t.id).filter { c ->
                val a = project.asset(c.assetId)
                a != null && File(a.path).exists() && a.kind != AssetKind.AUDIO
            }
            if (clips.isEmpty()) return@forEachIndexed
            val file = File(trackDir(project.id), "layer_$i.mp4")
            layers.add(
                Layer(
                    path = file.absolutePath,
                    startSeconds = 0.0,
                    durationSeconds = Frames.toSeconds(
                        (clips.maxOfOrNull { it.endFrame } ?: 0L) - (clips.minOfOrNull { it.startFrame } ?: 0L),
                        project.fps
                    ),
                    opacity = 1.0,
                    blend = BlendMode.NORMAL
                )
            )
        }
        val (lw, lh) = when (project.export.resolution) {
            ExportResolution.P480 -> 854 to 480
            ExportResolution.P720 -> 1280 to 720
            ExportResolution.P1080 -> 1920 to 1080
            ExportResolution.P1440 -> 2560 to 1440
            ExportResolution.P2160 -> 3840 to 2160
        }
        val (rw, rh) = if (project.height >= project.width) lh to lw else lw to lh
        return Composition(layers, rw, rh, project.fps, project.background)
    }

    private fun trackDir(projectId: String): File =
        File(System.getProperty("kamiclip.cache", "/data/local/tmp"), "layers_$projectId")

    fun setCacheDir(dir: File) {
        System.setProperty("kamiclip.cache", dir.absolutePath)
    }

    /** JSON description of the composition, for tests and debugging. */
    fun toJson(c: Composition): JSONObject = JSONObject().apply {
        put("w", c.width)
        put("h", c.height)
        put("fps", c.fps)
        put("bg", c.background)
        val a = JSONArray()
        c.layers.forEach { l ->
            a.put(
                JSONObject()
                    .put("path", l.path)
                    .put("start", l.startSeconds)
                    .put("dur", l.durationSeconds)
                    .put("op", l.opacity)
                    .put("blend", l.blend.id)
            )
        }
        put("layers", a)
    }
}
