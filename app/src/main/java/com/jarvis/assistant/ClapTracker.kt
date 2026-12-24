package com.jarvis.assistant

/** Spots a double clap from a stream of "loud or not" readings. A clap is a short loud burst; two within about a second count. */
class ClapTracker {
    private var inEvent = false
    private var start = 0L
    private var first = 0L

    /** Feed one reading. Returns true when the second clap has just ended. */
    fun feed(loud: Boolean, now: Long): Boolean {
        var hit = false
        if (loud && !inEvent) {
            inEvent = true
            start = now
        } else if (!loud && inEvent) {
            inEvent = false
            if (now - start <= 260) {
                if (first != 0L && start - first in 150L..950L) {
                    hit = true
                    first = 0L
                } else {
                    first = start
                }
            }
        }
        if (first != 0L && !inEvent && now - first > 1100) first = 0L
        return hit
    }

    fun reset() {
        inEvent = false
        first = 0L
    }
}

/** Double-clap detection from the speech recognizer's sound level (in dB), for use while it is also listening for words. */
class LevelClapDetector {
    private val tracker = ClapTracker()
    private var baseline = 0f
    private var started = false

    /** [speaking] is true once the recognizer thinks it hears words; claps are ignored then. */
    fun onLevel(db: Float, speaking: Boolean, now: Long): Boolean {
        if (!started) {
            baseline = db
            started = true
        }
        val loud = !speaking && db > baseline + 5.5f && db > 3f
        if (!loud) baseline = baseline * 0.97f + db * 0.03f
        return tracker.feed(loud, now)
    }
}
