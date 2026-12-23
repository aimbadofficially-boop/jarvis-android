package com.jarvis.assistant

import android.content.Context
import org.json.JSONObject
import java.io.File

/** Smart plugs and lights with simple web addresses (Tasmota, Shelly and similar), saved by name. */
object Devices {
    private fun file(ctx: Context) = File(ctx.applicationContext.filesDir, "devices.json")

    @Synchronized
    private fun load(ctx: Context): JSONObject =
        try { JSONObject(file(ctx).readText()) } catch (e: Exception) { JSONObject() }

    @Synchronized
    private fun save(ctx: Context, o: JSONObject) = file(ctx).writeText(o.toString())

    fun put(ctx: Context, name: String, onUrl: String, offUrl: String): String {
        val n = name.trim().take(40)
        if (n.isEmpty()) return "A device needs a name."
        val o = load(ctx)
        o.keys().asSequence().firstOrNull { it.equals(n, true) }?.let { o.remove(it) }
        o.put(n, JSONObject().put("on", onUrl.trim()).put("off", offUrl.trim()))
        save(ctx, o)
        return "Saved the device $n."
    }

    fun url(ctx: Context, name: String, state: String): String? {
        val o = load(ctx)
        val key = o.keys().asSequence().firstOrNull { it.equals(name.trim(), true) } ?: return null
        return o.getJSONObject(key).optString(if (state == "on") "on" else "off", "").ifBlank { null }
    }

    fun names(ctx: Context): List<String> = load(ctx).keys().asSequence().toList()

    fun delete(ctx: Context, name: String): String {
        val o = load(ctx)
        val key = o.keys().asSequence().firstOrNull { it.equals(name.trim(), true) } ?: return "No device called $name."
        o.remove(key)
        save(ctx, o)
        return "Deleted the device $key."
    }

    fun clear(ctx: Context) = save(ctx, JSONObject())

    fun export(ctx: Context): JSONObject = load(ctx)

    fun import(ctx: Context, o: JSONObject) = save(ctx, o)
}
