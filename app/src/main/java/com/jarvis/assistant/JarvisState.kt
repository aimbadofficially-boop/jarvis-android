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

    /** Changes the state without the side effects (used while watching for "stop" during his speech). */
    fun setSilently(x: String) {
        v = x
    }
}
