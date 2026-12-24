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
        private val seen = HashMap<String, Long>()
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
        // Progress bars, media players, calls and other updating notifications re-post constantly. Skip them.
        val skipCategories = setOf(
            Notification.CATEGORY_TRANSPORT, Notification.CATEGORY_PROGRESS, Notification.CATEGORY_CALL,
            Notification.CATEGORY_ALARM, Notification.CATEGORY_SERVICE, Notification.CATEGORY_STATUS, Notification.CATEGORY_SYSTEM,
        )
        if (n.category in skipCategories) return
        val ex = n.extras
        if (ex.getInt(Notification.EXTRA_PROGRESS_MAX, 0) > 0 || ex.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE, false)) return
        if (n.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0 && n.category == null && sbn.notification.visibility == Notification.VISIBILITY_SECRET) return
        val title = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = (ex.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: ex.getCharSequence(Notification.EXTRA_TEXT))?.toString().orEmpty()
        if (title.isBlank() && text.isBlank()) return
        val app = try {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(sbn.packageName, 0)).toString()
        } catch (e: Exception) {
            sbn.packageName
        }
        // The same notification posted again (an update, or the same words) is only reported once every half hour.
        val fingerprint = "${sbn.packageName}|$title|${text.take(120)}"
        val now = System.currentTimeMillis()
        synchronized(seen) {
            if (now - (seen[fingerprint] ?: 0L) < 30 * 60 * 1000L) return
            seen[fingerprint] = now
            if (seen.size > 300) seen.entries.removeAll { now - it.value > 30 * 60 * 1000L }
        }
        synchronized(recent) {
            recent.addLast(Item(sbn.postTime, app, title, text))
            while (recent.size > 50) recent.removeFirst()
        }
        val prefs = getSharedPreferences("jarvis", MODE_PRIVATE)
        if (JarvisService.running && (Assistant.driving || prefs.getBoolean("announce_notifs", false))) {
            if (pending.size >= 5) return
            pending.add("New notification from $app. $title. ${text.take(160)}")
        }
    }
}
