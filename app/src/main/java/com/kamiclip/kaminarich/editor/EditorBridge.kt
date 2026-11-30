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

    // ------------------------------------------------------------ subtitles

    /** Raw subtitle sidecar for an asset: what the analyser reads first. */
    fun subtitleSidecar(ctx: Context, asset: MediaAsset): File =
        File(
            MediaLibrary.assetsDir(ctx),
            asset.displayName.substringBeforeLast('.') + ".vtt"
        )

    /** Parsed-transcript sidecar, for transcripts fetched from YouTube. */
    fun transcriptSidecar(ctx: Context, asset: MediaAsset): File =
        File(
            MediaLibrary.assetsDir(ctx),
            asset.displayName.substringBeforeLast('.') + ".transcript"
        )

    /** Persists a parsed transcript next to the asset so it survives restarts. */
    fun saveTranscript(ctx: Context, asset: MediaAsset, transcript: String) {
        if (transcript.isBlank()) return
        try {
            transcriptSidecar(ctx, asset).writeText(transcript)
        } catch (_: Exception) {
        }
    }

    /**
     * Attaches a user-picked SRT/VTT file to an asset: the raw file becomes
     * the sidecar the analyser reads, and its timed cues come back so the
     * caller can place them on the caption track.
     */
    fun attachSubtitle(ctx: Context, asset: MediaAsset, raw: String): List<SubtitleCue> {
        try {
            subtitleSidecar(ctx, asset).writeText(raw)
        } catch (_: Exception) {
        }
        return parseCues(raw)
    }

    /** Transcript currently attached to an asset (sidecar or live session). */
    suspend fun transcriptOf(ctx: Context, asset: MediaAsset): String =
        transcriptFor(ctx, asset)

    data class SubtitleCue(val start: Double, val end: Double, val text: String)

    /** Timed cues from VTT/SRT text. TTML yields none (transcript only). */
    fun parseCues(raw: String): List<SubtitleCue> {
        if (!raw.contains("-->")) return emptyList()
        val clock = Regex("(\\d{1,2}:\\d{2}(?::\\d{2})?[.,]\\d{1,3})")
        val out = mutableListOf<SubtitleCue>()
        for (block in raw.split(Regex("\\r?\\n\\s*\\r?\\n"))) {
            val lines = block.lines().map { it.trim() }.filter { it.isNotEmpty() }
            val timing = lines.firstOrNull { "-->" in it } ?: continue
            val times = clock.findAll(timing).map { parseClock(it.value) }.toList()
            if (times.size < 2) continue
            val text = lines.filter {
                it != timing && !it.startsWith("WEBVTT") && !it.all { ch -> ch.isDigit() }
            }.joinToString(" ").replace(Regex("<[^>]+>"), "").trim()
            if (text.isEmpty() || times[1] <= times[0]) continue
            out.add(SubtitleCue(times[0], times[1], text))
        }
        return out
    }

    /**
     * Cues from a parsed "[MM:SS] line" transcript: each line is taken to end
     * where the next one begins, which is close enough for burned captions.
     */
    fun cuesFromTranscript(transcript: String): List<SubtitleCue> {
        val line = Regex("^\\[(\\d{1,2}):(\\d{2})\\]\\s*(.+)$")
        val starts = mutableListOf<SubtitleCue>()
        for (raw in transcript.lineSequence()) {
            val m = line.find(raw.trim()) ?: continue
            val start = m.groupValues[1].toDouble() * 60 + m.groupValues[2].toDouble()
            starts.add(SubtitleCue(start, start, m.groupValues[3].trim()))
        }
        return starts.mapIndexed { i, c ->
            val end = starts.getOrNull(i + 1)?.start ?: (c.start + 4.0)
            c.copy(end = maxOf(end, c.start + 0.4))
        }
    }

    private fun parseClock(v: String): Double {
        val parts = v.replace(',', '.').split(':')
        return try {
            when (parts.size) {
                3 -> parts[0].toDouble() * 3600 + parts[1].toDouble() * 60 + parts[2].toDouble()
                2 -> parts[0].toDouble() * 60 + parts[1].toDouble()
                else -> parts[0].toDouble()
            }
        } catch (_: Exception) {
            0.0
        }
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
            val sidecar = subtitleSidecar(ctx, asset)
            if (sidecar.exists()) {
                try {
                    val parsed = VttParser.parse(sidecar.readText())
                    if (parsed.isNotBlank()) return@withContext parsed
                } catch (_: Exception) {
                }
            }
            val plain = transcriptSidecar(ctx, asset)
            if (plain.exists()) {
                try {
                    return@withContext plain.readText()
                } catch (_: Exception) {
                }
            }
            JobBus.state.value.transcript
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
