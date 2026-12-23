package com.jarvis.assistant

import android.content.SharedPreferences
import java.security.MessageDigest
import java.util.UUID

/** An optional spoken or typed passcode that must be given before risky actions (calls, texts, deletes, etc). */
object Passcode {
    private var failures = 0
    private var lockedUntil = 0L

    private val NUMBERS = mapOf(
        "zero" to "0", "one" to "1", "two" to "2", "three" to "3", "four" to "4",
        "five" to "5", "six" to "6", "seven" to "7", "eight" to "8", "nine" to "9",
    )

    /** Lower-case letters and digits only, with spoken digits turned into numbers. */
    private fun norm(s: String): String =
        s.lowercase().split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }.joinToString("") { NUMBERS[it] ?: it }

    private fun hash(salt: String, code: String): String =
        MessageDigest.getInstance("SHA-256").digest((salt + norm(code)).toByteArray())
            .joinToString("") { "%02x".format(it) }

    fun isSet(p: SharedPreferences) = p.getString("pass_hash", "").orEmpty().isNotEmpty()

    fun set(p: SharedPreferences, code: String) {
        if (norm(code).isEmpty()) return
        val salt = UUID.randomUUID().toString()
        p.edit().putString("pass_salt", salt).putString("pass_hash", hash(salt, code)).apply()
        failures = 0
        lockedUntil = 0L
    }

    fun clear(p: SharedPreferences) {
        p.edit().remove("pass_salt").remove("pass_hash").apply()
    }

    /** Seconds left in a lockout after too many wrong tries, or 0. */
    fun lockedFor(): Long = maxOf(0L, (lockedUntil - System.currentTimeMillis()) / 1000)

    fun verify(p: SharedPreferences, input: String): Boolean {
        if (lockedFor() > 0) return false
        val ok = hash(p.getString("pass_salt", "").orEmpty(), input) == p.getString("pass_hash", "")
        if (ok) {
            failures = 0
        } else {
            failures++
            if (failures >= 3) {
                lockedUntil = System.currentTimeMillis() + 5 * 60 * 1000L
                failures = 0
            }
        }
        return ok
    }
}
