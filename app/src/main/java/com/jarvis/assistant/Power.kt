package com.jarvis.assistant

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager

/** Battery saver: when the battery is low and not charging, Jarvis stops constant name-listening and waits for a clap or a tap. */
object Power {
    fun percent(ctx: Context): Int {
        val i = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return 100
        val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        return if (level < 0 || scale <= 0) 100 else level * 100 / scale
    }

    private fun charging(ctx: Context): Boolean {
        val i = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return false
        val st = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        return st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL
    }

    fun saving(ctx: Context): Boolean {
        val p = ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE)
        if (!p.getBoolean("saver", true)) return false
        return !charging(ctx) && percent(ctx) <= p.getInt("saver_pct", 20)
    }
}
