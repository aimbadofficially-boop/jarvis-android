package com.jarvis.assistant

import android.app.NotificationManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews

/** The home-screen widget: a talk button, quick buttons for the flashlight and Do Not Disturb, and your next reminders. */
class JarvisWidget : AppWidgetProvider() {
    companion object {
        const val TORCH = "com.jarvis.assistant.WIDGET_TORCH"
        const val DND = "com.jarvis.assistant.WIDGET_DND"

        /** Redraws every widget on the home screen (for example after a reminder changes). */
        fun refresh(ctx: Context) {
            val m = AppWidgetManager.getInstance(ctx)
            val ids = m.getAppWidgetIds(ComponentName(ctx, JarvisWidget::class.java))
            if (ids.isNotEmpty()) JarvisWidget().draw(ctx, m, ids)
        }
    }

    private fun tap(ctx: Context, code: Int, action: String): PendingIntent = PendingIntent.getBroadcast(
        ctx, code, Intent(ctx, JarvisWidget::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun draw(ctx: Context, manager: AppWidgetManager, ids: IntArray) {
        val talk = PendingIntent.getForegroundService(
            ctx, 5, Intent(ctx, JarvisService::class.java).setAction(JarvisService.ACTION_LISTEN),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val next = Reminders.upcoming(ctx, 3)
        val text = if (next.isEmpty()) "No reminders" else next.joinToString("\n")
        for (id in ids) {
            val v = RemoteViews(ctx.packageName, R.layout.widget)
            v.setOnClickPendingIntent(R.id.w_talk, talk)
            v.setOnClickPendingIntent(R.id.w_torch, tap(ctx, 51, TORCH))
            v.setOnClickPendingIntent(R.id.w_dnd, tap(ctx, 52, DND))
            v.setTextViewText(R.id.w_text, text)
            manager.updateAppWidget(id, v)
        }
    }

    override fun onUpdate(ctx: Context, manager: AppWidgetManager, ids: IntArray) = draw(ctx, manager, ids)

    override fun onReceive(ctx: Context, intent: Intent) {
        when (intent.action) {
            TORCH -> try {
                val p = ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE)
                val on = !p.getBoolean("torch_on", false)
                Actions.torch(ctx, on)
                p.edit().putBoolean("torch_on", on).apply()
            } catch (e: Exception) {
                // no flashlight
            }
            DND -> try {
                val nm = ctx.getSystemService(NotificationManager::class.java)
                val on = nm.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_ALL
                Modes.doNotDisturb(ctx, ctx, on)
            } catch (e: Exception) {
                // no access yet
            }
            else -> super.onReceive(ctx, intent)
        }
    }
}
