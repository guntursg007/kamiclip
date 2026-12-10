package com.kamiclip.kaminarich

import android.content.ContentValues
import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import java.io.File

/**
 * One finished clip that is already sitting in Download/kamiclip.
 *
 * [path] is the real absolute file path, which is empty when the file only
 * exists as a MediaStore item. [uri] is always usable for playback and sharing,
 * and [displayPath] is what the user reads. Keeping all three is what stops the
 * UI from opening a label as if it were a path.
 */
data class ClipFile(
    val name: String,
    val displayPath: String,
    val uri: String,
    val sizeBytes: Long,
    val path: String = ""
)

/**
 * Everything lives in Download/kamiclip: work files in `kerja/`, results at the
 * top level.
 *
 * Android 11+ blocks plain File writes into shared Download, so there are two
 * modes:
 *  - direct: "All files access" (or legacy storage) is granted, so ffmpeg writes
 *    straight into Download/kamiclip. No copy, no double storage.
 *  - media store: results render in a staged app dir, then get published into
 *    Download/kamiclip through MediaStore and the staged copy is deleted.
 */
object Storage {

    const val FOLDER = "kamiclip"
    private const val WORK = "kerja"

    fun publicRoot(): File = File(
        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
        FOLDER
    )

    fun direct(): Boolean = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> Environment.isExternalStorageManager()
        Build.VERSION.SDK_INT == Build.VERSION_CODES.Q -> Environment.isExternalStorageLegacy()
        else -> true
    }

    /** True when the user still has to grant "All files access" for direct writes. */
    fun needsAllFiles(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()

    fun folderLabel(): String = "Download/$FOLDER"

    /** ffmpeg temp dir: Download/kamiclip/kerja when writable, else the app dir. */
    fun workDir(ctx: Context): File {
        if (direct()) {
            val f = File(publicRoot(), WORK)
            if (f.mkdirs() || f.isDirectory) {
                val probe = File(f, ".probe")
                try {
                    probe.writeText("ok")
                    probe.delete()
                    return f
                } catch (_: Exception) {
                    probe.delete()
                }
            }
        }
        return File(ctx.getExternalFilesDir(null), WORK).apply { mkdirs() }
    }

    /** Where ffmpeg renders before publishing, when direct writes are unavailable. */
    fun stageDir(ctx: Context): File =
        File(ctx.getExternalFilesDir(null), "stage").apply { mkdirs() }

    /** Directory ffmpeg should write final clips into. */
    fun outputDir(ctx: Context): File =
        if (direct()) publicRoot().apply { mkdirs() } else stageDir(ctx)

    /**
     * Moves a rendered file into Download/kamiclip and returns a shareable entry.
     * A file that is already there is left untouched.
     */
    fun publish(ctx: Context, src: File, name: String, mime: String = "video/mp4"): ClipFile {
        val root = publicRoot()
        if (src.parentFile?.absolutePath == root.absolutePath) {
            return ClipFile(
                src.name, folderLabel() + "/" + src.name, fileUri(ctx, src),
                src.length(), src.absolutePath
            )
        }
        if (direct() || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            root.mkdirs()
            val dest = uniqueTarget(root, name)
            src.copyTo(dest, overwrite = true)
            src.delete()
            return ClipFile(
                dest.name, folderLabel() + "/" + dest.name, fileUri(ctx, dest),
                dest.length(), dest.absolutePath
            )
        }
        val cf = publishMediaStore(ctx, src, name, mime)
        src.delete()
        return cf
    }

    private fun fileUri(ctx: Context, f: File): String =
        FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", f).toString()

    private fun uniqueTarget(dir: File, name: String): File {
        val base = name.substringBeforeLast('.', name)
        val ext = name.substringAfterLast('.', "mp4")
        var f = File(dir, name)
        var i = 2
        while (f.exists()) {
            f = File(dir, "${base}_$i.$ext")
            i++
        }
        return f
    }

    private fun publishMediaStore(ctx: Context, src: File, name: String, mime: String): ClipFile {
        val resolver = ctx.contentResolver
        val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(
                MediaStore.MediaColumns.RELATIVE_PATH,
                Environment.DIRECTORY_DOWNLOADS + "/" + FOLDER
            )
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val item = resolver.insert(collection, values)
            ?: throw RuntimeException(Lang.s(R.string.err_mediastore_insert, folderLabel()))
        try {
            resolver.openOutputStream(item)?.use { out ->
                src.inputStream().use { it.copyTo(out) }
            } ?: throw RuntimeException(Lang.s(R.string.err_mediastore_write, folderLabel()))
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(item, values, null, null)
        } catch (e: Exception) {
            resolver.delete(item, null, null)
            throw e
        }
        // No file path: MediaStore owns the bytes.
        return ClipFile(name, folderLabel() + "/" + name, item.toString(), src.length(), "")
    }

    /**
     * Copies a finished clip into the gallery (Movies/Kamiclip) through
     * MediaStore, so it shows up in the gallery app. Returns the gallery URI.
     * Works on every Android version without a storage permission.
     */
    fun saveToGallery(ctx: Context, file: ClipFile): Uri {
        val resolver = ctx.contentResolver
        val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        } else {
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(
                    MediaStore.MediaColumns.RELATIVE_PATH,
                    Environment.DIRECTORY_MOVIES + "/Kamiclip"
                )
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
        }
        val item = resolver.insert(collection, values)
            ?: throw RuntimeException("MediaStore insert gagal")
        try {
            resolver.openOutputStream(item)?.use { out ->
                val srcFile = file.path.takeIf { it.isNotBlank() }?.let { File(it) }
                if (srcFile != null && srcFile.exists()) {
                    srcFile.inputStream().use { it.copyTo(out) }
                } else {
                    resolver.openInputStream(Uri.parse(file.uri))?.use { it.copyTo(out) }
                        ?: throw RuntimeException("File hasil tidak terbaca")
                }
            } ?: throw RuntimeException("MediaStore write gagal")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                values.clear()
                values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                resolver.update(item, values, null, null)
            }
        } catch (e: Exception) {
            resolver.delete(item, null, null)
            throw e
        }
        return item
    }

    /**
     * Copies a user-picked video into the work dir. ffmpeg needs a real path, so
     * a content URI has to be materialised first.
     */
    fun importVideo(ctx: Context, uri: Uri): VideoSource {
        val name = displayName(ctx, uri) ?: "video_${System.currentTimeMillis() / 1000}.mp4"
        val dest = File(workDir(ctx), "sumber_${System.currentTimeMillis()}.mp4")
        ctx.contentResolver.openInputStream(uri)?.use { input ->
            dest.outputStream().use { output -> input.copyTo(output, 1 shl 16) }
        } ?: throw RuntimeException(Lang.s(R.string.err_unreadable_pick))
        if (dest.length() == 0L) {
            dest.delete()
            throw RuntimeException(Lang.s(R.string.err_empty_pick))
        }
        val duration = probeDuration(dest)
        if (duration <= 0) {
            dest.delete()
            throw RuntimeException(Lang.s(R.string.err_not_video))
        }
        return VideoSource(dest.absolutePath, name.substringBeforeLast('.'), duration)
    }

    private fun displayName(ctx: Context, uri: Uri): String? {
        return try {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
        } catch (_: Exception) {
            null
        }
    }

    private fun probeDuration(f: File): Double {
        val mmr = MediaMetadataRetriever()
        return try {
            mmr.setDataSource(f.absolutePath)
            val ms = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L
            ms / 1000.0
        } catch (_: Exception) {
            0.0
        } finally {
            try {
                mmr.release()
            } catch (_: Exception) {
            }
        }
    }

    /** Deletes leftover work files older than a day. */
    fun cleanWork(ctx: Context) {
        val dir = workDir(ctx)
        val cutoff = System.currentTimeMillis() - 24L * 3600 * 1000
        dir.listFiles()?.forEach { f ->
            if (f.isFile && f.lastModified() < cutoff) f.delete()
        }
    }
}
