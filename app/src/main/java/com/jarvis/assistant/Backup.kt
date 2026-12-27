package com.jarvis.assistant

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Saves and restores Jarvis's settings, memory, routines and devices as one file. */
object Backup {
    private val SECRET = setOf("anthropic", "fastrouter", "frouter_key", "fish", "gmail_pass", "gmail_extra", "ha_token", "github_token", "pass_hash", "pass_salt")

    fun export(ctx: Context, withKeys: Boolean): String {
        val prefs = ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE)
        val p = JSONObject()
        for ((k, v) in prefs.all) {
            if (!withKeys && k in SECRET) continue
            when (v) {
                is String -> p.put(k, v)
                is Boolean -> p.put(k, v)
            }
        }
        return JSONObject()
            .put("version", 1)
            .put("prefs", p)
            .put("memory", JSONArray(Memory.all(ctx)))
            .put("routines", Routines.export(ctx))
            .put("devices", Devices.export(ctx))
            .toString(2)
    }

    /** A readable text file of just the memory and routines (no keys or settings). */
    fun readable(ctx: Context): String {
        val sb = StringBuilder("JARVIS MEMORY, ROUTINES AND SPENDING\n\n== Memory ==\n")
        val mem = Memory.all(ctx)
        if (mem.isEmpty()) sb.append("(nothing yet)\n") else mem.forEach { sb.append("- ").append(it).append('\n') }
        sb.append("\n== Routines ==\n")
        val r = Routines.export(ctx)
        if (r.length() == 0) sb.append("(none yet)\n")
        else r.keys().asSequence().forEach { sb.append("- ").append(it).append(": ").append(r.optString(it)).append('\n') }
        sb.append("\n== Spending ==\n").append(Spending.readable(ctx))
        return sb.toString()
    }

    /**
     * Adds memories and routines from a file without touching anything else. Understands the readable text
     * file from "Download memory & routines", a full JSON backup, or a plain list with one fact per line.
     */
    fun importMemoryAndRoutines(ctx: Context, text: String): String {
        val facts = ArrayList<String>()
        val routines = LinkedHashMap<String, String>()
        val t = text.trim().removePrefix("\uFEFF")
        if (t.startsWith("{")) {
            val o = JSONObject(t)
            o.optJSONArray("memory")?.let { a -> for (i in 0 until a.length()) facts.add(a.optString(i)) }
            o.optJSONObject("routines")?.let { r -> for (k in r.keys()) routines[k] = r.optString(k) }
        } else {
            var section = "memory"
            for (raw in t.lines()) {
                val line = raw.trim()
                if (line.isEmpty()) continue
                if (line.startsWith("==")) {
                    section = when {
                        line.contains("routine", true) -> "routines"
                        line.contains("memory", true) -> "memory"
                        else -> "skip"
                    }
                    continue
                }
                if (line.startsWith("JARVIS ") || line.startsWith("(")) continue
                val item = line.removePrefix("-").removePrefix("•").trim()
                if (item.isEmpty()) continue
                when (section) {
                    "memory" -> facts.add(item)
                    "routines" -> {
                        val i = item.indexOf(':')
                        if (i > 0) routines[item.substring(0, i).trim()] = item.substring(i + 1).trim()
                    }
                }
            }
        }
        var added = 0
        var known = 0
        for (f in facts) {
            if (f.isBlank()) continue
            if (Memory.add(ctx, f).startsWith("Remembered")) added++ else known++
        }
        var rAdded = 0
        for ((n, s) in routines) if (Routines.put(ctx, n, s).startsWith("Saved")) rAdded++
        if (added == 0 && known == 0 && rAdded == 0) return "I didn't find any memories or routines in that file."
        return "Added $added memories ($known were already there) and $rAdded routines."
    }

    fun import(ctx: Context, text: String): String {
        val o = JSONObject(text)
        val prefs = ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE)
        val ed = prefs.edit()
        o.optJSONObject("prefs")?.let { p ->
            for (k in p.keys()) {
                when (val v = p.get(k)) {
                    is String -> ed.putString(k, v)
                    is Boolean -> ed.putBoolean(k, v)
                }
            }
        }
        ed.apply()
        o.optJSONArray("memory")?.let { a -> Memory.replaceAll(ctx, (0 until a.length()).map { a.getString(it) }) }
        o.optJSONObject("routines")?.let { Routines.import(ctx, it) }
        o.optJSONObject("devices")?.let { Devices.import(ctx, it) }
        return "Restored your settings, memory, routines and devices."
    }
}
