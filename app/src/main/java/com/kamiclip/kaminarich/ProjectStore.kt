package com.kamiclip.kaminarich

import android.content.Context
import androidx.core.content.FileProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Persistent projects. Every fetched/imported video becomes its own project
 * folder so an old video is never overwritten by a new one:
 *
 *   projects/<id>/
 *     project.json     name, source title, url, duration, timestamps, prompt
 *     video.<ext>      the downloaded/imported source video
 *     transkrip.txt    transcript/script (may be empty)
 *     momen.json       analysed clips + duration advice
 *     hasil/           copies of rendered clips
 *     hasil.json       rendered file list
 *
 * The folder id never changes; rename only edits the display name in
 * project.json, so paths inside a session stay valid.
 *
 * Root is Download/kamiclip/projects when direct storage is granted (survives
 * uninstall), otherwise the app external dir. Listing scans both roots so
 * projects made before the grant are still visible after it.
 */
object ProjectStore {

    data class Project(
        val id: String,
        val dir: File,
        var name: String,
        val title: String,
        val url: String,
        val duration: Double,
        val createdAt: Long,
        var updatedAt: Long,
        val videoFile: String,
        /** User's custom moment instruction for this project. */
        var prompt: String = ""
    )

    data class Session(
        val project: Project,
        val source: VideoSource,
        val transcript: String,
        val clips: List<ClipSegment>,
        val advice: DurationAdvice.Advice?,
        val outputs: List<ClipFile>
    )

