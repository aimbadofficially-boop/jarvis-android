package com.jarvis.assistant

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** A simple spending log: "I spent 200 on food". Stored only on the phone. Amounts are plain numbers in your own currency. */
object Spending {
    private fun file(ctx: Context) = File(ctx.applicationContext.filesDir, "spending.json")

    private fun load(ctx: Context): JSONArray = try { JSONArray(file(ctx).readText()) } catch (e: Exception) { JSONArray() }

    private fun num(a: Double) = if (a % 1.0 == 0.0) a.toLong().toString() else "%.2f".format(a)

    @Synchronized
    fun add(ctx: Context, amount: Double, category: String, note: String): String {
        if (amount <= 0) return "How much was it?"
        val cat = category.trim().lowercase().ifEmpty { "other" }.take(30)
        val a = load(ctx)
        a.put(JSONObject().put("t", System.currentTimeMillis()).put("amt", amount).put("cat", cat).put("note", note.trim().take(80)))
        try { file(ctx).writeText(a.toString()) } catch (e: Exception) { return "I couldn't save that." }
        return "Logged ${num(amount)} on $cat. Today's total is ${num(total(ctx, "today", ""))}."
    }

    private fun startOf(period: String): Long {
        val c = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }
        when (period) {
            "week" -> c.add(Calendar.DAY_OF_YEAR, -6)
            "month" -> c.set(Calendar.DAY_OF_MONTH, 1)
            "all" -> return 0L
        }
        return c.timeInMillis
    }

    private fun items(ctx: Context, period: String, category: String): List<JSONObject> {
        val from = startOf(period)
        val a = load(ctx)
        val q = category.trim().lowercase()
        return (0 until a.length()).map { a.getJSONObject(it) }
            .filter { it.getLong("t") >= from && (q.isEmpty() || it.getString("cat").contains(q)) }
    }

    fun total(ctx: Context, period: String, category: String) = items(ctx, period, category).sumOf { it.getDouble("amt") }

    @Synchronized
    fun summary(ctx: Context, period: String, category: String): String {
        val p = if (period in listOf("today", "week", "month", "all")) period else "today"
        val l = items(ctx, p, category)
        val label = when (p) { "today" -> "today"; "week" -> "in the last 7 days"; "month" -> "this month"; else -> "in total" }
        if (l.isEmpty()) return "Nothing logged $label" + (if (category.isNotBlank()) " for $category." else ".")
        val by = l.groupBy { it.getString("cat") }.mapValues { e -> e.value.sumOf { it.getDouble("amt") } }
            .entries.sortedByDescending { it.value }
        return "Spent ${num(l.sumOf { it.getDouble("amt") })} $label (${l.size} entries). " + by.take(6).joinToString(", ") { "${it.key} ${num(it.value)}" }
    }

    /** One line for the evening summary, or an empty string. */
    fun today(ctx: Context): String = if (items(ctx, "today", "").isEmpty()) "" else summary(ctx, "today", "")

    @Synchronized
    fun readable(ctx: Context): String {
        val a = load(ctx)
        if (a.length() == 0) return "(nothing logged yet)\n"
        val fmt = SimpleDateFormat("d MMM yyyy HH:mm", Locale.getDefault())
        return (0 until a.length()).map { a.getJSONObject(it) }.joinToString("") {
            "- ${fmt.format(Date(it.getLong("t")))}: ${num(it.getDouble("amt"))} on ${it.getString("cat")}" +
                (if (it.optString("note").isNotBlank()) " (${it.getString("note")})" else "") + "\n"
        }
    }
}
