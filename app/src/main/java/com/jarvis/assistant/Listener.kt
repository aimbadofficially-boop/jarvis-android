package com.jarvis.assistant

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/**
 * Hides the speech recognizer's start and stop beeps by muting the streams they play on while it listens
 * (notification, system, and media unless something is playing). It only unmutes what it muted itself, and it
 * remembers that on disk so a crash can never leave the phone silent.
 */
object Quiet {
    private const val SAVED = "quiet_muted"
    private val main = Handler(Looper.getMainLooper())
    private var app: Context? = null
    private var muted = false
    private val unmute = Runnable { release() }

    private fun prefs(c: Context) = c.getSharedPreferences("jarvis", Context.MODE_PRIVATE)

    /** True when Jarvis should record and transcribe through Fish Audio (no recognizer, no beep). Off by default. */
    fun fishListening(c: Context): Boolean {
        val p = prefs(c)
        return p.getBoolean("fish_listen", false) && !p.getString("fish", "").isNullOrBlank() && Net.online(c)
    }

    @Synchronized
    fun mute(ctx: Context) {
        main.removeCallbacks(unmute)
        if (muted) return
        val c = ctx.applicationContext
        app = c
        if (!prefs(c).getBoolean("quiet_beep", true)) return
        try {
            val am = c.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val todo = mutableListOf<Int>()
            for (st in listOf(AudioManager.STREAM_NOTIFICATION, AudioManager.STREAM_SYSTEM)) {
                if (!am.isStreamMute(st)) todo.add(st)
            }
            // Leave the user's own music or video alone.
            if (!am.isMusicActive && !am.isStreamMute(AudioManager.STREAM_MUSIC)) todo.add(AudioManager.STREAM_MUSIC)
            if (todo.isEmpty()) return
            prefs(c).edit().putString(SAVED, todo.joinToString(",")).apply()
            for (st in todo) {
                try { am.adjustStreamVolume(st, AudioManager.ADJUST_MUTE, 0) } catch (e: Exception) {}
            }
            muted = true
        } catch (e: Exception) {
            // this phone won't allow it; the beep stays
        }
    }

    /** Unmutes after the stop beep has had time to pass. A new listen cancels this and stays muted. */
    fun releaseSoon() {
        main.removeCallbacks(unmute)
        main.postDelayed(unmute, 700)
    }

    /** Puts the sound back now. Also called at startup, in case the app died while muted. */
    @Synchronized
    fun release(ctx: Context? = null) {
        main.removeCallbacks(unmute)
        val c = ctx?.applicationContext ?: app ?: return
        app = c
        try {
            val saved = prefs(c).getString(SAVED, "").orEmpty()
            if (saved.isNotEmpty()) {
                val am = c.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                for (st in saved.split(",").mapNotNull { it.toIntOrNull() }) {
                    try { am.adjustStreamVolume(st, AudioManager.ADJUST_UNMUTE, 0) } catch (e: Exception) {}
                }
                prefs(c).edit().remove(SAVED).apply()
            }
        } catch (e: Exception) {
            // nothing more we can do
        }
        muted = false
    }
}

/**
 * Listens for one phrase. With a Fish Audio key and internet it records the microphone itself, which never beeps.
 * Android's speech recognizer is only the fallback. Call from the main thread.
 */
class Listener(context: Context) {
    private val ctx = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private var rec: SpeechRecognizer? = null
    private var useEnglish = true

    /** While true, listening doesn't change the orb state (used to catch "stop" while Jarvis is talking). */
    @Volatile
    var keepState = false

    /** The error from the last listen, or 0 if it worked. */
    var lastError = 0
        private set

    fun available() = SpeechRecognizer.isRecognitionAvailable(ctx)

    /** A readable reason when listening is broken, or null for ordinary silence. */
    fun problem(): String? = when (lastError) {
        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_SERVER ->
            "I can't reach the speech service. Check your internet connection."
        SpeechRecognizer.ERROR_AUDIO -> "I can't record from the microphone. Another app may be using it."
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
            "Microphone permission is missing for Jarvis or for your phone's speech service."
        else -> null
    }

    /** Returns the best guess, or null if nothing was understood. */
    suspend fun listenOnce(): String? = listen().firstOrNull()

