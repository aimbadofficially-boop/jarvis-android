package com.jarvis.assistant

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import android.speech.SpeechRecognizer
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

/**
 * Keeps Jarvis listening while the app is closed or the screen is off.
 * Say "Jarvis" followed by a request, or just "Jarvis" and wait for "Yes, boss?".
 */
class JarvisService : Service() {

    companion object {
        private const val CHANNEL = "jarvis_background"
        private const val NOTIF_ID = 42
        private const val ACTION_STOP = "com.jarvis.assistant.STOP"

        @Volatile
        var running = false

        fun start(ctx: Context) {
            ContextCompat.startForegroundService(ctx, Intent(ctx, JarvisService::class.java))
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, JarvisService::class.java))
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var assistant: Assistant
    private lateinit var listener: Listener
    private var loop: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        listener = Listener(this)
        assistant = Assistant(this) { msg ->
            log("Jarvis: $msg Say yes or no.")
            assistant.speak("$msg Say yes or no.")
            val answer = listener.listenOnce().orEmpty().lowercase()
            log("You: $answer")
            listOf("yes", "yeah", "yep", "sure", "go ahead", "do it", "confirm").any { answer.contains(it) }
        }
        running = true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        createChannel()
        ServiceCompat.startForeground(
            this, NOTIF_ID, notification("Listening for \"Jarvis\""),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        )
        if (wakeLock == null) {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "jarvis:listening").apply {
                acquire(12 * 60 * 60 * 1000L)
            }
        }
        if (loop == null) loop = scope.launch { listenLoop() }
        return START_STICKY
    }

    private suspend fun listenLoop() {
        var misses = 0
        while (scope.isActive) {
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
            if (misses >= 3) update("Listening for \"Jarvis\"")
            misses = 0

            var command = WakeWord.command(heard) ?: continue

            if (command.isEmpty()) {
                log("Jarvis: Yes, boss?")
                assistant.speak("Yes, boss?")
                command = listener.listenOnce().orEmpty().trim()
                if (command.isEmpty()) continue
            }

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
            update("Listening for \"Jarvis\"")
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
        scope.cancel()
        listener.stop()
        assistant.voice.stop()
        try { wakeLock?.release() } catch (e: Exception) {}
        super.onDestroy()
    }
}
