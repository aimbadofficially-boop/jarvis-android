package com.jarvis.assistant

import android.content.Context
import java.io.File

/** Things Jarvis remembers about you between conversations. */
object Memory {
    private fun file(ctx: Context) = File(ctx.applicationContext.filesDir, "memory.txt")

    @Synchronized
    fun all(ctx: Context): List<String> {
        val f = file(ctx)
        return if (f.exists()) f.readLines().filter { it.isNotBlank() } else emptyList()
    }

    @Synchronized
    private fun save(ctx: Context, items: List<String>) {
        file(ctx).writeText(items.joinToString("\n"))
    }

    fun add(ctx: Context, fact: String): String {
        val f = fact.trim().replace("\n", " ").take(300)
        if (f.isBlank()) return "Nothing to remember."
        val list = all(ctx).toMutableList()
        if (list.any { it.equals(f, true) }) return "I already know that."
        list.add(f)
        while (list.size > 100) list.removeAt(0)
        save(ctx, list)
        return "Remembered."
    }

    fun forget(ctx: Context, text: String): String {
        val q = text.trim().lowercase()
        if (q.isBlank()) return "Tell me what to forget."
        val list = all(ctx)
        val keep = list.filterNot { it.lowercase().contains(q) }
        save(ctx, keep)
        return "Forgot ${list.size - keep.size} item(s)."
    }

    fun clear(ctx: Context) = save(ctx, emptyList())

    fun replaceAll(ctx: Context, items: List<String>) = save(ctx, items.map { it.trim() }.filter { it.isNotEmpty() }.takeLast(100))

    fun asPrompt(ctx: Context): String {
        val l = all(ctx)
        return if (l.isEmpty()) "" else "\n\nThings the user has told you to remember:\n" + l.joinToString("\n") { "- $it" }
    }
}
