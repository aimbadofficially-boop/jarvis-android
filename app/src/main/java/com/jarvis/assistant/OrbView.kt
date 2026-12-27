package com.jarvis.assistant

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sin

/** A glowing arc-reactor style orb that pulses while Jarvis listens, thinks and speaks. */
class OrbView(ctx: Context) : View(ctx) {
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val core = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xFF25D0FF.toInt()
    }
    private val oval = RectF()

    override fun onDraw(c: Canvas) {
        val t = (System.currentTimeMillis() % 100000L) / 1000f
        val cx = width / 2f
        val cy = height / 2f
        val base = min(width, height) * 0.24f
        val state = JarvisState.value
        val amp = when (state) {
            "listening" -> 0.10f * (0.5f + 0.5f * sin(t * 5f))
            "speaking" -> 0.16f * abs(sin(t * 9f) * sin(t * 3.1f))
            "thinking" -> 0.03f
            else -> 0.04f * (0.5f + 0.5f * sin(t * 1.5f))
        }
        val r = base * (1f + amp)
        val red = JarvisState.red()
        ring.color = if (red) 0xFFFF2A2A.toInt() else 0xFF25D0FF.toInt()
        glow.shader = RadialGradient(cx, cy, r * 2.4f, if (red) intArrayOf(0x77FF2A2A, 0x00FF2A2A) else intArrayOf(0x7725D0FF, 0x0025D0FF), null, Shader.TileMode.CLAMP)
        c.drawCircle(cx, cy, r * 2.4f, glow)
        core.shader = RadialGradient(
            cx, cy, r, if (red) intArrayOf(0xFFFFE6E6.toInt(), 0xFFFF2A2A.toInt(), 0xFF700000.toInt()) else intArrayOf(0xFFE6FBFF.toInt(), 0xFF25D0FF.toInt(), 0xFF0A5C80.toInt()),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP
        )
        c.drawCircle(cx, cy, r, core)

        ring.strokeWidth = base * 0.05f
        ring.alpha = 150
        c.drawCircle(cx, cy, base * 1.45f, ring)
        ring.alpha = 70
        c.drawCircle(cx, cy, base * 1.8f, ring)

        if (state == "thinking") {
            ring.alpha = 230
            ring.strokeWidth = base * 0.09f
            val rr = base * 1.45f
            oval.set(cx - rr, cy - rr, cx + rr, cy + rr)
            for (k in 0 until 3) c.drawArc(oval, t * 200f + k * 120f, 55f, false, ring)
        } else if (state == "listening") {
            val phase = (t * 1.2f) % 1f
            ring.alpha = (180 * (1f - phase)).toInt()
            ring.strokeWidth = base * 0.04f
            c.drawCircle(cx, cy, base * (1.4f + phase * 1.2f), ring)
        }
        postInvalidateOnAnimation()
    }
}
