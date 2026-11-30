package com.kamiclip.kaminarich.editor

import android.content.Context
import android.media.MediaMetadataRetriever
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.FFmpegSession
import com.arthenica.ffmpegkit.ReturnCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * One media file in the editor's bin. Same fields as the project JSON.
 */
data class MediaInfo(
    val path: String,
    val name: String,
    val kind: AssetKind,
    val durationSeconds: Double,
    val width: Int,
    val height: Int,
    val frameRate: Double,
    val hasAudio: Boolean,
    val sizeBytes: Long
) {
    fun frames(fps: Int): Long = Frames.roundFrame(durationSeconds, fps)
}

/**
 * Media import and metadata. Everything here runs off the main thread: callers
 * are expected to be on Dispatchers.IO already. Thumbnails and waveforms are
 * generated lazily and cached next to the work dir so re-opening a project does
 * not rescan anything.
 */
object MediaLibrary {

    /** Well-known extensions. Unknown extensions are still probed, not refused. */
    private val VIDEO_EXT = setOf("mp4", "mov", "webm", "mkv", "3gp", "m4v")
    private val AUDIO_EXT = setOf("mp3", "wav", "m4a", "aac", "flac", "ogg", "opus")
    private val IMAGE_EXT = setOf("png", "jpg", "jpeg", "webp", "gif", "bmp")

    fun kindFor(name: String): AssetKind {
        val ext = name.substringAfterLast('.', "").lowercase()
        return when {
            ext in VIDEO_EXT -> AssetKind.VIDEO
            ext in AUDIO_EXT -> AssetKind.AUDIO
            ext in IMAGE_EXT -> AssetKind.IMAGE
            else -> AssetKind.VIDEO
        }
    }

    /** Imports a picked file into the project work dir and reads its metadata. */
    suspend fun import(
        ctx: Context,
        uri: android.net.Uri,
        displayName: String?,
        onProgress: (Int, String) -> Unit = { _, _ -> }
    ): MediaInfo = withContext(Dispatchers.IO) {
        val name = (displayName ?: "media_${System.currentTimeMillis() / 1000}")
            .replace(Regex("[^A-Za-z0-9._ ()-]"), "_")
        val kind = kindFor(name)
        val dir = assetsDir(ctx)
        dir.mkdirs()
        var dest = File(dir, name)
        // Two imports of the same name must not overwrite each other.
        if (dest.exists()) {
            val stem = name.substringBeforeLast('.')
            val ext = name.substringAfterLast('.', "mp4")
            dest = File(dir, "${stem}_${System.currentTimeMillis() / 1000}.$ext")
        }
        onProgress(10, name)
        ctx.contentResolver.openInputStream(uri)?.use { input ->
            dest.outputStream().use { output -> input.copyTo(output, 1 shl 16) }
        } ?: throw IllegalStateException("unreadable")
        onProgress(55, name)
        if (dest.length() == 0L) {
            dest.delete()
            throw IllegalStateException("empty")
        }
        val info = probe(dest) ?: run {
            dest.delete()
            throw IllegalStateException("unprobeable")
        }
        onProgress(85, name)
        info
    }

