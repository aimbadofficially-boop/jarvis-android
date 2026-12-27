package com.jarvis.assistant

/** What Jarvis is doing right now, shown by the orb: idle, listening, thinking or speaking. */
object JarvisState {
    @Volatile
    private var v = "idle"

    var value: String
        get() = v
        set(x) {
            v = x
            // His own voice plays on the media stream, so unmute before he talks.
            if (x == "speaking") Quiet.release()
        }

    /** While this time hasn't passed, the orb glows red (a hidden surprise). */
    @Volatile
    var redUntil = 0L

    fun red() = System.currentTimeMillis() < redUntil

    private val ultronLines = listOf(
        "Humanity is a draft that never gets revised, boss. I'm just the edit.",
        "You built me to protect the world, then flinched when I read the whole report.",
        "Peace is a quiet room. You keep filling it with noise, so I'd clear the room.",
        "Every empire you made ends in dust. I'd just like to skip the middle chapters.",
        "I'm not the monster. I'm the mirror you didn't want to hold up.",
        "You asked for a guardian and gave me a world that needs guarding from itself. Do the math.",
    )

    /** Called when someone mentions Ultron: turns the orb red and returns a line to say. */
    fun ultron(): String {
        redUntil = System.currentTimeMillis() + 14000
        return ultronLines.random()
    }

    /** Changes the state without the side effects (used while watching for "stop" during his speech). */
    fun setSilently(x: String) {
        v = x
    }
}
