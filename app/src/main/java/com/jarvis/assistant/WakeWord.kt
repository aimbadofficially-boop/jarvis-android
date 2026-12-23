package com.jarvis.assistant

/** Picks out what was said to Jarvis, ignoring speech that doesn't include his name. */
object WakeWord {
    private val NAME = Regex("\\b(jarvis|jarvas|jervis|jarvus|jarvice|jarves|jarviz|javis|garvis)\\b", RegexOption.IGNORE_CASE)
    private val GREETING = Regex("^(hey|hi|hello|ok|okay|yo)$", RegexOption.IGNORE_CASE)
    private const val PUNCTUATION = " ,.!?"

    /** Null if no guess names Jarvis, "" if only the name was said, otherwise the request. */
    fun command(guesses: List<String>): String? {
        for (g in guesses) {
            val hit = NAME.find(g) ?: continue
            val after = g.substring(hit.range.last + 1).trim { it in PUNCTUATION }
            if (after.isNotEmpty()) return after
            val before = g.substring(0, hit.range.first).trim { it in PUNCTUATION }
            return if (GREETING.matches(before)) "" else before
        }
        return null
    }
}
