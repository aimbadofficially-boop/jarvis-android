package com.jarvis.assistant

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.IBinder
import android.os.PowerManager
import android.speech.SpeechRecognizer
import android.telephony.TelephonyManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Keeps Jarvis listening while the app is closed or the screen is off.
 * One service, three ways to wake him, chosen by voice: saying "Jarvis", a double clap, or only your own voice (voice lock).
 */
class JarvisService : Service() {

    companion object {
        private const val CHANNEL = "jarvis_background"
        private const val NOTIF_ID = 42
        private const val ACTION_STOP = "com.jarvis.assistant.STOP"
        const val ACTION_LISTEN = "com.jarvis.assistant.LISTEN_NOW"

        @Volatile
        var running = false

        fun start(ctx: Context) {
            ContextCompat.startForegroundService(ctx, Intent(ctx, JarvisService::class.java))
        }

        /** Starts listening right away without the wake word (used by the floating button and the widget). */
        fun listenNow(ctx: Context) {
            ContextCompat.startForegroundService(ctx, Intent(ctx, JarvisService::class.java).setAction(ACTION_LISTEN))
        }

        /** Makes Jarvis speak the answer to a request on his own, such as the morning briefing. */
        fun speakPrompt(ctx: Context, prompt: String) {
            ContextCompat.startForegroundService(ctx, Intent(ctx, JarvisService::class.java).putExtra("prompt", prompt))
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, JarvisService::class.java))
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var assistant: Assistant
    private lateinit var listener: Listener
    private val prefs by lazy { getSharedPreferences("jarvis", MODE_PRIVATE) }
    private var loop: Job? = null
    private var oneShot = false
    private var micWarned = false
    private var misses = 0
    private var lastRejectNote = 0L
    private var lastMediaAt = 0L
    private var wakeLock: PowerManager.WakeLock? = null
    private var ringJob: Job? = null
    private var saverTold = false
    private val stopWords = Regex(
        "^(hey |ok |okay )?(jarvis[, ]*)?(please )?(stop|stop talking|be quiet|quiet|shut up|enough|that's enough|cancel|hold on|wait|never mind)( now| please)?[.!]?$",
        RegexOption.IGNORE_CASE
    )

    private val phoneReceiver = object : BroadcastReceiver() {
        private var last = ""
        override fun onReceive(c: Context, i: Intent) {
            val state = i.getStringExtra(TelephonyManager.EXTRA_STATE) ?: return
            if (state == TelephonyManager.EXTRA_STATE_RINGING) {
                val canSeeNumber = c.checkSelfPermission(android.Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED
                val number = i.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER)
                val hint = " Say Jarvis answer, or Jarvis decline."
                if (!canSeeNumber && last != state) {
                    JarvisNotificationService.pending.add("Someone is calling.$hint")
                } else if (canSeeNumber && number != null && last != "ann:$number") {
                    val name = PhoneTools.nameForNumber(c, number)
                    JarvisNotificationService.pending.add((if (name != null) "$name is calling." else "An unknown number is calling.") + hint)
                    last = "ann:$number"
                    return
                }
            }
            last = state
        }
    }

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            JarvisNotificationService.pending.add("Heads up, boss. Your battery is low.")
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Quiet.release(this)
        listener = Listener(this)
        assistant = Assistant(
            this,
            confirm = { msg ->
                log("Jarvis: $msg Say yes or no.")
                assistant.speak("$msg Say yes or no.")
                val answer = hear().orEmpty().lowercase()
                log("You: $answer")
                listOf("yes", "yeah", "yep", "sure", "go ahead", "do it", "confirm").any { answer.contains(it) }
            },
            askText = { prompt ->
                // The passcode is never written to the chat log.
                assistant.speak(prompt)
                hear()
            },
        )
        running = true
        ContextCompat.registerReceiver(this, phoneReceiver, IntentFilter(TelephonyManager.ACTION_PHONE_STATE_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
        ContextCompat.registerReceiver(this, batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_LOW), ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        createChannel()
        ServiceCompat.startForeground(
            this, NOTIF_ID, notification(idleText()),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        )
        if (wakeLock == null) {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "jarvis:listening").apply {
                acquire(12 * 60 * 60 * 1000L)
            }
        }
        if (ringJob == null) {
            // A paired computer can ask this phone to ring ("find my phone"). Checked every half minute while Jarvis is running.
            ringJob = scope.launch(Dispatchers.IO) {
                while (isActive) {
                    delay(30_000)
                    try {
                        if (Computers.hasAny(this@JarvisService) && Net.online(this@JarvisService) && Computers.pollRing(this@JarvisService)) {
                            withContext(Dispatchers.Main) { Finder.ring(this@JarvisService) }
                        }
                    } catch (e: Exception) {
                        // try again next time
                    }
                }
            }
        }
        val prompt = intent?.getStringExtra("prompt")
        if (prompt != null) {
            oneShot = oneShot || loop == null
            loop?.cancel()
            loop = scope.launch {
                try {
                    val reply = assistant.ask(prompt)
                    log("Jarvis: $reply")
                    assistant.speak(reply)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log("Jarvis: I couldn't do that. ${e.message?.take(80).orEmpty()}")
                }
                if (oneShot) {
                    stopSelf()
                    return@launch
                }
                listenLoop(false)
            }
        }
        val immediate = intent?.action == ACTION_LISTEN
        if (immediate) {
            Abort.requested = true
            oneShot = oneShot || loop == null
            loop?.cancel()
            loop = null
        }
        if (loop == null) loop = scope.launch { listenLoop(immediate) }
        return START_STICKY
    }

