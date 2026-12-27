package com.jarvis.assistant

import android.content.Context
import android.content.SharedPreferences

/** Speech-to-text engine: Fish Audio. */
object Stt {
    fun available(p: SharedPreferences) = !p.getString("fish", "").isNullOrBlank()

    fun transcribe(ctx: Context, wav: ByteArray): String {
        val p = ctx.getSharedPreferences("jarvis", Context.MODE_PRIVATE)
        return FishAudio.transcribe(p.getString("fish", "").orEmpty(), wav)
    }
}
