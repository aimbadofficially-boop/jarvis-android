package com.jarvis.assistant

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.util.Calendar

/** The daily morning briefing: an alarm that makes Jarvis speak without being asked. */
object Briefing {
    const val ACTION = "com.jarvis.assistant.BRIEFING"

    const val PROMPT = "Give the user a short spoken morning briefing of about four sentences. Greet them, say today's date, " +
        "tell them what is on their calendar today (use calendar_list), and if Gmail is set up say whether any recent emails look important (use email_list). " +
        "If you know their city from memory, add one line of weather using web_search. Skip anything that fails, and don't mention that you skipped it."

    private fun pending(ctx: Context): PendingIntent = PendingIntent.getBroadcast(
        ctx, 7, Intent(ctx, BriefingReceiver::class.java).setAction(ACTION),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    /** Sets (or clears) the alarm from the saved time. Returns a short status. */
    fun schedule(ctx: Context): String {
        val am = ctx.getSystemService(AlarmManager::class.java)
        am.cancel(pending(ctx))
        val t = ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE).getString("brief_time", "").orEmpty().trim()
        val m = Regex("^(\\d{1,2}):(\\d{2})$").find(t) ?: return "The morning briefing is off."
        val h = m.groupValues[1].toInt()
        val min = m.groupValues[2].toInt()
        if (h > 23 || min > 59) return "That isn't a valid time."
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, h); set(Calendar.MINUTE, min); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            if (timeInMillis <= System.currentTimeMillis() + 1000) add(Calendar.DAY_OF_YEAR, 1)
        }
        val show = PendingIntent.getActivity(
            ctx, 8, Intent(ctx, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        am.setAlarmClock(AlarmManager.AlarmClockInfo(cal.timeInMillis, show), pending(ctx))
        return "Morning briefing set for %02d:%02d every day.".format(h, min)
    }
}

class BriefingReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        Briefing.schedule(ctx)
        if (intent.action == Briefing.ACTION) JarvisService.speakPrompt(ctx, Briefing.PROMPT)
    }
}
