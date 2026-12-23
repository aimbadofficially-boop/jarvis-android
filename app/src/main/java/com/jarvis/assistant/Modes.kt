package com.jarvis.assistant

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings

/** Do Not Disturb, screen brightness and navigation, used by Focus, Sleep and Driving modes. */
object Modes {
    fun doNotDisturb(launcher: Context, ctx: Context, on: Boolean): String {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (!nm.isNotificationPolicyAccessGranted) {
            try {
                launcher.startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (e: Exception) {}
            return "Do Not Disturb access isn't allowed yet. I opened the settings page; the user needs to switch Jarvis on there."
        }
        // Alarms-only, so a morning alarm still rings.
        nm.setInterruptionFilter(if (on) NotificationManager.INTERRUPTION_FILTER_ALARMS else NotificationManager.INTERRUPTION_FILTER_ALL)
        return if (on) "Do Not Disturb is on (alarms still ring)." else "Do Not Disturb is off."
    }

    fun brightness(launcher: Context, ctx: Context, percent: Int): String {
        if (!Settings.System.canWrite(ctx)) {
            try {
                launcher.startActivity(
                    Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS).setData(Uri.parse("package:${ctx.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (e: Exception) {}
            return "Changing brightness isn't allowed yet. I opened the settings page; the user needs to switch it on for Jarvis."
        }
        val v = (percent.coerceIn(1, 100) * 255 / 100)
        Settings.System.putInt(ctx.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
        Settings.System.putInt(ctx.contentResolver, Settings.System.SCREEN_BRIGHTNESS, v)
        return "Brightness set to $percent percent."
    }

    fun navigate(launcher: Context, destination: String): String {
        val q = Uri.encode(destination)
        return try {
            launcher.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=$q")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            "Navigation to $destination started."
        } catch (e: Exception) {
            try {
                launcher.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=$q")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                "Opened a map for $destination."
            } catch (e2: Exception) {
                "No maps app is available."
            }
        }
    }
}
