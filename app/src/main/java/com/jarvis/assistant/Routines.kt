package com.jarvis.assistant

import android.content.Context
import org.json.JSONObject
import java.io.File

/** Named routines: a name and the plain-English steps Jarvis carries out when you say it. */
object Routines {
    private fun file(ctx: Context) = File(ctx.applicationContext.filesDir, "routines.json")

    @Synchronized
    private fun load(ctx: Context): JSONObject =
        try { JSONObject(file(ctx).readText()) } catch (e: Exception) { JSONObject() }

    @Synchronized
    private fun save(ctx: Context, o: JSONObject) = file(ctx).writeText(o.toString())

    fun names(ctx: Context): List<String> = load(ctx).keys().asSequence().toList()

    fun get(ctx: Context, name: String): String? {
        val o = load(ctx)
        val key = o.keys().asSequence().firstOrNull { it.equals(name.trim(), true) } ?: return null
        return o.getString(key)
    }

    fun put(ctx: Context, name: String, steps: String): String {
        val n = name.trim().take(40)
        if (n.isEmpty() || steps.isBlank()) return "A routine needs a name and steps."
        val o = load(ctx)
        o.keys().asSequence().firstOrNull { it.equals(n, true) }?.let { o.remove(it) }
        if (o.length() >= 30) return "Too many routines. Delete one first."
        o.put(n, steps.trim().take(1000))
        save(ctx, o)
        return "Saved the routine $n."
    }

    fun delete(ctx: Context, name: String): String {
        val o = load(ctx)
        val key = o.keys().asSequence().firstOrNull { it.equals(name.trim(), true) } ?: return "No routine called $name."
        o.remove(key)
        save(ctx, o)
        return "Deleted the routine $key."
    }

    fun clear(ctx: Context) = save(ctx, JSONObject())

    fun export(ctx: Context): JSONObject = load(ctx)

    fun import(ctx: Context, o: JSONObject) = save(ctx, o)

    fun describe(ctx: Context): String {
        val o = load(ctx)
        return o.keys().asSequence().joinToString("\n") { "• $it: ${o.getString(it)}" }
    }
}
