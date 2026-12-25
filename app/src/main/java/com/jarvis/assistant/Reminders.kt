package com.jarvis.assistant

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/**
 * Saved reminders. They are stored on the phone, set as exact alarms (they fire even in sleep mode),
 * restored after a restart, and can be listed, cancelled and repeated.
 */
object Reminders {
    const val ACTION = "com.jarvis.assistant.REMINDER"
    private const val KEY = "reminders"
    private val fmt = SimpleDateFormat("EEE d MMM, h:mm a", Locale.getDefault())

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE)

    private fun load(ctx: Context): MutableList<JSONObject> {
        val arr = try { JSONArray(prefs(ctx).getString(KEY, "[]")) } catch (e: Exception) { JSONArray() }
        return MutableList(arr.length()) { arr.getJSONObject(it) }
    }

    private fun save(ctx: Context, list: List<JSONObject>) {
        val arr = JSONArray()
        list.forEach { arr.put(it) }
        prefs(ctx).edit().putString(KEY, arr.toString()).apply()
        try { JarvisWidget.refresh(ctx) } catch (e: Exception) {}
    }

    private fun pending(ctx: Context, id: Int): PendingIntent = PendingIntent.getBroadcast(
        ctx, 1000 + id,
        Intent(ctx, ReminderReceiver::class.java).setAction(ACTION).putExtra("id", id),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun arm(ctx: Context, r: JSONObject) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        val show = PendingIntent.getActivity(
            ctx, 8, Intent(ctx, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        am.setAlarmClock(AlarmManager.AlarmClockInfo(r.getLong("at"), show), pending(ctx, r.getInt("id")))
    }

    private fun describe(r: JSONObject): String {
        val rep = r.optString("repeat", "none")
        return "#${r.getInt("id")}: \"${r.getString("text")}\" at ${fmt.format(r.getLong("at"))}" + if (rep != "none") " (repeats $rep)" else ""
    }

    /** Adds a reminder at an exact time (epoch millis). */
    fun add(ctx: Context, at: Long, text: String, repeat: String = "none"): String {
        if (text.isBlank()) return "What should I remind you about?"
        if (at <= System.currentTimeMillis()) return "That time has already passed."
        val list = load(ctx)
        val id = (list.maxOfOrNull { it.getInt("id") } ?: 0) + 1
        val rep = if (repeat in listOf("daily", "weekly")) repeat else "none"
        val r = JSONObject().put("id", id).put("at", at).put("text", text.trim()).put("repeat", rep)
        list.add(r)
        save(ctx, list)
        arm(ctx, r)
        return "Reminder set. ${describe(r)}"
    }

    /** Parses "yyyy-MM-dd HH:mm" in the phone's time zone. */
    fun parse(s: String): Long? = try {
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).parse(s.trim().replace("T", " "))?.time
    } catch (e: Exception) { null }

    /** The next few reminders as short lines, for the home-screen widget. */
    fun upcoming(ctx: Context, n: Int): List<String> {
        val f = SimpleDateFormat("EEE h:mm a", Locale.getDefault())
        return load(ctx).sortedBy { it.getLong("at") }.take(n).map { "${f.format(it.getLong("at"))}  ${it.getString("text")}" }
    }

    fun list(ctx: Context): String {
        val l = load(ctx).sortedBy { it.getLong("at") }
        return if (l.isEmpty()) "No reminders are set." else l.joinToString("\n") { describe(it) }
    }

    /** Cancels by id, by words in the text, or everything with "all". */
    fun cancel(ctx: Context, which: String): String {
        val list = load(ctx)
        if (list.isEmpty()) return "There are no reminders to cancel."
        val w = which.trim().removePrefix("#").lowercase()
        val hit = if (w == "all" || w == "everything") list.toList()
        else {
            val byId = w.toIntOrNull()?.let { id -> list.filter { it.getInt("id") == id } }.orEmpty()
            if (byId.isNotEmpty()) byId else list.filter { it.getString("text").lowercase().contains(w) }
        }
        if (hit.isEmpty()) return "I couldn't find a reminder matching that. Current reminders:\n" + list(ctx)
        val am = ctx.getSystemService(AlarmManager::class.java)
        hit.forEach { am.cancel(pending(ctx, it.getInt("id"))) }
        save(ctx, list.filter { r -> hit.none { it.getInt("id") == r.getInt("id") } })
        return "Cancelled: " + hit.joinToString("; ") { "\"${it.getString("text")}\"" }
    }

    /** Re-arms everything after a restart or an app update; drops one-off reminders long past. */
    fun restore(ctx: Context) {
        val now = System.currentTimeMillis()
        val keep = mutableListOf<JSONObject>()
        for (r in load(ctx)) {
            if (r.getLong("at") <= now) {
                val rep = r.optString("repeat", "none")
                if (rep == "none") {
                    // Missed while the phone was off: tell the user now rather than silently losing it.
                    if (now - r.getLong("at") < 24 * 3600_000L) fire(ctx, r, missed = true)
                    continue
                }
                advance(r, now)
            }
            keep.add(r)
            arm(ctx, r)
        }
        save(ctx, keep)
    }

    private fun advance(r: JSONObject, now: Long) {
        val step = if (r.optString("repeat") == "weekly") Calendar.WEEK_OF_YEAR else Calendar.DAY_OF_YEAR
        val c = Calendar.getInstance().apply { timeInMillis = r.getLong("at") }
        while (c.timeInMillis <= now) c.add(step, 1)
        r.put("at", c.timeInMillis)
    }

    private fun fire(ctx: Context, r: JSONObject, missed: Boolean) {
        val text = r.getString("text")
        Notifier.post(ctx, if (missed) "Missed reminder" else "Jarvis reminder", text)
        Transcript.add(ctx, "Jarvis: Reminder: $text")
        try {
            JarvisService.speakPrompt(
                ctx,
                "Say this reminder to the user in one short, friendly spoken sentence" + (if (missed) " (it went off while the phone was off)" else "") +
                    ", without calling any tools. The reminder text is: \"$text\""
            )
        } catch (e: Exception) {
            // the notification still shows
        }
    }

    fun onAlarm(ctx: Context, id: Int) {
        val list = load(ctx)
        val r = list.firstOrNull { it.getInt("id") == id } ?: return
        fire(ctx, r, missed = false)
        if (r.optString("repeat", "none") == "none") {
            save(ctx, list.filter { it.getInt("id") != id })
        } else {
            advance(r, System.currentTimeMillis())
            save(ctx, list)
            arm(ctx, r)
        }
    }
}
