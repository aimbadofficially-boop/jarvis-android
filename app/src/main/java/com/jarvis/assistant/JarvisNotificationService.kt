package com.jarvis.assistant

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import java.util.concurrent.ConcurrentLinkedQueue

/** Lets Jarvis read incoming notifications. Only works after the user turns on Notification access. */
class JarvisNotificationService : NotificationListenerService() {

    data class Item(val time: Long, val app: String, val title: String, val text: String)

    companion object {
        private val recent = ArrayDeque<Item>()
        val pending = ConcurrentLinkedQueue<String>()

        @Volatile
        var connected = false

        fun latest(count: Int): List<Item> = synchronized(recent) { recent.toList().takeLast(count).reversed() }
    }

    override fun onListenerConnected() {
        connected = true
    }

    override fun onListenerDisconnected() {
        connected = false
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName == packageName) return
        val n = sbn.notification
        if ((n.flags and Notification.FLAG_ONGOING_EVENT) != 0 || (n.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return
        val ex = n.extras
        val title = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = (ex.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: ex.getCharSequence(Notification.EXTRA_TEXT))?.toString().orEmpty()
        if (title.isBlank() && text.isBlank()) return
        val app = try {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(sbn.packageName, 0)).toString()
        } catch (e: Exception) {
            sbn.packageName
        }
        synchronized(recent) {
            recent.addLast(Item(sbn.postTime, app, title, text))
            while (recent.size > 50) recent.removeFirst()
        }
        val prefs = getSharedPreferences("jarvis", MODE_PRIVATE)
        if (JarvisService.running && (Assistant.driving || prefs.getBoolean("announce_notifs", false))) {
            pending.add("New notification from $app. $title. ${text.take(160)}")
        }
    }
}
