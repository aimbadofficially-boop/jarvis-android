package com.jarvis.assistant

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** The daily evening summary: Jarvis tells you how the day went and what is still waiting. */
object Evening {
    const val ACTION = "com.jarvis.assistant.EVENING"

    private fun pending(ctx: Context): PendingIntent = PendingIntent.getBroadcast(
        ctx, 31, Intent(ctx, AutoReceiver::class.java).setAction(ACTION), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    fun schedule(ctx: Context): String {
        val am = ctx.getSystemService(AlarmManager::class.java)
        am.cancel(pending(ctx))
        val t = ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE).getString("evening_time", "").orEmpty().trim()
        val m = Regex("^(\\d{1,2}):(\\d{2})$").find(t) ?: return "The evening summary is off."
        val h = m.groupValues[1].toInt()
        val min = m.groupValues[2].toInt()
        if (h > 23 || min > 59) return "That isn't a valid time."
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, h); set(Calendar.MINUTE, min); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            if (timeInMillis <= System.currentTimeMillis() + 1000) add(Calendar.DAY_OF_YEAR, 1)
        }
        val show = PendingIntent.getActivity(ctx, 8, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        am.setAlarmClock(AlarmManager.AlarmClockInfo(cal.timeInMillis, show), pending(ctx))
        return "Evening summary set for %02d:%02d every day.".format(h, min)
    }

    /** The request Jarvis answers aloud, with today's facts already filled in. */
    fun prompt(ctx: Context): String {
        val today = SimpleDateFormat("d MMM", Locale.getDefault()).format(Date())
        val done = ActionLog.recent(ctx, 60).lines().filter { it.startsWith(today) }
            .mapNotNull { it.substringAfter("| ", "").substringBefore(' ').takeIf { n -> n.isNotBlank() } }
        val tasks = if (done.isEmpty()) "nothing much" else "${done.size} things, mostly " + done.groupBy { it }.entries.sortedByDescending { it.value.size }.take(3).joinToString(", ") { it.key.replace('_', ' ') }
        val spent = Spending.today(ctx)
        val usage = Blocker.usageToday(ctx)
        return "Give the user a short spoken evening summary of about four sentences. Facts for today: Jarvis did $tasks for them. " +
            (if (spent.isNotEmpty()) "Spending: $spent " else "No spending was logged. ") +
            (if (usage.isNotEmpty()) "Time in limited apps: $usage. " else "") +
            "Reminders still waiting: " + Reminders.list(ctx).replace('\n', ' ') + " " +
            "Use calendar_list for tomorrow (days 2) and mention the first event. Be warm and brief, wish them a good night, and don't mention anything that failed."
    }
}