    /** Returns every guess, best first. Empty if nothing was understood. */
    suspend fun listen(onLevel: ((Float, Boolean) -> Unit)? = null): List<String> {
        val key = ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE).getString("fish", "").orEmpty()
        return if (Quiet.fishListening(ctx)) listenQuietly(key) else listenWithRecognizer(onLevel)
    }

    private var micJob: Deferred<List<String>>? = null

    /** Records until a phrase ends, then has Fish Audio turn it into text. */
    private suspend fun listenQuietly(key: String): List<String> {
        stop()
        lastError = 0
        if (!keepState) JarvisState.value = "listening"
        try {
            return coroutineScope {
                val job = async {
                    val end = System.currentTimeMillis() + 9000
                    var speech: ShortArray? = null
                    while (speech == null && System.currentTimeMillis() < end) {
                        val ev = MicStream.next(maxOf(1L, end - System.currentTimeMillis())) ?: break
                        if (ev is MicStream.Event.Speech) speech = ev.pcm
                    }
                    val pcm = speech
                    if (pcm == null) {
                        lastError = SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                        emptyList()
                    } else {
                        val text = withContext(Dispatchers.IO) { FishAudio.transcribe(key, VoicePrint.toWav(pcm)) }
                        listOf(text).filter { it.isNotBlank() }
                    }
                }
                micJob = job
                try {
                    job.await()
                } catch (e: CancellationException) {
                    ensureActive() // only stop() or interrupt() cancelled the recording
                    emptyList()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            lastError = if (e is IllegalStateException) SpeechRecognizer.ERROR_AUDIO else SpeechRecognizer.ERROR_NETWORK
            Transcript.add(ctx, "Jarvis: (I couldn't hear that. ${e.message?.take(100).orEmpty()})")
            return emptyList()
        } finally {
            micJob = null
            if (JarvisState.value == "listening") JarvisState.value = "idle"
        }
    }

    private suspend fun listenWithRecognizer(onLevel: ((Float, Boolean) -> Unit)?): List<String> = suspendCancellableCoroutine { c ->
        stop()
        if (!keepState) JarvisState.value = "listening"
        val r = SpeechRecognizer.createSpeechRecognizer(ctx)
        rec = r
        var partial = emptyList<String>()
        var speechSeen = false

        fun words(b: Bundle?): List<String> =
            b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty().filter { it.isNotBlank() }

        fun finish(result: List<String>) {
            currentFinish = null
            Quiet.releaseSoon()
            if (JarvisState.value == "listening") JarvisState.value = "idle"
            if (c.isActive) c.resume(result)
            main.post {
                if (rec === r) rec = null
                try { r.destroy() } catch (e: Exception) {}
            }
        }

        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() { speechSeen = true }
            override fun onRmsChanged(rmsdB: Float) { onLevel?.invoke(rmsdB, speechSeen) }
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
            override fun onPartialResults(partialResults: Bundle?) {
                val w = words(partialResults)
                if (w.isNotEmpty()) {
                    partial = w
                    speechSeen = true
                }
            }
            override fun onError(error: Int) {
                lastError = if (partial.isEmpty()) error else 0
                // 12 and 13: English isn't supported or downloaded, so use the phone's language next time.
                if (error == 12 || error == 13) useEnglish = false
                finish(partial)
            }
            override fun onResults(results: Bundle?) {
                lastError = 0
                finish(words(results).ifEmpty { partial })
            }
        })
        currentFinish = { finish(it) }
        c.invokeOnCancellation {
            main.post {
                Quiet.releaseSoon()
                if (rec === r) rec = null
                try { r.destroy() } catch (e: Exception) {}
            }
        }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1000L)
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 700L)
        if (useEnglish) intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-US")
        if (!Net.online(ctx)) intent.putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        Quiet.mute(ctx)
        r.startListening(intent)
    }

    private var currentFinish: ((List<String>) -> Unit)? = null

    /** Ends the current listen right away with no result (used when a clap is heard). Call from the main thread. */
    fun interrupt() {
        micJob?.cancel()
        currentFinish?.invoke(emptyList())
    }

    fun stop() {
        micJob?.cancel()
        try { rec?.destroy() } catch (e: Exception) {}
        rec = null
        Quiet.releaseSoon()
    }
}
