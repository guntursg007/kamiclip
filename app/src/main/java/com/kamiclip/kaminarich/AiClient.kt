package com.kamiclip.kaminarich

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

/**
 * Thin OpenAI-compatible transport. No prompting logic here: the pipeline in
 * [StoryClipper] decides what to ask.
 */
object AiClient {

    /** A message part: either text or an image file on disk. */
    sealed class Part {
        data class Text(val text: String) : Part()
        data class Image(val path: String, val label: String = "") : Part()
    }

    private fun apiRoot(base: String): String {
        var b = base.trim().trimEnd('/')
        require(b.isNotEmpty()) { Lang.s(R.string.err_no_base) }
        if (b.endsWith("/chat/completions")) b = b.dropLast("/chat/completions".length)
        if (b.endsWith("/models")) b = b.dropLast("/models".length)
        return b
    }

    private fun request(
        url: String,
        apiKey: String,
        payload: JSONObject? = null,
        method: String = "GET"
    ): JSONObject {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 20000
        conn.readTimeout = 300000
        conn.setRequestProperty("Authorization", "Bearer $apiKey")
        conn.setRequestProperty("Content-Type", "application/json")
        conn.requestMethod = method
        if (payload != null) {
            conn.doOutput = true
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(payload.toString()) }
        }
        val code = conn.responseCode
        val body = try {
            BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { it.readText() }
        } catch (e: Exception) {
            try {
                conn.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            } catch (e2: Exception) {
                ""
            }
        }
        conn.disconnect()
        if (code !in 200..299) throw RuntimeException("API error HTTP $code: ${body.take(500)}")
        return JSONObject(body)
    }

    fun fetchModels(baseUrl: String, apiKey: String): List<String> {
        val data = request(apiRoot(baseUrl) + "/models", apiKey)
        val arr = data.optJSONArray("data") ?: JSONArray()
        return (0 until arr.length())
            .map { arr.optJSONObject(it)?.optString("id") ?: "" }
            .filter { it.isNotBlank() }
            .sorted()
    }

    /**
     * One completion. Images are inlined as data URLs; providers that reject
     * `response_format` are retried without it.
     */
    fun complete(
        baseUrl: String,
        apiKey: String,
        model: String,
        system: String,
        parts: List<Part>,
        temperature: Double = 0.2,
        json: Boolean = true
    ): String {
        require(model.isNotBlank()) { Lang.s(R.string.err_no_model) }

        val content = JSONArray()
        for (p in parts) {
            when (p) {
                is Part.Text -> content.put(
                    JSONObject().put("type", "text").put("text", p.text)
                )
                is Part.Image -> {
                    val b64 = try {
                        Base64.encodeToString(File(p.path).readBytes(), Base64.NO_WRAP)
                    } catch (e: Exception) {
                        continue
                    }
                    if (p.label.isNotBlank()) {
                        content.put(JSONObject().put("type", "text").put("text", p.label))
                    }
                    content.put(
                        JSONObject().put("type", "image_url")
                            .put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$b64"))
                    )
                }
            }
        }

        val messages = JSONArray()
            .put(JSONObject().put("role", "system").put("content", system))
            .put(JSONObject().put("role", "user").put("content", content))

        val payload = JSONObject()
            .put("model", model)
            .put("messages", messages)
            .put("temperature", temperature)

        val url = apiRoot(baseUrl) + "/chat/completions"
        val data = if (json) {
            try {
                request(
                    url, apiKey,
                    JSONObject(payload.toString())
                        .put("response_format", JSONObject().put("type", "json_object")),
                    "POST"
                )
            } catch (e: Exception) {
                val msg = e.message ?: ""
                if (msg.contains("response_format") || msg.contains("HTTP 400")) {
                    request(url, apiKey, payload, "POST")
                } else {
                    throw e
                }
            }
        } else {
            request(url, apiKey, payload, "POST")
        }

        val raw = data.getJSONArray("choices").getJSONObject(0)
            .getJSONObject("message").get("content").toString()
        return stripFence(raw)
    }

    fun completeJson(
        baseUrl: String,
        apiKey: String,
        model: String,
        system: String,
        parts: List<Part>,
        temperature: Double = 0.2
    ): JSONObject {
        val text = complete(baseUrl, apiKey, model, system, parts, temperature)
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) throw RuntimeException("Model tidak mengembalikan JSON.")
        return JSONObject(text.substring(start, end + 1))
    }

    private fun stripFence(s: String): String =
        s.replace(Regex("^```(?:json)?\\s*|\\s*```$"), "").trim()
}
