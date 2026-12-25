package com.jarvis.assistant

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Handler
import android.os.Looper
import androidx.core.app.NotificationCompat

/** Makes this phone ring loudly, so a paired computer can help you find it. */
object Finder {
    const val STOP = "com.jarvis.assistant.FIND_STOP"
    private val main = Handler(Looper.getMainLooper())
    private var player: MediaPlayer? = null
    private var savedVolume = -1
    private val autoStop = Runnable { stop(appCtx ?: return@Runnable) }
    private var appCtx: Context? = null

    @Synchronized
    fun ring(ctx: Context) {
        val c = ctx.applicationContext
        appCtx = c
        stop(c, quiet = true)
        try {
            val am = c.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            savedVolume = am.getStreamVolume(AudioManager.STREAM_ALARM)
            am.setStreamVolume(AudioManager.STREAM_ALARM, am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0)
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM) ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            val mp = MediaPlayer()
            mp.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            mp.setDataSource(c, uri)
            mp.isLooping = true
            mp.prepare()
            mp.start()
            player = mp
        } catch (e: Exception) {
            // still show the notification
        }
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("jarvis_find", "Find my phone", NotificationManager.IMPORTANCE_HIGH))
        val stopIntent = PendingIntent.getBroadcast(
            c, 40, Intent(c, AutoReceiver::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n = NotificationCompat.Builder(c, "jarvis_find")
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle("Your computer is looking for this phone")
            .setContentText("Tap Stop to silence it.")
            .setOngoing(true)
            .setContentIntent(stopIntent)
            .addAction(0, "Stop", stopIntent)
            .build()
        try { nm.notify(4040, n) } catch (e: Exception) {}
        main.removeCallbacks(autoStop)
        main.postDelayed(autoStop, 90_000)
    }

    @Synchronized
    fun stop(ctx: Context, quiet: Boolean = false) {
        main.removeCallbacks(autoStop)
        try { player?.stop() } catch (e: Exception) {}
        try { player?.release() } catch (e: Exception) {}
        player = null
        if (savedVolume >= 0) {
            try {
                (ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager).setStreamVolume(AudioManager.STREAM_ALARM, savedVolume, 0)
            } catch (e: Exception) {}
            savedVolume = -1
        }
        if (!quiet) try { ctx.getSystemService(NotificationManager::class.java).cancel(4040) } catch (e: Exception) {}
    }
}
