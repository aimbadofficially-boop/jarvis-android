package com.jarvis.assistant

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.io.File

/** One shared conversation log, so what happens in background mode also shows up in the app. */
object Transcript {
    private const val SEP = "\u001e"
    private val lines = ArrayList<String>()
    private var loaded = false
    private var listener: ((String) -> Unit)? = null
    private val main = Handler(Looper.getMainLooper())

    private fun file(ctx: Context) = File(ctx.applicationContext.filesDir, "transcript.txt")

    @Synchronized
    private fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        val f = file(ctx)
        if (f.exists()) lines.addAll(f.readText().split(SEP).filter { it.isNotBlank() })
    }

    @Synchronized
    fun all(ctx: Context): List<String> {
        load(ctx)
        return lines.toList()
    }

    @Synchronized
    fun add(ctx: Context, line: String) {
        load(ctx)
        lines.add(line)
        while (lines.size > 200) lines.removeAt(0)
        try { file(ctx).writeText(lines.joinToString(SEP)) } catch (e: Exception) {}
        val l = listener
        if (l != null) main.post { l(line) }
    }

    @Synchronized
    fun clear(ctx: Context) {
        load(ctx)
        lines.clear()
        try { file(ctx).delete() } catch (e: Exception) {}
    }

    fun setListener(l: ((String) -> Unit)?) {
        listener = l
    }
}