    private fun roots(ctx: Context): List<File> {
        val list = mutableListOf<File>()
        if (Storage.direct()) list.add(File(Storage.publicRoot(), "projects"))
        val app = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "projects")
        if (list.none { it.absolutePath == app.absolutePath }) list.add(app)
        return list
    }

    private fun writeRoot(ctx: Context): File =
        roots(ctx).first().apply { mkdirs() }

    fun slug(text: String): String =
        text.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(40)
            .ifBlank { "video" }

    /**
     * Creates a new project and MOVES the source video into it, so the
     * download lives with its transcript instead of loose in a shared dir
     * where the next fetch of the same title would overwrite it.
     */
    fun create(ctx: Context, source: VideoSource, transcript: String, url: String): Project {
        val stamp = System.currentTimeMillis()
        val id = "${stamp}_${slug(source.title)}"
        val dir = File(writeRoot(ctx), id).apply { mkdirs() }
        val srcFile = File(source.file)
        val ext = srcFile.extension.ifBlank { "mp4" }
        val dest = File(dir, "video.$ext")
        moveFile(srcFile, dest)
        val p = Project(
            id = id, dir = dir, name = source.title, title = source.title,
            url = url, duration = source.duration,
            createdAt = stamp, updatedAt = stamp, videoFile = dest.name
        )
        saveMeta(p)
        File(dir, "transkrip.txt").writeText(transcript)
        return p
    }

    fun list(ctx: Context): List<Project> {
        val seen = mutableMapOf<String, Project>()
        for (root in roots(ctx)) {
            root.listFiles()?.filter { it.isDirectory }?.forEach { dir ->
                val p = readMeta(dir) ?: return@forEach
                if (!seen.containsKey(p.id)) seen[p.id] = p
            }
        }
        return seen.values.sortedByDescending { it.updatedAt }
    }

    fun rename(p: Project, newName: String): Project {
        val clean = newName.trim().ifBlank { p.name }
        val updated = p.copy(name = clean, updatedAt = System.currentTimeMillis())
        saveMeta(updated)
        return updated
    }

    /** Saves the custom AI prompt with the project, so reopening restores it. */
    fun savePrompt(p: Project, prompt: String) {
        if (p.prompt == prompt) return
        p.prompt = prompt
        touch(p)
    }

    fun saveTranscript(p: Project, transcript: String) {
        File(p.dir, "transkrip.txt").writeText(transcript)
        touch(p)
    }

    fun saveAnalysis(p: Project, clips: List<ClipSegment>, advice: DurationAdvice.Advice?) {
        val o = JSONObject()
        o.put("clips", JSONArray().apply { clips.forEach { put(it.toJson()) } })
        if (advice != null) {
            o.put("advice", JSONObject().apply {
                put("requested", advice.requested)
                put("suggested", advice.suggested)
                put("requestedCount", advice.requestedCount)
                put("suggestedCount", advice.suggestedCount)
                put("reason", advice.reason)
                put("matches", advice.matches)
            })
        }
        File(p.dir, "momen.json").writeText(o.toString())
        touch(p)
    }

    /**
     * Copies rendered files into the project so reopening the session shows
     * its results even if the Download copies were moved or deleted.
     * Returns ClipFiles pointing at the project copies.
     */
    fun saveOutputs(ctx: Context, p: Project, files: List<ClipFile>): List<ClipFile> {
        val outDir = File(p.dir, "hasil").apply { mkdirs() }
        val saved = files.mapNotNull { f ->
            val dest = File(outDir, f.name)
            val ok = try {
                val src = f.path.takeIf { it.isNotBlank() }?.let { File(it) }
                when {
                    src != null && src.exists() && src.absolutePath != dest.absolutePath -> {
                        src.copyTo(dest, overwrite = true); true
                    }
                    dest.exists() && dest.length() > 0 -> true
                    f.uri.isNotBlank() -> {
                        ctx.contentResolver.openInputStream(android.net.Uri.parse(f.uri))
                            ?.use { input -> dest.outputStream().use { input.copyTo(it) } }
                        dest.exists() && dest.length() > 0
                    }
                    else -> false
                }
            } catch (_: Exception) {
                false
            }
            if (!ok) null else ClipFile(
                name = dest.name,
                displayPath = "projects/${p.id}/hasil/${dest.name}",
                uri = FileProvider.getUriForFile(
                    ctx, "${ctx.packageName}.fileprovider", dest
                ).toString(),
                sizeBytes = dest.length(),
                path = dest.absolutePath
            )
        }
        File(p.dir, "hasil.json").writeText(
            JSONArray().apply {
                saved.forEach { f ->
                    put(JSONObject().apply {
                        put("name", f.name)
                        put("size", f.sizeBytes)
                    })
                }
            }.toString()
        )
        touch(p)
        return saved
    }

    /** Reopens a session: source, transcript, clips and results as they were. */
    fun open(ctx: Context, p: Project): Session? {
        val video = File(p.dir, p.videoFile)
        if (!video.exists() || video.length() == 0L) return null
        val transcript = File(p.dir, "transkrip.txt")
            .takeIf { it.exists() }?.readText().orEmpty()
        var clips = emptyList<ClipSegment>()
        var advice: DurationAdvice.Advice? = null
        val momen = File(p.dir, "momen.json")
        if (momen.exists()) {
            try {
                val o = JSONObject(momen.readText())
                val arr = o.optJSONArray("clips")
                if (arr != null) {
                    clips = (0 until arr.length()).map { ClipSegment.fromJson(arr.getJSONObject(it)) }
                }
                val a = o.optJSONObject("advice")
                if (a != null) {
                    advice = DurationAdvice.Advice(
                        requested = a.optInt("requested", 60),
                        suggested = a.optInt("suggested", 60),
                        requestedCount = a.optInt("requestedCount", 0),
                        suggestedCount = a.optInt("suggestedCount", 0),
                        reason = a.optString("reason", ""),
                        matches = a.optBoolean("matches", true)
                    )
                }
            } catch (_: Exception) {
            }
        }
        var outputs = emptyList<ClipFile>()
        val hasil = File(p.dir, "hasil.json")
        if (hasil.exists()) {
            try {
                val arr = JSONArray(hasil.readText())
                outputs = (0 until arr.length()).mapNotNull { i ->
                    val name = arr.getJSONObject(i).optString("name", "")
                    val f = File(File(p.dir, "hasil"), name)
                    if (name.isBlank() || !f.exists()) null else ClipFile(
                        name = f.name,
                        displayPath = "projects/${p.id}/hasil/${f.name}",
                        uri = FileProvider.getUriForFile(
                            ctx, "${ctx.packageName}.fileprovider", f
                        ).toString(),
                        sizeBytes = f.length(),
                        path = f.absolutePath
                    )
                }
            } catch (_: Exception) {
            }
        }
        touch(p)
        return Session(
            project = p,
            source = VideoSource(video.absolutePath, p.title, p.duration),
            transcript = transcript,
            clips = clips,
            advice = advice,
            outputs = outputs
        )
    }

    private fun touch(p: Project) {
        p.updatedAt = System.currentTimeMillis()
        saveMeta(p)
    }

    private fun saveMeta(p: Project) {
        val o = JSONObject().apply {
            put("id", p.id)
            put("name", p.name)
            put("title", p.title)
            put("url", p.url)
            put("duration", p.duration)
            put("createdAt", p.createdAt)
            put("updatedAt", p.updatedAt)
            put("videoFile", p.videoFile)
            put("prompt", p.prompt)
        }
        File(p.dir, "project.json").writeText(o.toString())
    }

    private fun readMeta(dir: File): Project? {
        val f = File(dir, "project.json")
        if (!f.exists()) return null
        return try {
            val o = JSONObject(f.readText())
            Project(
                id = o.optString("id", dir.name),
                dir = dir,
                name = o.optString("name", dir.name),
                title = o.optString("title", dir.name),
                url = o.optString("url", ""),
                duration = o.optDouble("duration", 0.0),
                createdAt = o.optLong("createdAt", dir.lastModified()),
                updatedAt = o.optLong("updatedAt", dir.lastModified()),
                videoFile = o.optString("videoFile", "video.mp4"),
                prompt = o.optString("prompt", "")
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun moveFile(src: File, dest: File) {
        if (src.absolutePath == dest.absolutePath) return
        if (src.renameTo(dest)) return
        src.copyTo(dest, overwrite = true)
        src.delete()
    }
}