    // ---------------- helpers ----------------

    private fun log(s: String) = Transcript.add(this, s)

    private fun idleText(): String {
        if (VoiceLock.active(prefs)) return "Listening for your voice only"
        val w = Triggers.wake(prefs)
        val c = Triggers.clap(prefs)
        return when {
            w && c -> "Listening for \"Jarvis\" or a double clap"
            c -> "Listening for a double clap"
            else -> "Listening for \"Jarvis\""
        }
    }

    /** Listens for one spoken reply. With voice lock on, only your voice counts and it is transcribed by Fish Audio. */
    private suspend fun hear(timeoutMs: Long = 9000): String? {
        if (VoiceLock.active(prefs)) return micHear(timeoutMs)
        // Android's recognizer beeps, so it is only the fallback for when Fish Audio can't be used.
        return Bluetooth.withHeadsetMic(this) { if (beepless()) micHear(timeoutMs) else listener.listenOnce() }
    }

    /** True when Jarvis can record and transcribe by himself, with no recognizer beep. */
    private fun beepless() = Quiet.fishListening(this)

    private suspend fun micHear(timeoutMs: Long): String? {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            val ev = try {
                MicStream.next(end - System.currentTimeMillis())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return null
            }
            when (ev) {
                null -> return null
                is MicStream.Event.Speech -> {
                    if (VoiceLock.active(prefs) && !VoicePrint.check(prefs, ev.pcm).first) {
                        rejectNote()
                        continue
                    }
                    return transcribe(ev.pcm)
                }
                else -> continue
            }
        }
        return null
    }

    private suspend fun transcribe(pcm: ShortArray): String? {
        val key = prefs.getString("fish", "").orEmpty()
        if (key.isBlank()) {
            log("Jarvis: Voice lock needs your Fish Audio key in Settings.")
            return null
        }
        return try {
            withContext(Dispatchers.IO) { FishAudio.transcribe(key, VoicePrint.toWav(pcm)) }.ifBlank { null }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("Jarvis: I heard you but couldn't transcribe it. ${e.message?.take(100).orEmpty()}")
            null
        }
    }

    private fun rejectNote() {
        val now = System.currentTimeMillis()
        if (now - lastRejectNote > 60_000) {
            lastRejectNote = now
            log("Jarvis: (I heard a voice that didn't match yours, so I ignored it.)")
        }
    }

    private suspend fun runCommand(command: String) {
        log("You: $command")
        update("Working on it…")
        try {
            val reply = assistant.ask(command)
            log("Jarvis: $reply")
            speakInterruptible(reply)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val msg = "Sorry boss, that didn't work. ${e.message?.take(80).orEmpty()}"
            log("Jarvis: $msg")
            assistant.speak(msg)
        }
        if (VoiceLock.enrollRequested) enroll()
    }

    /** Speaks the reply, and stops right away if the user says "stop" while he is talking. */
    private suspend fun speakInterruptible(text: String) {
        if (!prefs.getBoolean("interrupt", true) || !listener.available() || VoiceLock.active(prefs) || text.length < 40) {
            assistant.speak(text)
            return
        }
        coroutineScope {
            val talk = launch { assistant.speak(text) }
            val watch = launch {
                delay(700)
                listener.keepState = true
                try {
                    while (talk.isActive) {
                        val heard = try {
                            listener.listen()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            emptyList<String>()
                        }
                        if (talk.isActive) JarvisState.setSilently("speaking")
                        if (heard.any { stopWords.matches(it.trim()) }) {
                            talk.cancel()
                            assistant.voice.stop()
                            break
                        }
                        delay(150)
                    }
                } finally {
                    listener.keepState = false
                }
            }
            talk.join()
            watch.cancelAndJoin()
        }
        listener.stop()
        if (JarvisState.value == "listening" || JarvisState.value == "speaking") JarvisState.setSilently("idle")
    }

    /** A clap or the wake word was heard: say yes, listen for the request, and run it. */
    private suspend fun answerTrigger() {
        log("Jarvis: Yes, boss?")
        assistant.speak("Yes, boss?")
        update("Listening…")
        val c = hear().orEmpty().trim()
        if (c.isNotEmpty()) runCommand(c)
    }

    private suspend fun sayLine(s: String) {
        log("Jarvis: $s")
        assistant.speak(s)
    }

    /** Learns the user's voice from a few sentences, then turns voice lock on. */
    private suspend fun enroll() {
        VoiceLock.enrollRequested = false
        VoiceLock.cancelRequested = false
        val keepOff = VoiceLock.keepOff
        VoiceLock.keepOff = false
        // Free the microphone, and don't start while the app is still talking.
        listener.stop()
        while (JarvisState.value == "speaking") delay(300)
        update("Learning your voice")
        val phrases = listOf(
            "Please say: Jarvis, what is the weather like today, and what is on my calendar?",
            "Now say: Open my music, set a timer for ten minutes, and remind me to call home.",
            "Again, say: The quick brown fox jumps over the lazy dog near the old river.",
            "Next, say: Good morning Jarvis, please tell me the news and keep it short.",
            "Last one, say: Send a message to my friend, turn the volume down, and play something relaxing.",
        )
        sayLine("Let's set up voice recognition. Say stop at any time to cancel. I'll ask you to say five sentences. Speak naturally, in a quiet place.")
        val samples = ArrayList<DoubleArray>()
        var tries = 0
        while (samples.size < 5 && tries < 12 && !VoiceLock.cancelRequested) {
            tries++
            sayLine(phrases[samples.size])
            if (VoiceLock.cancelRequested) break
            log("Jarvis: (Listening, speak now.)")
            update("Speak now: voice setup")
            val ev = try {
                MicStream.next(15000, enrolling = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                sayLine("I can't use the microphone right now.")
                return
            }
            if (VoiceLock.cancelRequested) break
            val said = if (prefs.getString("fish", "").isNullOrBlank()) "" else (ev as? MicStream.Event.Speech)?.let { transcribe(it.pcm) }.orEmpty()
            if (Regex("\\b(stop|cancel|never ?mind|quit)\\b", RegexOption.IGNORE_CASE).containsMatchIn(said)) {
                VoiceLock.cancelRequested = true
                break
            }
            val f = (ev as? MicStream.Event.Speech)?.let { VoicePrint.features(it.pcm) }
            if (f != null && (ev as MicStream.Event.Speech).pcm.size >= 48000) samples.add(f)
            else sayLine("I didn't catch enough of that. Let's try again.")
        }
        if (VoiceLock.cancelRequested) {
            VoiceLock.cancelRequested = false
            sayLine("Okay, voice setup cancelled.")
        } else if (samples.size >= 4) {
            VoicePrint.enroll(prefs, samples)
            if (keepOff) {
                sayLine("Got it. I'll remember your voice. Say activate voice recognition whenever you want me to listen only to you.")
            } else {
                prefs.edit().putBoolean("vl_enabled", true).apply()
                sayLine("Voice recognition is on. I'll only respond to your voice.")
            }
        } else {
            sayLine("That didn't work. Say activate voice recognition to try again.")
        }
        update(idleText())
    }

    /** Returns false if it stopped waiting because voice setup was asked for. */
    private suspend fun waitForClap(): Boolean {
        while (scope.isActive && !VoiceLock.enrollRequested) {
            if (MicStream.next(8000, clapsOnly = true) is MicStream.Event.Clap) return true
        }
        return false
    }

    // ---------------- listening ----------------

    private suspend fun listenLoop(immediate: Boolean) {
        var now = immediate
        while (scope.isActive) {
            if (now) {
                now = false
                update("Listening…")
                val c = hear().orEmpty().trim()
                if (c.isNotEmpty()) runCommand(c)
                if (Assistant.interpreterLang != null) oneShot = false
                if (oneShot) {
                    stopSelf()
                    return
                }
                update(idleText())
                continue
            }
            if (VoiceLock.enrollRequested) {
                delay(1500)
                enroll()
                continue
            }
            val lang = Assistant.interpreterLang
            if (lang != null) {
                interpreterStep(lang)
                continue
            }
            // Low battery: stop constant name-listening and wait for a clap or a tap instead.
            val saver = Power.saving(this)
            if (saver && !saverTold) {
                saverTold = true
                sayLine("The battery is low, boss. To save power I'll only wake to a double clap or a tap until it's charging.")
            } else if (!saver) {
                saverTold = false
            }
            val wake = Triggers.wake(prefs) && !saver
            val clap = Triggers.clap(prefs) || saver
            when {
                VoiceLock.active(prefs) -> lockStep(wake, clap)
                wake && mediaBusy() -> mediaStep(clap)
                wake && beepless() -> {
                    sayPending()
                    lockStep(wake, clap)
                }
                wake -> wakeStep(clap)
                clap -> clapStep()
                else -> {
                    // Nothing is switched on, so turn the wake word back on.
                    prefs.edit().putBoolean("trig_wake", true).apply()
                }
            }
        }
    }

    private suspend fun interpreterStep(lang: String) {
        update("Interpreting into $lang")
        val heard = try {
            listener.listen()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList<String>()
        }
        val said = heard.firstOrNull().orEmpty().trim()
        if (said.isEmpty()) {
            delay(200)
            return
        }
        if (Regex("stop (translating|interpreting)|interpreter off|exit interpreter", RegexOption.IGNORE_CASE).containsMatchIn(said)) {
            Assistant.interpreterLang = null
            Assistant.interpreterCode = null
            sayLine("Interpreter off.")
            return
        }
        log("You: $said")
        try {
            val t = assistant.translate(said, lang)
            log("Jarvis ($lang): $t")
            assistant.speakIn(t, Assistant.interpreterCode)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("Jarvis: Translation failed. ${e.message?.take(80).orEmpty()}")
        }
    }

    private suspend fun clapStep() {
        update(idleText())
        try {
            if (!waitForClap()) return
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!micWarned) {
                micWarned = true
                log("Jarvis: I can't use the microphone for clap detection right now.")
            }
            delay(5000)
            return
        }
        micWarned = false
        answerTrigger()
    }

    /** True while a video or song is playing, and for a few seconds after, to cover gaps between tracks. */
    private fun mediaBusy(): Boolean {
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val now = System.currentTimeMillis()
        if (am.isMusicActive) lastMediaAt = now
        return now - lastMediaAt < 5000
    }

    /**
     * The speech recognizer pauses videos and songs on many phones, so it stays off while something plays.
     * A double clap (if switched on), the floating button and the widget still work.
     */
    private suspend fun mediaStep(clap: Boolean) {
        update(if (clap) "Media playing: double clap or tap to talk" else "Media playing: tap the button or widget to talk")
        if (!clap) {
            delay(2000)
            return
        }
        val ev = try {
            MicStream.next(6000, clapsOnly = true)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            delay(5000)
            return
        }
        if (ev is MicStream.Event.Clap) answerTrigger()
    }

    private suspend fun lockStep(wake: Boolean, clap: Boolean) {
        update(idleText())
        val ev = try {
            MicStream.next(8000)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!micWarned) {
                micWarned = true
                log("Jarvis: I can't use the microphone right now.")
            }
            delay(5000)
            return
        }
        micWarned = false
        when (ev) {
            is MicStream.Event.Clap -> if (clap) answerTrigger()
            is MicStream.Event.Speech -> {
                if (!wake) return
                if (VoiceLock.active(prefs) && !VoicePrint.check(prefs, ev.pcm).first) {
                    rejectNote()
                    return
                }
                val text = transcribe(ev.pcm) ?: return
                var command = WakeWord.command(listOf(text)) ?: return
                if (command.isEmpty()) {
                    log("Jarvis: Yes, boss?")
                    assistant.speak("Yes, boss?")
                    command = hear().orEmpty().trim()
                    if (command.isEmpty()) return
                }
                runCommand(command)
            }
            else -> {}
        }
    }

    /** Reads out waiting alerts such as calls and low battery. */
    private suspend fun sayPending() {
        var spoken = 0
        while (spoken < 3) {
            val note = JarvisNotificationService.pending.poll() ?: break
            log("Jarvis: $note")
            assistant.speak(note)
            spoken++
        }
        JarvisNotificationService.pending.clear()
    }

    private suspend fun wakeStep(clapAware: Boolean) {
        sayPending()
        var clapped = false
        val detector = LevelClapDetector()
        var speaking = false
        val heard = try {
            listener.listen(if (!clapAware) null else { db, said ->
                if (said) speaking = true
                if (!clapped && detector.onLevel(db, speaking, System.currentTimeMillis())) {
                    clapped = true
                    listener.interrupt()
                }
            })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList<String>()
        }
        if (clapped) {
            answerTrigger()
            return
        }
        if (heard.isEmpty()) {
            // Silence is normal, so listen again straight away. Only back off on real errors.
            val silence = listener.lastError == SpeechRecognizer.ERROR_NO_MATCH ||
                listener.lastError == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
            misses = if (silence) 0 else misses + 1
            if (misses == 3) listener.problem()?.let {
                log("Jarvis: $it")
                update(it)
            }
            delay(if (silence) 150L else minOf(4000L, 500L * misses))
            return
        }
        if (misses >= 3) update(idleText())
        misses = 0
        var command = WakeWord.command(heard) ?: return
        if (command.isEmpty()) {
            log("Jarvis: Yes, boss?")
            assistant.speak("Yes, boss?")
            command = hear().orEmpty().trim()
            if (command.isEmpty()) return
        }
        runCommand(command)
        update(idleText())
    }

    // ---------------- notification ----------------

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Jarvis background mode", NotificationManager.IMPORTANCE_LOW))
    }

    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, JarvisService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Jarvis")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(0, "Stop", stop)
            .build()
    }

    private fun update(text: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, notification(text))
    }

    override fun onDestroy() {
        running = false
        try { unregisterReceiver(batteryReceiver) } catch (e: Exception) {}
        try { unregisterReceiver(phoneReceiver) } catch (e: Exception) {}
        ringJob?.cancel()
        scope.cancel()
        listener.stop()
        assistant.voice.stop()
        try { wakeLock?.release() } catch (e: Exception) {}
        super.onDestroy()
    }
}