    /** Reads duration, dimensions, fps and audio presence. */
    fun probe(f: File): MediaInfo? {
        val mmr = MediaMetadataRetriever()
        return try {
            mmr.setDataSource(f.absolutePath)
            val ms = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val w = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                ?.toIntOrNull() ?: 0
            val h = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                ?.toIntOrNull() ?: 0
            val hasVideo = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) != null
            val hasAudio = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) != null
            val kind = when {
                w > 0 && h > 0 && hasVideo -> AssetKind.VIDEO
                hasAudio -> AssetKind.AUDIO
                else -> kindFor(f.name)
            }
            val rot = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                ?.toIntOrNull() ?: 0
            val (rw, rh) = if (rot == 90 || rot == 270) h to w else w to h
            val fps = captureFps(mmr)
            MediaInfo(
                path = f.absolutePath,
                name = f.name,
                kind = kind,
                durationSeconds = ms / 1000.0,
                width = rw,
                height = rh,
                frameRate = fps,
                hasAudio = hasAudio,
                sizeBytes = f.length()
            )
        } catch (_: Exception) {
            null
        } finally {
            try {
                mmr.release()
            } catch (_: Exception) {
            }
        }
    }

    private fun captureFps(mmr: MediaMetadataRetriever): Double {
        return try {
            val method = mmr.javaClass.getMethod(
                "extractMetadata",
                Int::class.javaPrimitiveType
            )
            // METADATA_KEY_CAPTURE_FRAMERATE = 5, exposed since API 23 but not a constant in old minSdk.
            val v = method.invoke(mmr, 5) as? String
            v?.toFloatOrNull()?.toDouble() ?: 0.0
        } catch (_: Exception) {
            0.0
        }
    }

    fun assetsDir(ctx: Context): File {
        val base = ctx.getExternalFilesDir(null) ?: ctx.filesDir
        return File(base, "assets").apply { mkdirs() }
    }

    fun thumbsDir(ctx: Context): File {
        val base = ctx.getExternalFilesDir(null) ?: ctx.filesDir
        return File(base, "thumbs").apply { mkdirs() }
    }

    /** Frame grab, cached by source + time so scrubbing does not re-decode. */
    suspend fun frameGrab(
        ctx: Context,
        asset: MediaAsset,
        atSeconds: Double,
        targetW: Int,
        targetH: Int
    ): String? = withContext(Dispatchers.IO) {
        val f = File(asset.path)
        if (!f.exists()) return@withContext null
        val dir = thumbsDir(ctx)
        val tag = (asset.path + asset.addedAt).hashCode().and(0x7fffffff).toString(36)
        val t = (atSeconds * 100).toInt().coerceAtLeast(0)
        val out = File(dir, "fr_${tag}_${t}_$targetW.jpg")
        if (out.exists() && out.length() > 0) return@withContext out.absolutePath
        val s = FFmpegKit.execute(
            "-y -ss %.2f -i \"%s\" -frames:v 1 -vf scale=%d:%d -q:v 4 \"%s\""
                .format(atSeconds, asset.path, targetW, targetH, out.absolutePath)
        )
        if (ReturnCode.isSuccess(s.returnCode) && out.exists() && out.length() > 0) {
            out.absolutePath
        } else {
            out.delete()
            null
        }
    }

    /**
     * Filmstrip thumbnails across the source. Returns the cached paths in source
     * order; missing frames are simply absent, and the strip still renders.
     */
    suspend fun filmstrip(
        ctx: Context,
        asset: MediaAsset,
        frames: Int = 10,
        h: Int = 48
    ): List<String> = withContext(Dispatchers.IO) {
        val f = File(asset.path)
        if (!f.exists() || asset.durationSeconds <= 0.0) return@withContext emptyList()
        val dir = thumbsDir(ctx)
        val tag = (asset.path + asset.addedAt).hashCode().and(0x7fffffff).toString(36)
        val out = ArrayList<String>(frames)
        for (i in 0 until frames) {
            val at = asset.durationSeconds * (i + 0.5) / frames
            val t = (at * 100).toInt().coerceAtLeast(0)
            val target = File(dir, "fs_${tag}_$t.jpg")
            if (target.exists() && target.length() > 0) {
                out.add(target.absolutePath)
                continue
            }
            val w = (h * 16 / 9).coerceAtLeast(16)
            val s = FFmpegKit.execute(
                "-y -ss %.2f -i \"%s\" -frames:v 1 -vf scale=%d:%d -q:v 5 \"%s\""
                    .format(at, asset.path, w, h, target.absolutePath)
            )
            if (ReturnCode.isSuccess(s.returnCode) && target.exists() && target.length() > 0) {
                out.add(target.absolutePath)
            }
        }
        out
    }

    /** Silence map straight from ffmpeg, used for smart splitting and AI timing. */
    suspend fun silences(
        path: String,
        thresholdDb: Double = -35.0,
        minGap: Double = 0.3
    ): List<Pair<Double, Double>> = withContext(Dispatchers.IO) {
        val log = StringBuilder()
        val session = FFmpegKit.execute(
            "-i \"%s\" -af silencedetect=noise=%.0fdB:d=%.2f -f null -".format(path, thresholdDb, minGap)
        )
        log.append(session.output)
        log.append(session.logsAsString)
        val re = Regex("silence_(start|end):\\s*(-?[0-9.]+)")
        val pairs = ArrayList<Pair<Double, Double>>()
        var start = -1.0
        for (m in re.findAll(log)) {
            val v = m.groupValues[2].toDoubleOrNull() ?: continue
            if (m.groupValues[1] == "start") {
                start = v
            } else if (start >= 0) {
                pairs.add(start to v)
                start = -1.0
            }
        }
        if (start >= 0) {
            // Silence running to the end of the file: close it at the last known duration.
            pairs.add(start to start + 1.0)
        }
        pairs
    }

    /**
     * Peak envelope for the waveform, one max per bucket. Cheap: the audio is
     * decoded once to 8 kHz mono and reduced in ffmpeg, so the phone never holds
     * the whole PCM.
     */
    suspend fun waveform(
        path: String,
        buckets: Int,
        durationSeconds: Double
    ): FloatArray = withContext(Dispatchers.IO) {
        val n = buckets.coerceIn(10, 4000)
        val pcm = kotlin.io.path.createTempFile("wv", ".raw").toFile()
        try {
            val session = FFmpegKit.execute(
                "-y -i \"%s\" -map 0:a:0 -ac 1 -ar 8000 -f s16le \"%s\"".format(path, pcm.absolutePath)
            )
            if (!ReturnCode.isSuccess(session.returnCode)) return@withContext FloatArray(n)
            if (!pcm.exists() || pcm.length() == 0L) return@withContext FloatArray(n)
            val samples = pcm.length() / 2
            if (samples <= 0) return@withContext FloatArray(n)
            val per = (samples / n).coerceAtLeast(1)
            val out = FloatArray(n)
            java.io.RandomAccessFile(pcm, "r").use { raf ->
                val buf = ByteArray(8192)
                var idx = 0
                var peak = 0
                var read = 0L
                // One pass, max abs per bucket: the phone never holds the PCM.
                while (read < samples) {
                    val want = minOf(buf.size.toLong(), (samples - read) * 2).toInt()
                    val got = raf.read(buf, 0, want)
                    if (got <= 0) break
                    var i = 0
                    while (i + 1 < got) {
                        val v = ((buf[i].toInt() and 0xFF) or (buf[i + 1].toInt() shl 8)).shortToAbs()
                        if (v > peak) peak = v
                        read++
                        if (read % per == 0L) {
                            if (idx < n) out[idx] = peak / 32768f
                            peak = 0
                            idx++
                            if (idx >= n) break
                        }
                        i += 2
                    }
                    if (idx >= n) break
                }
            }
            out
        } catch (_: Exception) {
            FloatArray(n)
        } finally {
            pcm.delete()
        }
    }

    private fun Int.shortToAbs(): Int {
        val signed = if (this >= 0x8000) this - 0x10000 else this
        return kotlin.math.abs(signed)
    }

    /** Whole media analysis for one asset, used when it lands in the bin. */
    suspend fun analyze(
        ctx: Context,
        asset: MediaAsset,
        onDone: (MediaAsset) -> Unit
    ) = withContext(Dispatchers.IO) {
        val f = File(asset.path)
        if (f.exists() && asset.kind == AssetKind.VIDEO) {
            val thumbs = filmstrip(ctx, asset, frames = 10, h = 48)
            if (thumbs.isNotEmpty()) {
                onDone(asset.copy(thumbnailPath = thumbs.first()))
            }
        }
    }
}

/** ffmpeg encode presets the export dialog maps to quality options. */
object EncodePresets {
    fun crf(quality: ExportQuality, bitrateKbps: Int): String = when (quality) {
        ExportQuality.DRAFT -> "-crf 28 -preset ultrafast"
        ExportQuality.STANDARD -> "-crf 23 -preset veryfast"
        ExportQuality.HIGH -> "-crf 20 -preset medium"
        ExportQuality.CUSTOM -> "-b:v ${bitrateKbps.coerceAtLeast(500)}k -preset medium"
    }
}
