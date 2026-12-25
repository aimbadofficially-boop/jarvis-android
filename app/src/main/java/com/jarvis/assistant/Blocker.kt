package com.jarvis.assistant

import android.content.Context
import android.content.Intent
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Blocks apps and websites. The Screen control (accessibility) service watches which app or web address is on screen
 * and sends you home when it is blocked. A rule can last forever, for a set time, only on a daily schedule, or allow
 * a number of minutes a day. Loosening a rule needs the passcode and any waiting time, and a "lock in" rule can't be
 * loosened until its timer ends. Nothing on a phone is unbreakable: you can still switch Screen control off.
 */
object Blocker {
    val BROWSERS = setOf(
        "com.android.chrome", "com.chrome.beta", "org.mozilla.firefox", "org.mozilla.fenix", "com.sec.android.app.sbrowser",
        "com.brave.browser", "com.microsoft.emmx", "com.opera.browser", "com.opera.mini.native", "com.duckduckgo.mobile.android",
        "com.google.android.apps.chrome", "com.vivaldi.browser", "com.kiwibrowser.browser",
    )
    private val NEVER = setOf("com.android.systemui", "com.android.settings", "com.android.phone", "com.android.dialer", "com.google.android.dialer", "com.jarvis.assistant")

    class Rule(
        val id: String, val kind: String, val label: String, val key: String,
        var until: Long, var limitMin: Int, var from: String, var to: String, var lockUntil: Long,
    )

    private val lock = Any()
    private var rules = mutableListOf<Rule>()
    private var usageDay = ""
    private val usage = HashMap<String, Int>()
    private var delayMin = 0
    private val pendingUnblock = HashMap<String, Long>()
    private var loaded = false
    private var lastSave = 0L

