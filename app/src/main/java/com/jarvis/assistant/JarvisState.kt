package com.jarvis.assistant

/** What Jarvis is doing right now: idle, listening, thinking or speaking. The orb on screen follows this. */
object JarvisState {
    @Volatile
    var value = "idle"
}
