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
            val sink = Live.sink
            val resp = withContext(Dispatchers.IO) { if (sink != null) postStream(sink) else post() }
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

    /** Same request, but read as it is written so the first words can be spoken straight away. Returns the same shape as post(). */
    private fun postStream(sink: (String) -> Unit): JSONObject {
        val body = JSONObject()
            .put("model", "claude-sonnet-5-5")
            .put("max_tokens", 400)
            .put("system", system())
            .put("tools", cachedTools())
            .put("messages", messages)
            .put("stream", true)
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
        if (code !in 200..299) {
            val t = (conn.errorStream ?: conn.inputStream).bufferedReader().use { it.readText() }
            throw Exception("API error $code: ${t.take(200)}")
        }
        val blocks = ArrayList<JSONObject>()
        val partial = HashMap<Int, StringBuilder>()
        var stop = ""
        readSse(conn) { p ->
            val j = try { JSONObject(p) } catch (e: Exception) { return@readSse true }
            when (j.optString("type")) {
                "content_block_start" -> {
                    val i = j.getInt("index")
                    val b = JSONObject(j.getJSONObject("content_block").toString())
                    while (blocks.size <= i) blocks.add(JSONObject())
                    if (b.optString("type") == "text") b.put("text", "")
                    if (b.optString("type") == "tool_use") partial[i] = StringBuilder()
                    blocks[i] = b
                }
                "content_block_delta" -> {
                    val i = j.getInt("index")
                    val d = j.getJSONObject("delta")
                    when (d.optString("type")) {
                        "text_delta" -> {
                            val t = d.optString("text")
                            blocks[i].put("text", blocks[i].optString("text") + t)
                            if (t.isNotEmpty()) sink(t)
                        }
                        "input_json_delta" -> partial[i]?.append(d.optString("partial_json"))
                    }
                }
                "message_delta" -> j.optJSONObject("delta")?.let { if (!it.isNull("stop_reason")) stop = it.optString("stop_reason") }
                "error" -> throw Exception("API error: " + (j.optJSONObject("error")?.optString("message") ?: "").take(200))
            }
            true
        }
        for ((i, sb) in partial) blocks[i].put("input", if (sb.isBlank()) JSONObject() else JSONObject(sb.toString()))
        return JSONObject().put("content", JSONArray(blocks)).put("stop_reason", stop)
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
            val sink = Live.sink
            val resp = withContext(Dispatchers.IO) { if (sink != null) postStream(sink) else post() }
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

    /** Same request, read as it is written so the first words can be spoken straight away. Returns the same shape as post(). */
    private fun postStream(sink: (String) -> Unit): JSONObject {
        val body = JSONObject()
            .put("model", model)
            .put("max_tokens", 1500)
            .put("tools", tools)
            .put("messages", messages)
            .put("stream", true)
        val conn = URL(base.trimEnd('/') + "/chat/completions").openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.connectTimeout = 15000
        conn.readTimeout = 60000
        conn.doOutput = true
        conn.setRequestProperty("Authorization", "Bearer $apiKey")
        conn.setRequestProperty("content-type", "application/json")
        conn.outputStream.use { it.write(body.toString().toByteArray()) }
        val code = conn.responseCode
        if (code !in 200..299) {
            val t = (conn.errorStream ?: conn.inputStream).bufferedReader().use { it.readText() }
            throw Exception("AI provider error $code: ${t.take(200)}")
        }
        val content = StringBuilder()
        val ids = ArrayList<String>()
        val names = ArrayList<String>()
        val args = ArrayList<StringBuilder>()
        val extras = ArrayList<JSONObject?>()
        readSse(conn) { p ->
            if (p == "[DONE]") return@readSse false
            val j = try { JSONObject(p) } catch (e: Exception) { return@readSse true }
            if (j.has("error")) throw Exception("AI provider: ${j.optJSONObject("error")?.optString("message").orEmpty().take(200)}")
            val delta = j.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("delta") ?: return@readSse true
            if (!delta.isNull("content")) {
                val t = delta.optString("content")
                if (t.isNotEmpty()) {
                    content.append(t)
                    sink(t)
                }
            }
            val tcs = delta.optJSONArray("tool_calls")
            if (tcs != null) for (k in 0 until tcs.length()) {
                val tc = tcs.getJSONObject(k)
                val id = if (tc.isNull("id")) "" else tc.optString("id")
                val fn = tc.optJSONObject("function")
                val hasName = fn != null && !fn.isNull("name") && fn.optString("name").isNotEmpty()
                var slot = if (!tc.isNull("index")) tc.optInt("index", -1) else -1
                if (slot < 0) slot = if (id.isNotEmpty() || hasName || ids.isEmpty()) ids.size else ids.size - 1
                while (ids.size <= slot) { ids.add(""); names.add(""); args.add(StringBuilder()); extras.add(null) }
                if (id.isNotEmpty()) ids[slot] = id
                if (fn != null) {
                    if (hasName) names[slot] = fn.optString("name")
                    if (!fn.isNull("arguments")) args[slot].append(fn.optString("arguments"))
                }
                tc.optJSONObject("extra_content")?.let { extras[slot] = it }
            }
            true
        }
        val msg = JSONObject().put("role", "assistant")
        msg.put("content", if (content.isEmpty()) JSONObject.NULL else content.toString())
        val calls = JSONArray()
        for (i in ids.indices) {
            if (names[i].isEmpty()) continue
            val call = JSONObject()
                .put("id", ids[i].ifEmpty { "call_$i" })
                .put("type", "function")
                .put("function", JSONObject().put("name", names[i]).put("arguments", args[i].toString().ifBlank { "{}" }))
            extras[i]?.let { call.put("extra_content", it) }
            calls.put(call)
        }
        if (calls.length() > 0) msg.put("tool_calls", calls)
        return JSONObject().put("choices", JSONArray().put(JSONObject().put("message", msg)))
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

/** While a reply is being thought up, text arrives here as it is written so Jarvis can start talking at once. */
object Live {
    @Volatile
    var sink: ((String) -> Unit)? = null
}

/** Reads a server-sent-events body, handing each data line to onData until it returns false or the stream ends. */
internal fun readSse(conn: HttpURLConnection, onData: (String) -> Boolean) {
    conn.inputStream.bufferedReader().use { r ->
        while (true) {
            val line = r.readLine() ?: break
            if (!line.startsWith("data:")) continue
            val p = line.removePrefix("data:").trim()
            if (p.isEmpty()) continue
            if (!onData(p)) break
        }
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
