package com.jarvis.assistant

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Keeps Jarvis listening while the app is closed or the screen is off.
 * Say "Jarvis" followed by a request, or just "Jarvis" and wait for "Yes, boss?".
 */
class JarvisService : Service() {

    companion object {
        private const val CHANNEL = "jarvis_background"
        private const val NOTIF_ID = 42
        private const val ACTION_STOP = "com.jarvis.assistant.STOP"
        const val ACTION_LISTEN = "com.jarvis.assistant.LISTEN_NOW"

        @Volatile
        var running = false

        /** True when the service is waiting for a double clap instead of the word "Jarvis". */
        @Volatile
        var clap = false

        fun start(ctx: Context, clapMode: Boolean = false) {
            ContextCompat.startForegroundService(
                ctx, Intent(ctx, JarvisService::class.java).putExtra("clap", clapMode)
            )
        }

        /** Starts listening right away without the wake word (used by the floating button). */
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
    private var loop: Job? = null
    private var oneShot = false
    private var clapMode = false
    private var micWarned = false
    private val phoneReceiver = object : BroadcastReceiver() {
        private var last = ""
        override fun onReceive(c: Context, i: Intent) {
            val state = i.getStringExtra(TelephonyManager.EXTRA_STATE) ?: return
            if (state == TelephonyManager.EXTRA_STATE_RINGING) {
                val canSeeNumber = c.checkSelfPermission(android.Manifest.permission.READ_CALL_LOG) == android.content.pm.PackageManager.PERMISSION_GRANTED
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
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        listener = Listener(this)
        assistant = Assistant(
            this,
            confirm = { msg ->
                log("Jarvis: $msg Say yes or no.")
                assistant.speak("$msg Say yes or no.")
                val answer = listener.listenOnce().orEmpty().lowercase()
                log("You: $answer")
                listOf("yes", "yeah", "yep", "sure", "go ahead", "do it", "confirm").any { answer.contains(it) }
            },
            askText = { prompt ->
                // The passcode is never written to the chat log.
                assistant.speak(prompt)
                listener.listenOnce()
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
        if (intent?.hasExtra("clap") == true) {
            val c = intent.getBooleanExtra("clap", false)
            if (c != clapMode) {
                clapMode = c
                clap = c
                loop?.cancel()
                loop = null
            }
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
                    log("Jarvis: I couldn't do the briefing. ${e.message?.take(80).orEmpty()}")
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

    private fun idleText() = if (clapMode) "Listening for a double clap" else "Listening for \"Jarvis\""

    /** Waits until the user claps twice in a row. Short, sharp, loud sounds count; speech and music don't. */
    private suspend fun waitForClap() = withContext(Dispatchers.IO) {
        val rate = 16000
        val frame = rate / 50
        val minBuf = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = AudioRecord(
            MediaRecorder.AudioSource.MIC, rate, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, frame * 8)
        )
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            throw IllegalStateException("The microphone isn't available.")
        }
        val buf = ShortArray(frame)
        try {
            rec.startRecording()
            var noise = 600.0
            var inEvent = false
            var eventStart = 0L
            var firstClap = 0L
            while (isActive) {
                val n = rec.read(buf, 0, frame)
                if (n <= 0) continue
                var sum = 0.0
                for (k in 0 until n) sum += buf[k] * buf[k].toDouble()
                val rms = Math.sqrt(sum / n)
                val now = System.currentTimeMillis()
                val loud = rms > maxOf(2500.0, noise * 5)
                if (loud && !inEvent) {
                    inEvent = true
                    eventStart = now
                } else if (!loud && inEvent) {
                    inEvent = false
                    if (now - eventStart <= 220) {
                        val gap = eventStart - firstClap
                        if (firstClap != 0L && gap in 150L..900L) return@withContext
                        firstClap = eventStart
                    }
                }
                if (!inEvent) noise = noise * 0.98 + rms * 0.02
                if (firstClap != 0L && !inEvent && now - firstClap > 1000) firstClap = 0L
            }
        } finally {
            try { rec.stop() } catch (e: Exception) {}
            rec.release()
        }
    }

    private suspend fun runCommand(command: String) {
        log("You: $command")
        update("Working on it…")
        try {
            val reply = assistant.ask(command)
            log("Jarvis: $reply")
            assistant.speak(reply)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val msg = "Sorry boss, that didn't work. ${e.message?.take(80).orEmpty()}"
            log("Jarvis: $msg")
            assistant.speak(msg)
        }
    }

    private suspend fun listenLoop(immediate: Boolean) {
        var misses = 0
        var now = immediate
        while (scope.isActive) {
            if (now) {
                now = false
                update("Listening…")
                val c = listener.listenOnce().orEmpty().trim()
                if (c.isNotEmpty()) runCommand(c)
                if (Assistant.interpreterLang != null) oneShot = false
                if (oneShot) {
                    stopSelf()
                    return
                }
                update(idleText())
                continue
            }
            val lang = Assistant.interpreterLang
            if (lang != null) {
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
                    continue
                }
                if (Regex("stop (translating|interpreting)|interpreter off|exit interpreter", RegexOption.IGNORE_CASE).containsMatchIn(said)) {
                    Assistant.interpreterLang = null
                    Assistant.interpreterCode = null
                    log("Jarvis: Interpreter off.")
                    assistant.speak("Interpreter off.")
                    continue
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
                continue
            }
            if (clapMode) {
                update(idleText())
                try {
                    waitForClap()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (!micWarned) {
                        micWarned = true
                        log("Jarvis: I can't use the microphone for clap detection right now.")
                    }
                    delay(5000)
                    continue
                }
                micWarned = false
                log("Jarvis: Yes, boss?")
                assistant.speak("Yes, boss?")
                update("Listening…")
                val c = listener.listenOnce().orEmpty().trim()
                if (c.isNotEmpty()) runCommand(c)
                continue
            }
            var spoken = 0
            while (spoken < 3) {
                val note = JarvisNotificationService.pending.poll() ?: break
                log("Jarvis: $note")
                assistant.speak(note)
                spoken++
            }
            JarvisNotificationService.pending.clear()
            val heard = try {
                listener.listen()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                emptyList<String>()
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
                continue
            }
            if (misses >= 3) update(idleText())
            misses = 0

            var command = WakeWord.command(heard) ?: continue

            if (command.isEmpty()) {
                log("Jarvis: Yes, boss?")
                assistant.speak("Yes, boss?")
                command = listener.listenOnce().orEmpty().trim()
                if (command.isEmpty()) continue
            }

            runCommand(command)
            update(idleText())
        }
    }

    private fun log(s: String) = Transcript.add(this, s)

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
        clap = false
        try { unregisterReceiver(batteryReceiver) } catch (e: Exception) {}
        try { unregisterReceiver(phoneReceiver) } catch (e: Exception) {}
        scope.cancel()
        listener.stop()
        assistant.voice.stop()
        try { wakeLock?.release() } catch (e: Exception) {}
        super.onDestroy()
    }
}
