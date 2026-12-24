package com.jarvis.assistant

import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/** Listens to the microphone directly: finds double claps and whole spoken phrases. Used by voice-lock mode. */
object MicStream {
    sealed class Event {
        object Clap : Event()
        class Speech(val pcm: ShortArray) : Event()
    }

    private const val RATE = 16000
    private const val FRAME = RATE / 50

    /** Waits for the next clap pair or spoken phrase. Returns null if nothing happens before [timeoutMs] (0 = wait forever). */
    suspend fun next(timeoutMs: Long = 0L, clapsOnly: Boolean = false, enrolling: Boolean = false): Event? = withContext(Dispatchers.IO) {
        val minBuf = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, FRAME * 8)
        )
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            throw IllegalStateException("The microphone isn't available.")
        }
        try {
            if (android.media.audiofx.NoiseSuppressor.isAvailable()) android.media.audiofx.NoiseSuppressor.create(rec.audioSessionId)
        } catch (e: Exception) {
            // not available on this phone; carry on
        }
        val deadline = if (timeoutMs > 0) System.currentTimeMillis() + timeoutMs else Long.MAX_VALUE
        val claps = ClapTracker()
        val preRoll = ArrayDeque<ShortArray>()
        val speech = ArrayList<ShortArray>()
        var inSpeech = false
        var lastLoud = 0L
        var speechStart = 0L
        var noise = 200.0
        try {
            rec.startRecording()
            while (isActive) {
                val now = System.currentTimeMillis()
                if (now > deadline) return@withContext null
                val buf = ShortArray(FRAME)
                var got = 0
                while (got < FRAME) {
                    val n = rec.read(buf, got, FRAME - got)
                    if (n <= 0) break
                    got += n
                }
                if (got < FRAME) continue
                var sum = 0.0
                for (s in buf) sum += s * s.toDouble()
                val rms = Math.sqrt(sum / FRAME)
                val voiceLoud = !clapsOnly && rms > maxOf(600.0, noise * 3)
                val clapLoud = rms > maxOf(2500.0, noise * 5)
                // Sharp sounds in speech can look like claps, so ignore claps while learning a voice.
                if (!enrolling && claps.feed(clapLoud, now)) return@withContext Event.Clap
                if (voiceLoud) {
                    if (!inSpeech) {
                        inSpeech = true
                        speechStart = now
                        speech.clear()
                        speech.addAll(preRoll)
                    }
                    lastLoud = now
                } else {
                    noise = noise * 0.98 + rms * 0.02
                }
                if (inSpeech) {
                    speech.add(buf)
                    val silentFor = now - lastLoud
<<<<<<< HEAD
                    if (silentFor > (if (enrolling) 1300 else 800) || now - speechStart > 15000) {
=======
                    if (silentFor > 600 || now - speechStart > 15000) {
>>>>>>> e8b6732 (Game controls (hold, drag, two fingers, tap repeat, play_game), prompt caching, faster end-of-speech, better mic)
                        val voiced = lastLoud - speechStart
                        inSpeech = false
                        if (voiced >= (if (enrolling) 250 else 600)) {
                            val all = ShortArray(speech.size * FRAME)
                            speech.forEachIndexed { i, f -> System.arraycopy(f, 0, all, i * FRAME, FRAME) }
                            return@withContext Event.Speech(all)
                        }
                        speech.clear()
                    }
                } else {
                    preRoll.addLast(buf)
                    while (preRoll.size > 10) preRoll.removeFirst()
                }
            }
            null
        } finally {
            try { rec.stop() } catch (e: Exception) {}
            rec.release()
        }
    }
}
