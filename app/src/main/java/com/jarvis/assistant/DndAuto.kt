package com.jarvis.assistant

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import java.util.Calendar

/** Do Not Disturb that turns itself off again: a timed focus session, and a daily schedule such as bedtime. */
object DndAuto {
    const val ON = "com.jarvis.assistant.DND_ON"
    const val OFF = "com.jarvis.assistant.DND_OFF"
    const val FOCUS_OFF = "com.jarvis.assistant.DND_FOCUS_OFF"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE)

    private fun pi(ctx: Context, code: Int, action: String): PendingIntent = PendingIntent.getBroadcast(
        ctx, code, Intent(ctx, AutoReceiver::class.java).setAction(action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun show(ctx: Context): PendingIntent = PendingIntent.getActivity(
        ctx, 8, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun setAt(ctx: Context, at: Long, code: Int, action: String) {
        ctx.getSystemService(AlarmManager::class.java).setAlarmClock(AlarmManager.AlarmClockInfo(at, show(ctx)), pi(ctx, code, action))
    }

    /** Do Not Disturb now, and off again after [minutes]. */
    fun focus(ctx: Context, minutes: Int): String {
        val r = Modes.doNotDisturb(ctx, ctx, true)
        if (!r.startsWith("Do Not Disturb is on")) return r
        val m = minutes.coerceIn(1, 720)
        setAt(ctx, System.currentTimeMillis() + m * 60_000L, 21, FOCUS_OFF)
        return "Do Not Disturb is on for $m minutes (alarms still ring). I'll switch it off afterwards."
    }

    private fun parse(s: String): Pair<Int, Int>? =
        Regex("^(\\d{1,2}):(\\d{2})$").find(s.trim())?.let { it.groupValues[1].toInt() to it.groupValues[2].toInt() }?.takeIf { it.first < 24 && it.second < 60 }

    private fun next(h: Int, m: Int): Long = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, h); set(Calendar.MINUTE, m); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        if (timeInMillis <= System.currentTimeMillis() + 1000) add(Calendar.DAY_OF_YEAR, 1)
    }.timeInMillis

    /** Daily schedule: on at [from], off at [to]. Blank values turn the schedule off. */
    fun schedule(ctx: Context, from: String, to: String): String {
        val f = parse(from)
        val t = parse(to)
        if (from.isBlank() || to.isBlank() || from.equals("off", true)) {
            prefs(ctx).edit().remove("dnd_from").remove("dnd_to").apply()
            arm(ctx)
            return "The daily Do Not Disturb schedule is off."
        }
        if (f == null || t == null) return "Give me times like 22:30 and 06:30."
        prefs(ctx).edit().putString("dnd_from", from.trim()).putString("dnd_to", to.trim()).apply()
        arm(ctx)
        return "Do Not Disturb will turn on at $from and off at $to every day (alarms still ring). Jarvis needs Do Not Disturb access in the phone's settings for this."
    }

    /** Sets the next on and off alarms from the saved schedule. */
    fun arm(ctx: Context) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        am.cancel(pi(ctx, 22, ON))
        am.cancel(pi(ctx, 23, OFF))
        val f = parse(prefs(ctx).getString("dnd_from", "").orEmpty()) ?: return
        val t = parse(prefs(ctx).getString("dnd_to", "").orEmpty()) ?: return
        setAt(ctx, next(f.first, f.second), 22, ON)
        setAt(ctx, next(t.first, t.second), 23, OFF)
    }

    fun onAlarm(ctx: Context, action: String) {
        try {
            when (action) {
                ON -> Modes.doNotDisturb(ctx, ctx, true)
                OFF, FOCUS_OFF -> Modes.doNotDisturb(ctx, ctx, false)
            }
        } catch (e: Exception) {
            // no access: nothing to do
        }
        if (action != FOCUS_OFF) arm(ctx)
    }
}