    private fun file(ctx: Context) = File(ctx.applicationContext.filesDir, "blocker.json")
    private fun today() = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    private fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        try {
            val f = file(ctx)
            if (!f.exists()) return
            val o = JSONObject(f.readText())
            val a = o.optJSONArray("rules") ?: JSONArray()
            for (n in 0 until a.length()) {
                val r = a.getJSONObject(n)
                rules.add(Rule(r.getString("id"), r.getString("kind"), r.getString("label"), r.getString("key"),
                    r.optLong("until"), r.optInt("limit"), r.optString("from"), r.optString("to"), r.optLong("lock")))
            }
            delayMin = o.optInt("delay")
            usageDay = o.optString("day")
            o.optJSONObject("usage")?.let { u -> u.keys().forEach { k -> usage[k] = u.getInt(k) } }
            o.optJSONObject("pending")?.let { u -> u.keys().forEach { k -> pendingUnblock[k] = u.getLong(k) } }
        } catch (e: Exception) {
            // start fresh if the file is damaged
        }
    }

    private fun save(ctx: Context) {
        val a = JSONArray()
        rules.forEach {
            a.put(JSONObject().put("id", it.id).put("kind", it.kind).put("label", it.label).put("key", it.key)
                .put("until", it.until).put("limit", it.limitMin).put("from", it.from).put("to", it.to).put("lock", it.lockUntil))
        }
        val o = JSONObject().put("rules", a).put("delay", delayMin).put("day", usageDay)
            .put("usage", JSONObject(usage as Map<*, *>)).put("pending", JSONObject(pendingUnblock as Map<*, *>))
        try { file(ctx).writeText(o.toString()) } catch (e: Exception) {}
        lastSave = System.currentTimeMillis()
    }

    private fun rollDay() {
        val t = today()
        if (usageDay != t) { usageDay = t; usage.clear() }
    }

    private fun clean(ctx: Context) {
        val now = System.currentTimeMillis()
        var changed = false
        val iter = rules.iterator()
        while (iter.hasNext()) {
            val r = iter.next()
            if (r.until in 1 until now) { iter.remove(); changed = true }
        }
        val done = pendingUnblock.filter { it.value <= now }.keys.toList()
        for (id in done) {
            pendingUnblock.remove(id)
            if (rules.removeAll { r -> r.id == id }) changed = true
        }
        if (changed) save(ctx)
    }

    private fun inSchedule(r: Rule): Boolean {
        if (r.from.isBlank() || r.to.isBlank()) return true
        fun mins(s: String): Int? = Regex("^(\\d{1,2}):(\\d{2})$").find(s.trim())?.let { it.groupValues[1].toInt() * 60 + it.groupValues[2].toInt() }
        val f = mins(r.from) ?: return true
        val t = mins(r.to) ?: return true
        val c = Calendar.getInstance()
        val now = c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE)
        return if (f <= t) now in f until t else now >= f || now < t
    }

    private fun blockedNow(r: Rule): Boolean {
        if (!inSchedule(r)) return false
        return r.limitMin <= 0 || (usage[r.id] ?: 0) >= r.limitMin * 60
    }

    private fun why(r: Rule): String {
        val whenText = when {
            r.limitMin > 0 -> "you've used your ${r.limitMin} minutes for today"
            r.until > 0 -> "blocked until " + SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(r.until))
            else -> "blocked"
        }
        return "${r.label}: $whenText. (Jarvis)"
    }

    /** A message to show if this app may not be used right now, otherwise null. */
    fun blockReason(ctx: Context, pkg: String): String? = synchronized(lock) {
        if (pkg in NEVER) return null
        load(ctx); clean(ctx); rollDay()
        rules.firstOrNull { it.kind == "app" && it.key == pkg && blockedNow(it) }?.let { why(it) }
    }

    fun hasSites(ctx: Context): Boolean = synchronized(lock) { load(ctx); rules.any { it.kind == "site" } }

    fun isTracked(ctx: Context, pkg: String): Boolean = synchronized(lock) { load(ctx); rules.any { it.kind == "app" && it.key == pkg } }

    /** A message if this text from a browser's address bar is a blocked site, otherwise null. */
    fun siteReason(ctx: Context, address: String): String? = synchronized(lock) {
        load(ctx); clean(ctx); rollDay()
        val a = address.lowercase()
        rules.firstOrNull { it.kind == "site" && a.contains(it.key) && blockedNow(it) }?.let { why(it) }
    }

    /** Adds time used in a tracked app (called every few seconds while it is on screen). */
    fun tick(ctx: Context, pkg: String, secs: Int) = synchronized(lock) {
        load(ctx); rollDay()
        var any = false
        for (r in rules) if (r.kind == "app" && r.key == pkg && r.limitMin > 0) {
            usage[r.id] = (usage[r.id] ?: 0) + secs
            any = true
        }
        if (any && System.currentTimeMillis() - lastSave > 30_000) save(ctx)
    }

    /** Adds time spent on a limited website. */
    fun tickSite(ctx: Context, address: String, secs: Int) = synchronized(lock) {
        load(ctx); rollDay()
        val a = address.lowercase()
        for (r in rules) if (r.kind == "site" && r.limitMin > 0 && a.contains(r.key)) usage[r.id] = (usage[r.id] ?: 0) + secs
    }

    fun resolveApp(ctx: Context, name: String): Pair<String, String>? {
        val pm = ctx.packageManager
        val q = name.trim().lowercase()
        if (q.isEmpty()) return null
        return pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it.loadLabel(pm).toString() to it.activityInfo.packageName }
            .filter { it.first.lowercase().contains(q) || q.contains(it.first.lowercase()) }
            .minByOrNull { it.first.length }
    }

    private fun siteKey(s: String) = s.trim().lowercase().removePrefix("https://").removePrefix("http://").removePrefix("www.").substringBefore('/')

    /** True when changing or removing this thing would loosen an existing rule (so it needs the passcode). */
    fun exists(ctx: Context, kind: String, name: String): Boolean = synchronized(lock) {
        load(ctx); find(ctx, kind, name) != null
    }

    private fun find(ctx: Context, kind: String, name: String): Rule? {
        val q = name.trim().lowercase()
        val k = siteKey(name)
        return rules.firstOrNull { r ->
            (kind.isEmpty() || r.kind == kind) && (r.label.lowercase().contains(q) || q.contains(r.label.lowercase()) || r.key == k || r.key == q)
        }
    }

    fun add(ctx: Context, kind: String, name: String, minutes: Int, limit: Int, from: String, to: String, lockIn: Boolean): String = synchronized(lock) {
        load(ctx); clean(ctx)
        val label: String
        val key: String
        if (kind == "app") {
            val app = resolveApp(ctx, name) ?: return "I couldn't find an app called \"$name\" on this phone."
            if (app.second in NEVER) return "I won't block ${app.first}; the phone needs it."
            label = app.first; key = app.second
        } else {
            key = siteKey(name)
            if (!key.contains('.')) return "Give me a full website address, like tiktok.com."
            label = key
        }
        val now = System.currentTimeMillis()
        val until = if (minutes > 0) now + minutes * 60_000L else 0L
        if (lockIn && until == 0L) return "A lock-in needs a time limit, for example for 2 hours."
        rules.removeAll { it.id == "$kind:$key" }
        rules.add(Rule("$kind:$key", kind, label, key, until, limit.coerceAtLeast(0), from.trim(), to.trim(), if (lockIn) until else 0L))
        save(ctx)
        val parts = mutableListOf<String>()
        parts.add(if (limit > 0) "allowed $limit minutes a day" else "blocked")
        if (minutes > 0) parts.add("for ${minutes} minutes")
        if (from.isNotBlank() && to.isNotBlank()) parts.add("from $from to $to each day")
        if (lockIn) parts.add("locked in, so it can't be undone until the time is up")
        "$label is ${parts.joinToString(", ")}."
    }

    /** Why this can't be loosened right now, or null if it can. */
    fun lockedMessage(ctx: Context, kind: String, name: String): String? = synchronized(lock) {
        load(ctx)
        val r = find(ctx, kind, name) ?: return null
        if (r.lockUntil > System.currentTimeMillis())
            return "${r.label} is locked in until " + SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(r.lockUntil)) + ". I can't undo it before then."
        null
    }

    fun unblockDelay(ctx: Context): Int = synchronized(lock) { load(ctx); delayMin }

    /** Removes a rule, or starts the waiting time first if one is set. Call only after the user passed the checks. */
    fun remove(ctx: Context, kind: String, name: String): String = synchronized(lock) {
        load(ctx); clean(ctx)
        val r = find(ctx, kind, name) ?: return "Nothing like that is blocked."
        if (r.lockUntil > System.currentTimeMillis()) return lockedMessage(ctx, kind, name).orEmpty()
        if (delayMin > 0) {
            pendingUnblock[r.id] = System.currentTimeMillis() + delayMin * 60_000L
            save(ctx)
            return "Okay. ${r.label} will be unblocked in $delayMin minutes. It stays blocked until then."
        }
        rules.remove(r)
        save(ctx)
        "${r.label} is unblocked."
    }

    fun setDelay(ctx: Context, minutes: Int): String = synchronized(lock) {
        load(ctx)
        delayMin = minutes.coerceIn(0, 120)
        save(ctx)
        if (delayMin == 0) "Unblocking now happens right away (after your confirmation)." else "Unblocking something now waits $delayMin minutes first."
    }

    fun currentDelay(ctx: Context): Int = unblockDelay(ctx)

    fun describe(ctx: Context): String = synchronized(lock) {
        load(ctx); clean(ctx); rollDay()
        if (rules.isEmpty()) return "Nothing is blocked."
        rules.joinToString("\n") { r ->
            val bits = mutableListOf<String>()
            bits.add(if (r.limitMin > 0) "${r.limitMin} min a day, used ${(usage[r.id] ?: 0) / 60}" else "blocked")
            if (r.until > 0) bits.add("until " + SimpleDateFormat("d MMM h:mm a", Locale.getDefault()).format(Date(r.until)))
            if (r.from.isNotBlank() && r.to.isNotBlank()) bits.add("${r.from}-${r.to}")
            if (r.lockUntil > System.currentTimeMillis()) bits.add("locked in")
            if (pendingUnblock.containsKey(r.id)) bits.add("being unblocked soon")
            "• ${r.label} (${r.kind}): " + bits.joinToString(", ")
        } + "\nUnblock waiting time: $delayMin min."
    }

    /** Minutes used today for tracked things, for the evening summary. */
    fun usageToday(ctx: Context): String = synchronized(lock) {
        load(ctx); rollDay()
        val l = rules.filter { (usage[it.id] ?: 0) >= 60 }.map { "${it.label} ${(usage[it.id] ?: 0) / 60} min" }
        l.joinToString(", ")
    }
}
