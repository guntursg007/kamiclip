package com.kamiclip.kaminarich

import android.content.Context
import android.content.SharedPreferences

object Prefs {

    private const val NAME = "kamiclip_prefs"

    private fun sp(ctx: Context): SharedPreferences =
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    fun save(ctx: Context, baseUrl: String, apiKey: String, model: String) {
        sp(ctx).edit()
            .putString("base_url", baseUrl)
            .putString("api_key", apiKey)
            .putString("model", model)
            .apply()
    }

    fun baseUrl(ctx: Context): String =
        sp(ctx).getString("base_url", "https://openrouter.ai/api/v1") ?: ""

    fun apiKey(ctx: Context): String = sp(ctx).getString("api_key", "") ?: ""

    fun model(ctx: Context): String = sp(ctx).getString("model", "") ?: ""

    fun hasKey(ctx: Context): Boolean = apiKey(ctx).isNotBlank()

    fun batteryAsked(ctx: Context): Boolean = sp(ctx).getBoolean("battery_asked", false)

    fun setBatteryAsked(ctx: Context) {
        sp(ctx).edit().putBoolean("battery_asked", true).apply()
    }

    fun qualityCheck(ctx: Context): Boolean = sp(ctx).getBoolean("qc", true)

    fun setQualityCheck(ctx: Context, on: Boolean) {
        sp(ctx).edit().putBoolean("qc", on).apply()
    }

    fun strictMode(ctx: Context): Boolean = sp(ctx).getBoolean("strict", false)

    fun setStrictMode(ctx: Context, on: Boolean) {
        sp(ctx).edit().putBoolean("strict", on).apply()
    }

    fun autoCut(ctx: Context): Boolean = sp(ctx).getBoolean("auto_cut", false)

    fun setAutoCut(ctx: Context, on: Boolean) {
        sp(ctx).edit().putBoolean("auto_cut", on).apply()
    }

    /** Auto Clip popup toggles (editor tool strip + AI pane share these). */
    fun autoClipAutoCut(ctx: Context): Boolean =
        sp(ctx).getBoolean("autoclip_autocut", true)

    fun setAutoClipAutoCut(ctx: Context, on: Boolean) {
        sp(ctx).edit().putBoolean("autoclip_autocut", on).apply()
    }

    fun autoClipSilence(ctx: Context): Boolean =
        sp(ctx).getBoolean("autoclip_silence", false)

    fun setAutoClipSilence(ctx: Context, on: Boolean) {
        sp(ctx).edit().putBoolean("autoclip_silence", on).apply()
    }

    fun autoClipCaptions(ctx: Context): Boolean =
        sp(ctx).getBoolean("autoclip_captions", true)

    fun setAutoClipCaptions(ctx: Context, on: Boolean) {
        sp(ctx).edit().putBoolean("autoclip_captions", on).apply()
    }

    /** 0 means no clip limit: the AI decides how many clips fit the budget. */
    fun clipCount(ctx: Context): Int = sp(ctx).getInt("clip_count", 5)

    fun setClipCount(ctx: Context, n: Int) {
        sp(ctx).edit().putInt("clip_count", n).apply()
    }

    fun targetSeconds(ctx: Context): Int = sp(ctx).getInt("target_seconds", 60)

    fun setTargetSeconds(ctx: Context, n: Int) {
        sp(ctx).edit().putInt("target_seconds", n).apply()
    }

    /** Source download height for YouTube: 480, 720 or 1080. */
    fun downloadHeight(ctx: Context): Int = sp(ctx).getInt("download_height", 720)

    fun setDownloadHeight(ctx: Context, height: Int) {
        sp(ctx).edit().putInt("download_height", height).apply()
    }

    fun size(ctx: Context): String = sp(ctx).getString("size", "720") ?: "720"

    fun setSize(ctx: Context, size: String) {
        sp(ctx).edit().putString("size", size).apply()
    }
}
