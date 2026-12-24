package com.jarvis.assistant

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * An original, stylized holographic face drawn in code (not a real person's likeness).
 * The eyes brighten while listening, rings spin while thinking, and the mouth moves while speaking.
 */
class FaceView(ctx: Context) : View(ctx) {
    private val cyan = 0xFF25D0FF.toInt()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; color = cyan }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = cyan }
    private val head = Path()
    private val tmp = Path()
    private val oval = RectF()

    private fun headPath(cx: Float, cy: Float, f: Float) {
        head.reset()
        head.moveTo(cx, cy - f)
        head.cubicTo(cx + 0.78f * f, cy - f, cx + 0.74f * f, cy - 0.1f * f, cx + 0.62f * f, cy + 0.25f * f)
        head.cubicTo(cx + 0.52f * f, cy + 0.72f * f, cx + 0.26f * f, cy + f, cx, cy + f)
        head.cubicTo(cx - 0.26f * f, cy + f, cx - 0.52f * f, cy + 0.72f * f, cx - 0.62f * f, cy + 0.25f * f)
        head.cubicTo(cx - 0.74f * f, cy - 0.1f * f, cx - 0.78f * f, cy - f, cx, cy - f)
        head.close()
    }

    override fun onDraw(c: Canvas) {
        val t = (System.currentTimeMillis() % 100000L) / 1000f
        val state = JarvisState.value
        val w = width.toFloat()
        val h = height.toFloat()
        val d = resources.displayMetrics.density
        val f = min(h * 0.40f, w * 0.34f)
        val cx = w / 2f + sin(t * 0.6f) * d * 2f
        val cy = h * 0.47f
        val energy = when (state) {
            "listening" -> 1f
            "speaking" -> 0.95f
            "thinking" -> 0.8f
            else -> 0.6f
        }
        val a = { v: Int -> (v * energy).toInt().coerceIn(0, 255) }

        // aura
        glow.shader = RadialGradient(cx, cy, f * 1.9f, intArrayOf(0x5525D0FF, 0x0025D0FF), null, Shader.TileMode.CLAMP)
        c.drawCircle(cx, cy, f * 1.9f, glow)

        // neck and shoulders
        line.strokeWidth = d * 1.2f
        line.alpha = a(120)
        c.drawLine(cx - 0.24f * f, cy + 0.93f * f, cx - 0.28f * f, h, line)
        c.drawLine(cx + 0.24f * f, cy + 0.93f * f, cx + 0.28f * f, h, line)
        tmp.reset()
        tmp.moveTo(cx - 0.28f * f, cy + 1.2f * f)
        tmp.cubicTo(cx - 0.9f * f, cy + 1.3f * f, cx - 1.3f * f, cy + 1.5f * f, cx - 1.5f * f, h)
        tmp.moveTo(cx + 0.28f * f, cy + 1.2f * f)
        tmp.cubicTo(cx + 0.9f * f, cy + 1.3f * f, cx + 1.3f * f, cy + 1.5f * f, cx + 1.5f * f, h)
        c.drawPath(tmp, line)

        headPath(cx, cy, f)
        // translucent body
        fill.shader = LinearGradient(0f, cy - f, 0f, cy + f, intArrayOf(0x4425D0FF, 0x1A0A5C80), null, Shader.TileMode.CLAMP)
        c.drawPath(head, fill)

        // scan lines and contour lines, clipped to the head
        c.save()
        c.clipPath(head)
        line.strokeWidth = d * 0.8f
        val step = d * 5f
        var y = cy - f + ((t * 14f * d) % step)
        while (y < cy + f) {
            line.alpha = a(34)
            c.drawLine(cx - f, y, cx + f, y, line)
            y += step
        }
        line.alpha = a(55)
        for (k in -2..2) {
            tmp.reset()
            val x = cx + k * 0.3f * f
            tmp.moveTo(cx + k * 0.08f * f, cy - f)
            tmp.quadTo(x + k * 0.16f * f, cy, cx + k * 0.1f * f, cy + f)
            c.drawPath(tmp, line)
        }
        // cheek and brow contours
        oval.set(cx - 0.55f * f, cy - 0.36f * f, cx + 0.55f * f, cy + 0.5f * f)
        c.drawOval(oval, line)
        // bright sweep
        val sweep = cy - f + ((t * 0.45f) % 1f) * 2f * f
        glow.shader = LinearGradient(0f, sweep - f * 0.18f, 0f, sweep + f * 0.18f, intArrayOf(0x0025D0FF, 0x6625D0FF, 0x0025D0FF), null, Shader.TileMode.CLAMP)
        c.drawRect(cx - f, sweep - f * 0.18f, cx + f, sweep + f * 0.18f, glow)
        c.restore()

        // head outline
        line.strokeWidth = d * 2f
        line.alpha = a(230)
        c.drawPath(head, line)

        // eyes
        val blinkPhase = (t % 4.2f)
        val blink = if (blinkPhase < 0.14f) abs(blinkPhase - 0.07f) / 0.07f else 1f
        val eyeY = cy - 0.15f * f
        val look = sin(t * 0.7f) * 0.012f * f
        for (side in intArrayOf(-1, 1)) {
            val ex = cx + side * 0.29f * f + look
            val ew = 0.17f * f
            val eh = 0.045f * f * blink + d * 0.6f
            line.strokeWidth = d * 1.6f
            line.alpha = a(230)
            tmp.reset()
            tmp.moveTo(ex - ew, eyeY)
            tmp.quadTo(ex, eyeY - eh * 2.2f, ex + ew, eyeY)
            tmp.quadTo(ex, eyeY + eh * 1.6f, ex - ew, eyeY)
            c.drawPath(tmp, line)
            val pr = 0.05f * f * (if (state == "listening") 1.15f else 1f)
            glow.shader = RadialGradient(ex, eyeY, pr * 3f, intArrayOf(0xAA9FEFFF.toInt(), 0x0025D0FF), null, Shader.TileMode.CLAMP)
            c.drawCircle(ex, eyeY, pr * 3f, glow)
            dot.alpha = 255
            dot.color = 0xFFE6FBFF.toInt()
            c.drawCircle(ex, eyeY, pr * blink.coerceAtLeast(0.2f), dot)
            // brow
            line.alpha = a(170)
            line.strokeWidth = d * 2.2f
            tmp.reset()
            tmp.moveTo(ex - ew * 1.15f, eyeY - 0.12f * f)
            tmp.quadTo(ex, eyeY - 0.19f * f, ex + ew * 1.15f, eyeY - 0.1f * f - side * 0.0f)
            c.drawPath(tmp, line)
        }

        // nose
        line.strokeWidth = d * 1.2f
        line.alpha = a(140)
        tmp.reset()
        tmp.moveTo(cx, cy - 0.12f * f)
        tmp.lineTo(cx - 0.04f * f, cy + 0.2f * f)
        tmp.quadTo(cx, cy + 0.27f * f, cx + 0.09f * f, cy + 0.2f * f)
        c.drawPath(tmp, line)

        // mouth
        val open = when (state) {
            "speaking" -> abs(sin(t * 9f) * sin(t * 3.7f + 1f)) * 0.075f * f
            "listening" -> 0.006f * f
            else -> 0.003f * f
        }
        val my = cy + 0.5f * f
        val mw = 0.2f * f
        line.strokeWidth = d * 1.8f
        line.alpha = a(220)
        tmp.reset()
        tmp.moveTo(cx - mw, my)
        tmp.quadTo(cx, my - 0.03f * f, cx + mw, my)
        tmp.quadTo(cx, my + open * 2f + 0.025f * f, cx - mw, my)
        fill.shader = null
        fill.color = 0x9906283A.toInt()
        c.drawPath(tmp, fill)
        c.drawPath(tmp, line)

        // thinking rings, listening pulse
        if (state == "thinking") {
            line.strokeWidth = d * 2.4f
            line.alpha = 220
            val rr = f * 1.28f
            oval.set(cx - rr, cy - rr, cx + rr, cy + rr)
            for (k in 0 until 3) c.drawArc(oval, t * 160f + k * 120f, 50f, false, line)
        } else if (state == "listening") {
            val ph = (t * 1.1f) % 1f
            line.strokeWidth = d * 1.4f
            line.alpha = (170 * (1f - ph)).toInt()
            c.drawCircle(cx, cy, f * (1.1f + ph * 0.7f), line)
        }

        // drifting particles
        for (k in 0 until 16) {
            val px = cx + sin(t * 0.5f + k * 1.9f) * f * (0.9f + (k % 5) * 0.15f)
            val py = cy + sin(t * 0.35f + k * 2.7f) * f * 1.05f
            dot.color = cyan
            dot.alpha = a((60 + 90 * abs(sin(t + k))).toInt())
            c.drawCircle(px, py, d * (0.8f + (k % 3) * 0.5f), dot)
        }
        postInvalidateOnAnimation()
    }
}
