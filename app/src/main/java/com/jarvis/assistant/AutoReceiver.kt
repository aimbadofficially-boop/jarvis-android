package com.jarvis.assistant

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Alarms and button taps for the evening summary, timed Do Not Disturb and the phone finder. */
class AutoReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        when (intent.action) {
            DndAuto.ON, DndAuto.OFF, DndAuto.FOCUS_OFF -> DndAuto.onAlarm(ctx, intent.action!!)
            Evening.ACTION -> {
                Evening.schedule(ctx)
                try { JarvisService.speakPrompt(ctx, Evening.prompt(ctx)) } catch (e: Exception) {}
            }
            Finder.STOP -> Finder.stop(ctx)
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> {
                Evening.schedule(ctx)
                DndAuto.arm(ctx)
            }
        }
    }
}
