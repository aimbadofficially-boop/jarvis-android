package com.jarvis.assistant

import android.content.Context
import android.media.MediaPlayer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Speaks replies. Uses a Fish Audio voice when an API key is set (sentence by sentence, so the first
 * sentence starts quickly), otherwise falls back to the phone's own British text-to-speech.
 */
class Voice(private val ctx: Context) {
    var fishKey = ""
    var voiceId = ""
    var fishModel = ""
    var geminiKey = ""
    var geminiVoice = ""
    private var lastShownError = ""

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
        if ((geminiKey.isNotBlank() || fishKey.isNotBlank()) && Net.online(ctx)) {
            val parts = splitSentences(text)
            var played = 0
            try {
                coroutineScope {
                    val clips = parts.mapIndexed { i, s -> async(Dispatchers.IO) {
                        if (geminiKey.isNotBlank()) GeminiVoice.speak(ctx, geminiKey, "", geminiVoice, s, i)
                        else FishAudio.speak(ctx, fishKey, voiceId, fishModel, s, i, language)
                    } }
                    for (c in clips) {
                        // Don't make anyone wait for a slow online voice: after a few seconds use the phone's voice for that bit.
                        val f = withTimeoutOrNull(if (played == 0) 3500L else 9000L) { c.await() }
                        if (f != null) play(f) else {
                            c.cancel()
                            speakLocal(parts[played])
                        }
                        played++
                    }
                }
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val why = e.message.orEmpty().take(140)
                if (why != lastShownError) {
                    lastShownError = why
                    Transcript.add(ctx, "Jarvis: (The online voice failed: $why I'll use the phone's voice.)")
                }
                speakLocal(parts.drop(played).joinToString(" "))
                return
            }
        }
        speakLocal(text)
    }

    @Volatile
    private var liveSpeech: LiveSpeech? = null

    fun startLive(): LiveSpeech {
        liveSpeech?.cancel()
        return LiveSpeech().also { liveSpeech = it }
    }

    private fun reportVoiceError(e: Exception) {
        val why = e.message.orEmpty().take(140)
        if (why != lastShownError) {
            lastShownError = why
            Transcript.add(ctx, "Jarvis: (The online voice failed: $why I'll use the phone's voice.)")
        }
    }

    /**
     * Speaks a reply while it is still being written: each sentence is turned into audio the moment it is
     * complete, and the next ones are prepared while the current one plays.
     */
    inner class LiveSpeech {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        private val queue = Channel<Pair<String, Deferred<File>?>>(Channel.UNLIMITED)
        private val buf = StringBuilder()
        private var first = true
        private var index = 1000
        private val online = (geminiKey.isNotBlank() || fishKey.isNotBlank()) && Net.online(ctx)

        @Volatile
        var spoke = false

        @Volatile
        var reply: String? = null

        private val worker = scope.launch {
            var failed = false
            var anySpoken = false
            for ((text, clip) in queue) {
                JarvisState.value = "speaking"
                if (clip != null && !failed) {
                    try {
                        val f = withTimeoutOrNull(if (!anySpoken) 3500L else 9000L) { clip.await() }
                        if (f != null) {
                            play(f)
                            anySpoken = true
                            continue
                        }
                        clip.cancel()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        failed = true
                        reportVoiceError(e)
                    }
                }
                speakLocal(text)
                anySpoken = true
            }
        }

        init {
            worker.invokeOnCompletion { scope.cancel() }
        }

        /** Where the next spoken chunk ends in the text so far, or -1 if it isn't ready yet. */
        private fun cut(): Int {
            val s = buf
            for (i in 0 until s.length - 1) {
                val c = s[i]
                if (!s[i + 1].isWhitespace()) continue
                val sentence = c == '.' || c == '!' || c == '?'
                val clause = first && (c == ',' || c == ';' || c == ':')
                if (sentence && i + 1 >= (if (first) 12 else 45)) return i + 1
                if (clause && i + 1 >= 24) return i + 1
            }
            return -1
        }

        fun push(delta: String) {
            buf.append(delta)
            while (true) {
                val at = cut()
                if (at < 0) break
                emit(buf.substring(0, at))
                buf.delete(0, at)
            }
        }

        private fun emit(raw: String) {
            val t = raw.replace(Regex("[*#`>]+"), "").replace(Regex("\\s+"), " ").trim()
            if (t.isBlank()) return
            spoke = true
            first = false
            val i = index++
            val clip = if (online) scope.async(Dispatchers.IO) {
                if (geminiKey.isNotBlank()) GeminiVoice.speak(ctx, geminiKey, "", geminiVoice, t, i)
                else FishAudio.speak(ctx, fishKey, voiceId, fishModel, t, i, language)
            } else null
            queue.trySend(Pair(t, clip))
        }

        /** The text is complete: say whatever is left. */
        fun closeInput() {
            if (buf.isNotBlank()) emit(buf.toString())
            buf.setLength(0)
            queue.close()
        }

        suspend fun await() = worker.join()

        fun cancel() {
            queue.close()
            scope.cancel()
        }
    }

    fun stop() {
        liveSpeech?.cancel()
        liveSpeech = null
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

    private suspend fun speakLocal(input: String) {
        // The phone's own voice can't sing and would read the cue out loud.
        val text = input.replace("[singing] ", "")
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
