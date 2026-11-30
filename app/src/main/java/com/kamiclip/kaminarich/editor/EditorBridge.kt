package com.kamiclip.kaminarich.editor

import android.content.Context
import android.net.Uri
import com.kamiclip.kaminarich.ClipSegment
import com.kamiclip.kaminarich.JobBus
import com.kamiclip.kaminarich.Prefs
import com.kamiclip.kaminarich.StoryClipper
import com.kamiclip.kaminarich.VideoSource
import com.kamiclip.kaminarich.VttParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Bridges the standalone clipper pipeline (VideoSource + ClipSegment, seconds)
 * and the editor model (MediaAsset + AiSuggestion, frames). Kept in one place so
 * the units only ever convert here.
 */
object EditorBridge {

    /** Registers a finished download or import as a media asset. */
    fun assetFrom(ctx: Context, source: VideoSource): MediaAsset {
        val f = File(source.file)
        val info = MediaLibrary.probe(f)
        return MediaAsset(
            id = "a${System.nanoTime().toString(36)}",
            path = f.absolutePath,
            displayName = source.title.ifBlank { f.name },
            kind = info?.kind ?: AssetKind.VIDEO,
            durationSeconds = source.duration,
            width = info?.width ?: 0,
            height = info?.height ?: 0,
            frameRate = info?.frameRate ?: 0.0,
            hasAudio = info?.hasAudio ?: true,
            sizeBytes = f.length(),
            addedAt = System.currentTimeMillis()
        )
    }

    fun assetFrom(ctx: Context, info: MediaInfo): MediaAsset = MediaAsset(
        id = "a${System.nanoTime().toString(36)}",
        path = info.path,
        displayName = info.name,
        kind = info.kind,
        durationSeconds = info.durationSeconds,
        width = info.width,
        height = info.height,
        frameRate = info.frameRate,
        hasAudio = info.hasAudio,
        sizeBytes = info.sizeBytes,
        addedAt = System.currentTimeMillis()
    )

    /** One AI clip becomes one suggestion, timestamps snapped to the project fps. */
    fun suggestionsFrom(clips: List<ClipSegment>, asset: MediaAsset, fps: Int): List<AiSuggestion> =
        clips.map { c ->
            val start = Frames.floorFrame(c.start, fps)
            val end = Frames.floorFrame(c.end, fps)
            AiSuggestion(
                id = "s${System.nanoTime().toString(36)}_${(c.start * 1000).toLong()}",
                assetId = asset.id,
                title = c.title.ifBlank { "Clip" },
                reason = c.reason,
                startFrame = start,
                durationFrames = (end - start).coerceAtLeast(EditEngine.MIN_CLIP_FRAMES),
                score = c.score,
                reasonShort = c.category
            )
        }

    /** The media bin keeps AI analysis reachable without re-downloading. */
    fun registerSource(source: VideoSource, transcript: String) {
        JobBus.setTranscript(transcript)
    }

    /**
     * Runs the same StoryClipper pipeline the clipper tab uses, but stops after
     * analysis: the caller turns the result into suggestions instead of renders.
     */
    suspend fun analyse(
        ctx: Context,
        asset: MediaAsset,
        count: Int,
        targetSeconds: Int,
        autoCut: Boolean,
        onLog: (String) -> Unit,
        onProgress: (Int) -> Unit
    ): List<ClipSegment> = withContext(Dispatchers.IO) {
        val source = VideoSource(asset.path, asset.displayName, asset.durationSeconds)
        val transcript = transcriptFor(ctx, asset)
        val analysis = StoryClipper.run(
            ctx,
            StoryClipper.Config(
                baseUrl = Prefs.baseUrl(ctx),
                apiKey = Prefs.apiKey(ctx),
                model = Prefs.model(ctx),
                count = count,
                targetSeconds = targetSeconds,
                qc = Prefs.qualityCheck(ctx),
                strict = false,
                autoCut = autoCut
            ),
            source,
            transcript,
            onLog = onLog,
            onProgress = { onProgress(it.pct) }
        )
        analysis.clips
    }

    /**
     * Transcript for a bin asset: an attached subtitle file if the user loaded
     * one, else an empty string, which StoryClipper treats as visual-only.
     */
    private suspend fun transcriptFor(ctx: Context, asset: MediaAsset): String =
        withContext(Dispatchers.IO) {
            val sidecar = File(
                MediaLibrary.assetsDir(ctx),
                asset.displayName.substringBeforeLast('.') + ".vtt"
            )
            if (sidecar.exists()) {
                try {
                    VttParser.parse(sidecar.readText())
                } catch (_: Exception) {
                    ""
                }
            } else {
                JobBus.state.value.transcript
            }
        }

    /** Copies a picked document into the bin and returns its metadata. */
    suspend fun importUri(
        ctx: Context,
        uri: Uri,
        onProgress: (Int, String) -> Unit = { _, _ -> }
    ): MediaInfo {
        val name = queryName(ctx, uri) ?: "media_${System.currentTimeMillis() / 1000}"
        return MediaLibrary.import(ctx, uri, name, onProgress)
    }

    private fun queryName(ctx: Context, uri: Uri): String? {
        if (uri.scheme != "content") return uri.lastPathSegment
        return try {
            ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
                val idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                if (idx >= 0 && c.moveToFirst()) c.getString(idx) else null
            }
        } catch (_: Exception) {
            null
        }
    }
}
