package com.jarvis.assistant

import android.app.Notification
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import java.util.concurrent.ConcurrentLinkedQueue

/** Lets Jarvis read incoming notifications. Only works after the user turns on Notification access. */
class JarvisNotificationService : NotificationListenerService() {

    data class Item(val time: Long, val app: String, val title: String, val text: String)

    /** A conversation in a notification that can be answered from here (WhatsApp, Messenger, SMS and similar). */
    class Reply(val time: Long, val pkg: String, val app: String, val who: String, val text: String, val action: Notification.Action, val inputs: Array<RemoteInput>)

    companion object {
        private val replies = ArrayDeque<Reply>()

        fun replyList(): List<Reply> = synchronized(replies) { replies.toList().reversed() }

        /** Sends a typed reply into the newest conversation matching [who]. Returns a result for the assistant. */
        fun sendReply(ctx: Context, who: String, message: String): String {
            val q = who.trim().lowercase()
            val r = replyList().firstOrNull { q.isEmpty() || it.who.lowercase().contains(q) || it.app.lowercase().contains(q) }
                ?: return "I don't see a message from \"$who\" that I can reply to. Replies only work to recent notifications, and need Notification access."
            return try {
                val intent = Intent()
                val b = Bundle()
                for (ri in r.inputs) b.putCharSequence(ri.resultKey, message)
                RemoteInput.addResultsToIntent(r.inputs, intent, b)
                r.action.actionIntent.send(ctx, 0, intent)
                synchronized(replies) { replies.remove(r) }
                "Replied to ${r.who} in ${r.app}."
            } catch (e: Exception) {
                "I couldn't send that reply: ${e.message}"
            }
        }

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
        val act = n.actions?.firstOrNull { a -> a.remoteInputs?.any { it.allowFreeFormInput } == true }
        if (act != null && title.isNotBlank()) {
            val inputs = act.remoteInputs.filter { it.allowFreeFormInput }.toTypedArray()
            synchronized(replies) {
                replies.removeAll { it.pkg == sbn.packageName && it.who == title }
                replies.addLast(Reply(sbn.postTime, sbn.packageName, app, title, text, act, inputs))
                while (replies.size > 20) replies.removeFirst()
            }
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
