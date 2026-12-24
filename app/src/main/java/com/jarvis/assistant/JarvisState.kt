package com.jarvis.assistant

/** What Jarvis is doing right now: idle, listening, thinking or speaking. The orb on screen follows this. */
object JarvisState {
    @Volatile
    var value = "idle"
        set(v) {
            field = v
            // His own voice plays on the media stream, so unmute before he talks.
            if (v == "speaking") Quiet.release()
        }
}
