package com.jarvis.assistant

import android.content.Context
import android.media.MediaPlayer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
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
 * Speaks replies. Uses an ElevenLabs voice when an API key is set,
 * otherwise falls back to the phone's own British text-to-speech.
 */
class Voice(private val ctx: Context) {
    var elevenKey = ""
    var voiceId = ""

    private var tts: TextToSpeech? = null
    private var ttsReady: CompletableDeferred<Boolean>? = null
    private var player: MediaPlayer? = null

    suspend fun speak(text: String) {
        if (elevenKey.isNotBlank() && voiceId.isNotBlank()) {
            try {
                playEleven(text)
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // fall through to the local voice
            }
        }
        speakLocal(text)
    }

    fun stop() {
        try { tts?.stop() } catch (e: Exception) {}
        try { player?.release() } catch (e: Exception) {}
        player = null
    }

    private suspend fun playEleven(text: String) {
        val file = withContext(Dispatchers.IO) {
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
            val f = File(ctx.cacheDir, "reply.mp3")
            conn.inputStream.use { input -> f.outputStream().use { input.copyTo(it) } }
            f
        }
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
        val ready = ttsReady ?: CompletableDeferred<Boolean>().also { d ->
            ttsReady = d
            tts = TextToSpeech(ctx) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    tts?.language = Locale.UK
                    tts?.setPitch(0.8f)
                    tts?.setSpeechRate(1.0f)
                }
                d.complete(status == TextToSpeech.SUCCESS)
            }
        }
        if (!ready.await()) return
        suspendCancellableCoroutine<Unit> { c ->
            val engine = tts!!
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
