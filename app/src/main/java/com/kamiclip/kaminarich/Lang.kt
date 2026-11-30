package com.kamiclip.kaminarich

import android.content.Context
import androidx.annotation.StringRes

/**
 * Resource access for code that has no Activity: the service, the renderer, the
 * extractor. Initialised once from Application, so every user-facing string
 * follows the device language (values/ = English, values-in/ = Indonesian).
 */
object Lang {

    private var app: Context? = null

    fun init(ctx: Context) {
        app = ctx.applicationContext
    }

    fun s(@StringRes id: Int, vararg args: Any): String {
        val ctx = app ?: return id.toString()
        return if (args.isEmpty()) ctx.getString(id) else ctx.getString(id, *args)
    }
}
