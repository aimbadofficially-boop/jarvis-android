package com.jarvis.assistant

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** Google Gemini for the voice: it can speak replies and turn what you say into text. */
object GeminiVoice {
    const val CHAT_BASE = "https://generativelanguage.googleapis.com/v1beta/openai/"
    const val CHAT_MODEL = "gemini-3.8-flash"
    const val TTS_MODEL = "gemini-3.8-flash-tts"
    const val DEFAULT_VOICE = "Charon"
    private const val API = "https://generativelanguage.googleapis.com/v1beta/interactions"

    private fun post(key: String, body: JSONObject, readMs: Int): JSONObject {
        val conn = URL(API).openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.connectTimeout = 15000
        conn.readTimeout = readMs
        conn.setRequestProperty("x-goog-api-key", key.trim())
        conn.setRequestProperty("Content-Type", "application/json")
        conn.outputStream.use { it.write(body.toString().toByteArray()) }
        val code = conn.responseCode
        val text = (if (code in 200..299) conn.inputStream else conn.errorStream).bufferedReader().use { it.readText() }
        if (code !in 200..299) {
            val msg = try { JSONObject(text).optJSONObject("error")?.optString("message").orEmpty() } catch (e: Exception) { "" }
            throw Exception(when (code) {
                400, 403 -> "Gemini says the key isn't allowed (${code}). ${msg.take(100)}"
                429 -> "Gemini says the free limit is used up for now (429)."
                else -> "Gemini error $code ${msg.ifBlank { text.take(100) }}"
            })
        }
        return JSONObject(text)
    }

    /** The first audio payload anywhere in the answer, as raw bytes. */
    private fun findAudio(o: Any?): ByteArray? {
        when (o) {
            is JSONObject -> {
                val d = o.optString("data")
                val type = o.optString("type")
                if (d.length > 200 && (type == "audio" || o.optString("mime_type").startsWith("audio"))) return Base64.decode(d, Base64.DEFAULT)
                for (k in o.keys()) findAudio(o.opt(k))?.let { return it }
            }
            is JSONArray -> for (i in 0 until o.length()) findAudio(o.opt(i))?.let { return it }
        }
        return null
    }

    /** Text the model wrote, ignoring anything echoed from the request. */
    private fun findText(o: Any?, out: StringBuilder) {
        when (o) {
            is JSONObject -> {
                if (o.optString("type") == "user_input") return
                if (o.optString("type") == "text" && o.has("text")) out.append(o.optString("text")).append(' ')
                for (k in o.keys()) if (k != "input") findText(o.opt(k), out)
            }
            is JSONArray -> for (i in 0 until o.length()) findText(o.opt(i), out)
        }
    }

    /** Turns text into a WAV file. */
    fun speak(ctx: Context, key: String, model: String, voice: String, text: String, index: Int): File {
        val body = JSONObject()
            .put("model", model.ifBlank { TTS_MODEL })
            .put("input", JSONArray().put(JSONObject().put("type", "user_input").put("content", JSONArray().put(JSONObject().put("type", "text").put("text", text)))))
            .put("response_format", JSONObject().put("type", "audio"))
            .put("generation_config", JSONObject().put("speech_config", JSONArray().put(JSONObject().put("voice", voice.ifBlank { DEFAULT_VOICE }))))
        val data = findAudio(post(key, body, 40000)) ?: throw Exception("Gemini sent no audio.")
        val f = File(ctx.cacheDir, "reply_$index.wav")
        f.writeBytes(data)
        return f
    }

    /** Turns a WAV recording into text. */
    fun transcribe(key: String, wav: ByteArray): String {
        val body = JSONObject()
            .put("model", CHAT_MODEL)
            .put("input", JSONArray()
                .put(JSONObject().put("type", "text").put("text", "Transcribe the speech exactly. Reply with only the words spoken, or nothing if there is no speech."))
                .put(JSONObject().put("type", "audio").put("data", Base64.encodeToString(wav, Base64.NO_WRAP)).put("mime_type", "audio/wav")))
        val sb = StringBuilder()
        findText(post(key, body, 40000), sb)
        return sb.toString().trim()
    }
}

/** Picks the speech-to-text engine: Gemini when switched on, otherwise Fish Audio. */
object Stt {
    fun geminiKey(p: SharedPreferences): String {
        val own = p.getString("gemini_key", "").orEmpty()
        if (own.isNotBlank()) return own
        return if (p.getString("provider", "other") == "other" && p.getString("fr_base", "").orEmpty().contains("generativelanguage")) p.getString("fastrouter", "").orEmpty() else ""
    }

    fun geminiOn(p: SharedPreferences) = p.getBoolean("gemini_voice", false) && geminiKey(p).isNotBlank()

    fun available(p: SharedPreferences) = geminiOn(p) || !p.getString("fish", "").isNullOrBlank()

    fun transcribe(ctx: Context, wav: ByteArray): String {
        val p = ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE)
        return if (geminiOn(p)) GeminiVoice.transcribe(geminiKey(p), wav) else FishAudio.transcribe(p.getString("fish", "").orEmpty(), wav)
    }
}
