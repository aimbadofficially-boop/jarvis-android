package com.jarvis.assistant

import android.content.Context
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Fish Audio: the Jarvis voice (text to speech), plus speech to text for voice-lock mode. Calls block, so run them off the main thread. */
object FishAudio {
    /** A community "J.A.R.V.I.S." voice found by the user; the Find voice button can look for others. */
    const val DEFAULT_VOICE = "14129c3e320149449d6bada6862f7338"
    const val DEFAULT_MODEL = "s3-pro-free"
    private const val BASE = "https://api.fish.audio"

    private fun errorText(conn: HttpURLConnection, code: Int): String {
        val body = try { conn.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty() } catch (e: Exception) { "" }
        val msg = try { JSONObject(body).optString("message") } catch (e: Exception) { "" }
        return when (code) {
            401 -> "Fish Audio says the API key is invalid (401)."
            402 -> "Fish Audio says the account is out of credit (402)."
            else -> "Fish Audio error $code ${msg.ifBlank { body.take(120) }}"
        }
    }

    /** Turns text into an mp3 file. */
    fun speak(ctx: Context, key: String, voiceId: String, model: String, text: String, index: Int, language: String?): File {
        val body = JSONObject().put("text", text).put("format", "mp3").put("mp3_bitrate", 128).put("latency", "balanced")
        if (voiceId.isNotBlank()) body.put("reference_id", voiceId.trim())
        if (!language.isNullOrBlank()) body.put("language", language)
        val conn = URL("$BASE/v1/tts").openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.connectTimeout = 15000
        conn.readTimeout = 40000
        conn.setRequestProperty("Authorization", "Bearer ${key.trim()}")
        conn.setRequestProperty("Content-Type", "application/json")
        conn.setRequestProperty("model", model.ifBlank { DEFAULT_MODEL })
        conn.outputStream.use { it.write(body.toString().toByteArray()) }
        val code = conn.responseCode
        if (code !in 200..299) throw Exception(errorText(conn, code))
        val f = File(ctx.cacheDir, "reply_$index.mp3")
        conn.inputStream.use { input -> f.outputStream().use { input.copyTo(it) } }
        return f
    }

    /** Turns a WAV recording into text. */
    fun transcribe(key: String, wav: ByteArray, language: String = "en"): String {
        val boundary = "----jarvis" + System.currentTimeMillis()
        val out = ByteArrayOutputStream()
        fun field(name: String, value: String) {
            out.write("--$boundary\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n$value\r\n".toByteArray())
        }
        field("language", language)
        field("ignore_timestamps", "true")
        field("tag_audio_events", "false")
        field("diarize", "false")
        out.write("--$boundary\r\nContent-Disposition: form-data; name=\"audio\"; filename=\"speech.wav\"\r\nContent-Type: audio/wav\r\n\r\n".toByteArray())
        out.write(wav)
        out.write("\r\n--$boundary--\r\n".toByteArray())
        val conn = URL("$BASE/v1/asr").openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.connectTimeout = 15000
        conn.readTimeout = 60000
        conn.setRequestProperty("Authorization", "Bearer ${key.trim()}")
        conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
        conn.setRequestProperty("model", "transcribe-1-pro")
        conn.outputStream.use { it.write(out.toByteArray()) }
        val code = conn.responseCode
        if (code !in 200..299) throw Exception(errorText(conn, code))
        val text = JSONObject(conn.inputStream.bufferedReader().use { it.readText() }).optString("text")
        return text.replace(Regex("<\\|speaker:\\d+\\|>"), " ").replace(Regex("\\[[^\\]]*\\]"), " ").replace(Regex("\\s+"), " ").trim()
    }

    /** Searches Fish Audio's public voices. Returns pairs of (voice id, title). */
    fun findVoices(key: String, query: String): List<Pair<String, String>> {
        val url = "$BASE/model?page_size=15&page_number=1&sort_by=score&title=" + URLEncoder.encode(query, "UTF-8")
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15000
        conn.readTimeout = 30000
        conn.setRequestProperty("Authorization", "Bearer ${key.trim()}")
        val code = conn.responseCode
        if (code !in 200..299) throw Exception(errorText(conn, code))
        val items = JSONObject(conn.inputStream.bufferedReader().use { it.readText() }).optJSONArray("items") ?: return emptyList()
        return (0 until items.length()).map { items.getJSONObject(it) }
            .map { Pair(it.optString("_id"), it.optString("title")) }
            .filter { it.first.isNotBlank() }
    }
}
