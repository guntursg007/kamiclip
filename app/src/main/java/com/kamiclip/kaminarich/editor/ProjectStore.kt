package com.kamiclip.kaminarich.editor

import android.content.Context
import java.io.File
import org.json.JSONObject

/**
 * Project persistence. One JSON file per project, media stays where it is and
 * only its path is referenced. Autosave writes the same file, so recovery is
 * just reopening the newest one.
 */
object ProjectStore {

    private const val DIR = "projects"
    private const val AUTOSAVE = "autosave"

    fun dir(ctx: Context): File {
        val base = ctx.getExternalFilesDir(null) ?: ctx.filesDir
        return File(base, DIR).apply { mkdirs() }
    }

    private fun fileFor(ctx: Context, id: String): File = File(dir(ctx), "$id.json")

    fun save(ctx: Context, project: Project): File {
        val f = fileFor(ctx, project.id)
        val tmp = File(f.parentFile, "${f.name}.tmp")
        tmp.writeText(project.toJson().toString(2))
        if (f.exists()) f.delete()
        if (!tmp.renameTo(f)) {
            tmp.copyTo(f, overwrite = true)
            tmp.delete()
        }
        return f
    }

    /** Autosave goes to a fixed name, so the newest state is always recoverable. */
    fun autosave(ctx: Context, project: Project) {
        val f = File(dir(ctx), "$AUTOSAVE.json")
        val tmp = File(f.parentFile, "$AUTOSAVE.json.tmp")
        tmp.writeText(project.toJson().toString(2))
        if (f.exists()) f.delete()
        if (!tmp.renameTo(f)) {
            tmp.copyTo(f, overwrite = true)
            tmp.delete()
        }
    }

    fun loadAutosave(ctx: Context): Project? = loadFile(File(dir(ctx), "$AUTOSAVE.json"))

    fun load(ctx: Context, id: String): Project? = loadFile(fileFor(ctx, id))

    fun list(ctx: Context): List<Project> {
        val files = dir(ctx).listFiles { f -> f.name.endsWith(".json") && f.name != "$AUTOSAVE.json" } ?: return emptyList()
        return files.mapNotNull { loadFile(it) }.sortedByDescending { it.updatedAt }
    }

    fun delete(ctx: Context, id: String): Boolean = fileFor(ctx, id).delete()

    private fun loadFile(f: File): Project? {
        if (!f.exists()) return null
        return try {
            val o = JSONObject(f.readText())
            if (o.optInt("schema", 0) != Project.SCHEMA) null else Project.from(o)
        } catch (_: Exception) {
            null
        }
    }
}
