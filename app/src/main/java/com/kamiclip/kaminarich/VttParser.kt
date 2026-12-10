package com.kamiclip.kaminarich

import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/**
 * Subtitle to timestamped transcript.
 * YouTube now serves TTML by default; VTT/SRT still supported.
 */
object VttParser {

    fun parse(raw: String): String {
        val text = raw.trim()
        return when {
            text.startsWith("<?xml") || text.contains("<tt ") || text.contains("<tt\n") -> parseTtml(text)
            text.contains("WEBVTT") || text.contains("-->") -> parseVtt(text)
            else -> ""
        }
    }

    private fun parseTtml(raw: String): String {
        val out = StringBuilder()
        var last = ""
        val pRegex = Regex("<p\\b([^>]*)>(.*?)</p>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        for (m in pRegex.findAll(raw)) {
            val attrs = m.groupValues[1]
            val body = m.groupValues[2]
            val begin = Regex("\\bbegin=\"([^\"]+)\"").find(attrs)?.groupValues?.get(1) ?: continue
            val start = parseClock(begin)
            val text = clean(body)
            if (text.isEmpty() || text == last) continue
            out.append("[").append(fmtSec(start)).append("] ").append(text).append("\n")
            last = text
        }
        return out.toString().trim()
    }

    private fun parseVtt(raw: String): String {
        val out = StringBuilder()
        var last = ""
        val blocks = raw.split(Regex("\\r?\\n\\s*\\r?\\n"))
        for (block in blocks) {
            val lines = block.lines().map { it.trim() }.filter { it.isNotEmpty() }
            val timing = lines.firstOrNull { "-->" in it } ?: continue
            val text = clean(lines.filter { it != timing && !it.startsWith("WEBVTT") }.joinToString(" "))
            if (text.isEmpty() || text == last) continue
            val start = parseClock(timing.substringBefore("-->").trim())
            out.append("[").append(fmtSec(start)).append("] ").append(text).append("\n")
            last = text
        }
        return out.toString().trim()
    }

    private fun clean(s: String): String = s
        .replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), " ")
        .replace(Regex("<[^>]+>"), "")
        .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
        .replace("&quot;", "\"").replace("&#39;", "'").replace("&apos;", "'")
        .replace("&nbsp;", " ")
        .replace(Regex("\\s+"), " ")
        .trim()

    /** Accepts "00:01:02.345", "00:01:02,345", "1:02.345", "62.5". */
    private fun parseClock(v: String): Double {
        val norm = v.replace(',', '.').trim()
        val parts = norm.split(':')
        return try {
            when (parts.size) {
                3 -> parts[0].toDouble() * 3600 + parts[1].toDouble() * 60 + parts[2].toDouble()
                2 -> parts[0].toDouble() * 60 + parts[1].toDouble()
                else -> norm.toDouble()
            }
        } catch (_: Exception) {
            0.0
        }
    }

    /** Precise seconds for the transcript the model reads, e.g. 123.4. */
    fun fmtSec(sec: Double): String = String.format(Locale.US, "%.1f", sec)

    fun fmtT(sec: Double): String {
        val s = sec.toInt()
        return String.format(Locale.US, "%02d:%02d", s / 60, s % 60)
    }

    fun readUrlText(url: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 20000
        conn.readTimeout = 30000
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("User-Agent", "Mozilla/5.0")
        try {
            val code = conn.responseCode
            if (code !in 200..299) return ""
            val reader = BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8))
            return reader.use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }
}
