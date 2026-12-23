package com.jarvis.assistant

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Talks to Claude through the Anthropic Messages API and runs tool calls in a loop. */
class Brain(
    private val apiKey: String,
    private val system: String,
    private val tools: JSONArray,
) {
    private var messages = JSONArray()

    fun reset() {
        messages = JSONArray()
    }

    suspend fun chat(user: String, exec: suspend (String, JSONObject) -> String): String {
        if (messages.length() > 30) messages = JSONArray()
        messages.put(JSONObject().put("role", "user").put("content", user))
        repeat(8) {
            val resp = withContext(Dispatchers.IO) { post() }
            val content = resp.getJSONArray("content")
            messages.put(JSONObject().put("role", "assistant").put("content", content))
            if (resp.optString("stop_reason") != "tool_use") return textOf(content)

            val results = JSONArray()
            for (i in 0 until content.length()) {
                val block = content.getJSONObject(i)
                if (block.getString("type") == "tool_use") {
                    val out = try {
                        exec(block.getString("name"), block.getJSONObject("input"))
                    } catch (e: Exception) {
                        "Error: ${e.message}"
                    }
                    results.put(
                        JSONObject()
                            .put("type", "tool_result")
                            .put("tool_use_id", block.getString("id"))
                            .put("content", out)
                    )
                }
            }
            messages.put(JSONObject().put("role", "user").put("content", results))
        }
        return "I got a bit carried away there, boss. Try that again?"
    }

    private fun textOf(content: JSONArray): String {
        val sb = StringBuilder()
        for (i in 0 until content.length()) {
            val b = content.getJSONObject(i)
            if (b.getString("type") == "text") sb.append(b.getString("text"))
        }
        return sb.toString().trim().ifBlank { "Done." }
    }

    private fun post(): JSONObject {
        val body = JSONObject()
            .put("model", "claude-sonnet-5-5")
            .put("max_tokens", 1024)
            .put("system", system)
            .put("tools", tools)
            .put("messages", messages)
        val conn = URL("https://api.anthropic.com/v1/messages").openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.connectTimeout = 15000
        conn.readTimeout = 60000
        conn.doOutput = true
        conn.setRequestProperty("x-api-key", apiKey)
        conn.setRequestProperty("anthropic-version", "2023-06-01")
        conn.setRequestProperty("content-type", "application/json")
        conn.outputStream.use { it.write(body.toString().toByteArray()) }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = stream.bufferedReader().use { it.readText() }
        if (code !in 200..299) throw Exception("API error $code: ${text.take(200)}")
        return JSONObject(text)
    }
}
