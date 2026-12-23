package com.jarvis.assistant

import android.content.Context
import android.media.MediaPlayer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Speaks replies. Uses an ElevenLabs voice when an API key is set (sentence by sentence, so the first
 * sentence starts quickly), otherwise falls back to the phone's own British text-to-speech.
 */
class Voice(private val ctx: Context) {
    var elevenKey = ""
    var voiceId = ""

    /** A language tag such as "es" for the phone's own voice; null means British English. */
    @Volatile
    var language: String? = null

    private var tts: TextToSpeech? = null
    private var ttsReady: CompletableDeferred<Boolean>? = null
    private var player: MediaPlayer? = null

    suspend fun speak(text: String) {
        if (text.isBlank()) return
        JarvisState.value = "speaking"
        try {
            speakInner(text)
        } finally {
            JarvisState.value = "idle"
        }
    }

    private suspend fun speakInner(text: String) {
        if (text.isBlank()) return
        if (elevenKey.isNotBlank() && voiceId.isNotBlank() && Net.online(ctx)) {
            val parts = splitSentences(text)
            var played = 0
            try {
                coroutineScope {
                    val clips = parts.mapIndexed { i, s -> async(Dispatchers.IO) { fetchEleven(s, i) } }
                    for (c in clips) {
                        play(c.await())
                        played++
                    }
                }
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                speakLocal(parts.drop(played).joinToString(" "))
                return
            }
        }
        speakLocal(text)
    }

    fun stop() {
        try { tts?.stop() } catch (e: Exception) {}
        try { player?.release() } catch (e: Exception) {}
        player = null
    }

    private fun splitSentences(t: String): List<String> {
        val raw = t.trim().split(Regex("(?<=[.!?])\\s+")).filter { it.isNotBlank() }
        val out = ArrayList<String>()
        var buf = ""
        for (s in raw) {
            buf = if (buf.isEmpty()) s else "$buf $s"
            if (buf.length >= 40) {
                out.add(buf)
                buf = ""
            }
        }
        if (buf.isNotBlank()) {
            if (out.isNotEmpty()) out[out.size - 1] = out.last() + " " + buf else out.add(buf)
        }
        return if (out.size > 6) out.take(5) + out.drop(5).joinToString(" ") else out
    }

    private fun fetchEleven(text: String, index: Int): File {
        val body = JSONObject()
            .put("text", text)
            .put("model_id", "eleven_flash_v2_5")
            .put("voice_settings", JSONObject().put("stability", 0.55).put("similarity_boost", 0.8))
        val url = URL("https://api.elevenlabs.io/v1/text-to-speech/$voiceId?output_format=mp3_44100_128")
        val conn = url.openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.connectTimeout = 15000
        conn.readTimeout = 30000
        conn.setRequestProperty("xi-api-key", elevenKey)
        conn.setRequestProperty("content-type", "application/json")
        conn.outputStream.use { it.write(body.toString().toByteArray()) }
        if (conn.responseCode !in 200..299) throw Exception("ElevenLabs error ${conn.responseCode}")
        val f = File(ctx.cacheDir, "reply_$index.mp3")
        conn.inputStream.use { input -> f.outputStream().use { input.copyTo(it) } }
        return f
    }

    private suspend fun play(file: File) {
        suspendCancellableCoroutine<Unit> { c ->
            val mp = MediaPlayer()
            player = mp
            mp.setDataSource(file.absolutePath)
            mp.setOnPreparedListener { it.start() }
            mp.setOnCompletionListener {
                it.release()
                if (c.isActive) c.resume(Unit)
            }
            mp.setOnErrorListener { p, _, _ ->
                p.release()
                if (c.isActive) c.resumeWithException(Exception("Playback failed"))
                true
            }
            c.invokeOnCancellation { try { mp.release() } catch (e: Exception) {} }
            mp.prepareAsync()
        }
    }

    private suspend fun speakLocal(text: String) {
        if (text.isBlank()) return
        val ready = ttsReady ?: CompletableDeferred<Boolean>().also { d ->
            ttsReady = d
            tts = TextToSpeech(ctx) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    tts?.language = Locale.UK
                    tts?.setPitch(0.8f)
                    tts?.setSpeechRate(1.05f)
                }
                d.complete(status == TextToSpeech.SUCCESS)
            }
        }
        if (!ready.await()) return
        suspendCancellableCoroutine<Unit> { c ->
            val engine = tts!!
            engine.language = language?.let { Locale.forLanguageTag(it) } ?: Locale.UK
            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) {
                    if (c.isActive) c.resume(Unit)
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    if (c.isActive) c.resume(Unit)
                }
            })
            engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, UUID.randomUUID().toString())
            c.invokeOnCancellation { engine.stop() }
        }
    }
}
