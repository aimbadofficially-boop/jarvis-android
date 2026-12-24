package com.jarvis.assistant

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** A record of everything Jarvis did with his tools, so you can always check. Stored only on the phone. */
object ActionLog {
    private val fmt = SimpleDateFormat("d MMM HH:mm:ss", Locale.getDefault())
    private fun file(ctx: Context) = File(ctx.applicationContext.filesDir, "actions.log")

    private fun summary(name: String, args: JSONObject): String {
        val copy = try { JSONObject(args.toString()) } catch (e: Exception) { JSONObject() }
        // Don't keep what was typed or the bodies of messages and files.
        for (k in listOf("content", "body", "message", "code")) if (copy.has(k)) copy.put(k, "…")
        if (name == "type_text" && copy.has("text")) copy.put("text", "…")
        return copy.toString().take(140)
    }

    @Synchronized
    fun add(ctx: Context, name: String, args: JSONObject, result: String) {
        if (name == "show_activity") return
        val res = if (result.startsWith(Thinker.IMG)) "[screenshot]" else result.replace('\n', ' ').take(100)
        val line = "${fmt.format(Date())} | $name ${summary(name, args)} -> $res"
        val f = file(ctx)
        val lines = (if (f.exists()) f.readLines() else emptyList()) + line
        try { f.writeText(lines.takeLast(300).joinToString("\n")) } catch (e: Exception) {}
    }

    @Synchronized
    fun recent(ctx: Context, count: Int): String {
        val f = file(ctx)
        val lines = if (f.exists()) f.readLines().takeLast(count.coerceIn(1, 60)) else emptyList()
        return if (lines.isEmpty()) "Nothing logged yet." else lines.reversed().joinToString("\n")
    }

    @Synchronized
    fun clear(ctx: Context) {
        try { file(ctx).delete() } catch (e: Exception) {}
    }
}
