package com.jarvis.assistant

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Set to true to make a running task stop at its next step. */
object Abort {
    @Volatile
    var requested = false
}

/** Keeps only the newest screenshots in the history so long tasks don't grow without limit. */
private fun pruneImages(messages: JSONArray, keep: Int = 2) {
    val found = ArrayList<Pair<JSONArray, Int>>()
    fun scan(arr: JSONArray) {
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val type = o.optString("type")
            if (type == "image" || type == "image_url") found.add(Pair(arr, i))
            else o.optJSONArray("content")?.let { scan(it) }
        }
    }
    for (i in 0 until messages.length()) {
        messages.optJSONObject(i)?.optJSONArray("content")?.let { scan(it) }
    }
    for (k in 0 until found.size - keep) {
        val (arr, idx) = found[k]
        arr.put(idx, JSONObject().put("type", "text").put("text", "[older screenshot removed]"))
    }
}

/** Talks to Claude through the Anthropic Messages API and runs tool calls in a loop. */
class Brain(
    private val apiKey: String,
    private val system: () -> String,
    private val tools: JSONArray,
) : Thinker {
    private var messages = JSONArray()
    override var maxRounds = 8

    override fun reset() {
        messages = JSONArray()
    }

    override suspend fun chat(user: String, exec: suspend (String, JSONObject) -> String, image: String?): String {
        if (messages.length() > 30) messages = JSONArray()
        val first: Any = if (image == null) user else JSONArray()
            .put(JSONObject().put("type", "image").put("source", JSONObject()
                .put("type", "base64").put("media_type", "image/jpeg").put("data", image)))
            .put(JSONObject().put("type", "text").put("text", user))
        messages.put(JSONObject().put("role", "user").put("content", first))
        maxRounds = 8
        Abort.requested = false
        var round = 0
        while (round < maxRounds) {
            round++
            if (Abort.requested) return "Stopped, boss."
            pruneImages(messages)
            val resp = withContext(Dispatchers.IO) { post() }
            val content = resp.getJSONArray("content")
            messages.put(JSONObject().put("role", "assistant").put("content", content))
            if (resp.optString("stop_reason") != "tool_use") {
                var t = textOf(content)
                if (t.isBlank()) {
                    messages.put(JSONObject().put("role", "user").put("content", "Now answer me in one or two short spoken sentences."))
                    val again = withContext(Dispatchers.IO) { post() }.getJSONArray("content")
                    messages.put(JSONObject().put("role", "assistant").put("content", again))
                    t = textOf(again)
                }
                return if (t.isBlank()) "I didn't get an answer that time, boss. Try asking again." else t
            }

            val results = JSONArray()
            for (i in 0 until content.length()) {
                val block = content.getJSONObject(i)
                if (block.getString("type") == "tool_use") {
                    val out = try {
                        exec(block.getString("name"), block.getJSONObject("input"))
                    } catch (e: Exception) {
                        "Error: ${e.message}"
                    }
                    val (img, txt) = Thinker.split(out)
                    val body: Any = if (img == null) txt else JSONArray()
                        .put(JSONObject().put("type", "image").put("source", JSONObject()
                            .put("type", "base64").put("media_type", "image/jpeg").put("data", img)))
                        .put(JSONObject().put("type", "text").put("text", txt))
                    results.put(
                        JSONObject()
                            .put("type", "tool_result")
                            .put("tool_use_id", block.getString("id"))
                            .put("content", body)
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
        return sb.toString().trim()
    }

    /** The tool list never changes, so mark its end as cacheable. Anthropic then skips re-reading it, which makes every reply faster. */
    private fun cachedTools(): JSONArray {
        val copy = JSONArray(tools.toString())
        if (copy.length() > 0) copy.getJSONObject(copy.length() - 1).put("cache_control", JSONObject().put("type", "ephemeral"))
        return copy
    }

    private fun post(): JSONObject {
        val body = JSONObject()
            .put("model", "claude-sonnet-5-5")
            .put("max_tokens", 400)
            .put("system", system())
            .put("tools", cachedTools())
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

/** Anything that can turn a spoken request into a reply, running phone tools along the way. */
interface Thinker {
    suspend fun chat(user: String, exec: suspend (String, JSONObject) -> String, image: String? = null): String
    fun reset()
    var maxRounds: Int

    companion object {
        /** A tool result carrying a screenshot looks like IMG + base64 + IMG + text. */
        const val IMG = "\u0000IMG\u0000"

        fun split(out: String): Pair<String?, String> {
            if (!out.startsWith(IMG)) return Pair(null, out)
            val rest = out.removePrefix(IMG)
            val end = rest.indexOf(IMG)
            if (end < 0) return Pair(null, out)
            return Pair(rest.substring(0, end), rest.substring(end + IMG.length))
        }
    }
}

/** Same job as Brain, but through any OpenAI-style provider (Groq, OpenRouter, Gemini's compatible endpoint and so on). */
class OpenAiBrain(
    private val base: String,
    private val apiKey: String,
    private val model: String,
    private val system: () -> String,
    anthropicTools: JSONArray,
) : Thinker {
    private val tools = JSONArray().also { out ->
        for (i in 0 until anthropicTools.length()) {
            val t = anthropicTools.getJSONObject(i)
            out.put(
                JSONObject().put("type", "function").put(
                    "function",
                    JSONObject()
                        .put("name", t.getString("name"))
                        .put("description", shortText(t.getString("description"), 110))
                        .put("parameters", slim(t.getJSONObject("input_schema")))
                )
            )
        }
    }
    private var messages = fresh()
    override var maxRounds = 8

    companion object {
        /** First sentence only, so free providers with daily token caps last longer. */
        fun shortText(s: String, max: Int): String {
            val first = s.substringBefore(". ").trim()
            return if (first.length <= max) first else first.take(max - 1).trimEnd() + "…"
        }

        fun slim(schema: JSONObject): JSONObject {
            val s = JSONObject(schema.toString())
            s.optJSONObject("properties")?.let { p ->
                for (k in p.keys().asSequence().toList()) {
                    val prop = p.optJSONObject(k) ?: continue
                    val d = prop.optString("description")
                    if (d.length > 48) prop.put("description", shortText(d, 48))
                }
            }
            return s
        }
    }

    private fun fresh() = JSONArray().put(JSONObject().put("role", "system").put("content", system()))

    override fun reset() {
        messages = fresh()
    }

    override suspend fun chat(user: String, exec: suspend (String, JSONObject) -> String, image: String?): String {
        if (messages.length() > 32) messages = fresh()
        messages.getJSONObject(0).put("content", system())
        val first: Any = if (image == null) user else JSONArray()
            .put(JSONObject().put("type", "text").put("text", user))
            .put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$image")))
        messages.put(JSONObject().put("role", "user").put("content", first))
        maxRounds = 8
        Abort.requested = false
        var round = 0
        while (round < maxRounds) {
            round++
            if (Abort.requested) return "Stopped, boss."
            pruneImages(messages)
            val resp = withContext(Dispatchers.IO) { post() }
            val msg = resp.getJSONArray("choices").getJSONObject(0).getJSONObject("message")
            messages.put(msg)
            val calls = msg.optJSONArray("tool_calls")
            if (calls == null || calls.length() == 0) {
                var text = msg.optString("content", "").trim()
                if (text.isBlank() || text == "null") {
                    // Some models return nothing after using a tool or when they run out of room. Ask once more for a reply.
                    messages.put(JSONObject().put("role", "user").put("content", "Now answer me in one or two short spoken sentences."))
                    val again = withContext(Dispatchers.IO) { post() }
                        .getJSONArray("choices").getJSONObject(0).getJSONObject("message")
                    messages.put(again)
                    text = again.optString("content", "").trim()
                }
                return if (text.isBlank() || text == "null") "I didn't get an answer from the model that time, boss. Try asking again, or pick a different model in Settings." else text
            }
            var pendingImage: String? = null
            for (i in 0 until calls.length()) {
                val call = calls.getJSONObject(i)
                val fn = call.getJSONObject("function")
                val out = try {
                    val raw = fn.optString("arguments", "{}")
                    exec(fn.getString("name"), JSONObject(if (raw.isBlank()) "{}" else raw))
                } catch (e: Exception) {
                    "Error: ${e.message}"
                }
                val (img, txt) = Thinker.split(out)
                if (img != null) pendingImage = img
                messages.put(
                    JSONObject()
                        .put("role", "tool")
                        .put("tool_call_id", call.getString("id"))
                        .put("content", if (img != null) "Screenshot taken; it is attached in the next message." else txt)
                )
            }
            pendingImage?.let { img ->
                messages.put(
                    JSONObject().put("role", "user").put("content", JSONArray()
                        .put(JSONObject().put("type", "text").put("text", "Here is the screenshot you asked for."))
                        .put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$img"))))
                )
            }
        }
        return "I got a bit carried away there, boss. Try that again?"
    }

    private fun post(): JSONObject {
        val body = JSONObject()
            .put("model", model)
            .put("max_tokens", 1500)
            .put("tools", tools)
            .put("messages", messages)
        val conn = URL(base.trimEnd('/') + "/chat/completions").openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.connectTimeout = 15000
        conn.readTimeout = 60000
        conn.doOutput = true
        conn.setRequestProperty("Authorization", "Bearer $apiKey")
        conn.setRequestProperty("content-type", "application/json")
        conn.outputStream.use { it.write(body.toString().toByteArray()) }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = stream.bufferedReader().use { it.readText() }
        if (code !in 200..299) throw Exception("AI provider error $code: ${text.take(200)}")
        val json = JSONObject(text)
        if (json.has("error")) throw Exception("AI provider: ${json.optJSONObject("error")?.optString("message").orEmpty().take(200)}")
        return json
    }
}

object Provider {
    /** Gemini's free tier through its OpenAI-compatible address. */
    const val FASTROUTER_BASE = "https://go.fastrouter.ai/api/v1"
    const val FASTROUTER_MODEL = "openai/gpt-4o-mini"
    const val DEFAULT_BASE = GeminiVoice.CHAT_BASE
    const val DEFAULT_MODEL = GeminiVoice.CHAT_MODEL

    /** Asks the provider which models this key can use. Call from a background thread. */
    fun listModels(base: String, apiKey: String): List<String> {
        val conn = URL(base.trimEnd('/') + "/models").openConnection() as HttpURLConnection
        conn.connectTimeout = 15000
        conn.readTimeout = 30000
        conn.setRequestProperty("Authorization", "Bearer $apiKey")
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = stream.bufferedReader().use { it.readText() }
        if (code !in 200..299) throw Exception("AI provider error $code: ${text.take(150)}")
        val data = JSONObject(text).getJSONArray("data")
        val ids = ArrayList<String>()
        for (i in 0 until data.length()) ids.add(data.getJSONObject(i).getString("id"))
        ids.sort()
        return ids
    }
}
