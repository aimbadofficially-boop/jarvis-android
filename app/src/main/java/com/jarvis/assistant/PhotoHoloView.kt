package com.jarvis.assistant

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.view.MotionEvent
import android.view.View
import java.io.File
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Turns a picture the user chose into a turning blue hologram made of glowing points.
 * Depth is a generic head-shaped relief plus the picture's brightness. It is an approximation, not a scan.
 * Drag it to turn it; it eases back on its own.
 */
class PhotoHoloView(ctx: Context) : View(ctx) {
    companion object {
        const val FILE = "avatar.jpg"
        const val COLS = 86
        const val ROWS = 108

        fun file(ctx: Context) = File(ctx.filesDir, FILE)

        /** Reads the chosen picture, straightens it, shrinks it and saves it for the avatar. */
        fun save(ctx: Context, uri: android.net.Uri): Boolean = try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            var sample = 1
            while (max(bounds.outWidth, bounds.outHeight) / sample > 1200) sample *= 2
            val raw = ctx.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
            }!!
            val deg = try {
                ctx.contentResolver.openInputStream(uri)?.use {
                    when (android.media.ExifInterface(it).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1)) {
                        6 -> 90f
                        3 -> 180f
                        8 -> 270f
                        else -> 0f
                    }
                } ?: 0f
            } catch (e: Exception) { 0f }
            val m = android.graphics.Matrix().apply { postRotate(deg) }
            val bmp = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, m, true)
            file(ctx).outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }
            true
        } catch (e: Exception) {
            false
        }
    }

    private val lum = FloatArray(COLS * ROWS)
    private val px = FloatArray(COLS * ROWS)
    private val py = FloatArray(COLS * ROWS)
    private val pz = FloatArray(COLS * ROWS)
    private val edge = FloatArray(COLS * ROWS)
    private var ready = false

    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0xFF25D0FF.toInt() }
    private val oval = RectF()

    private var dragYaw = 0f
    private var dragPitch = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var dragging = false

    private val buckets = Array(5) { FloatArray(COLS * ROWS * 2) }
    private val counts = IntArray(5)

    init {
        load()
    }

    fun load() {
        ready = false
        val f = file(context)
        if (!f.exists()) return
        val src = BitmapFactory.decodeFile(f.absolutePath) ?: return
        // Crop to a portrait box around the middle, then sample a grid.
        val targetRatio = COLS.toFloat() / ROWS
        var cw = src.width
        var ch = (cw / targetRatio).toInt()
        if (ch > src.height) { ch = src.height; cw = (ch * targetRatio).toInt() }
        val x0 = (src.width - cw) / 2
        val y0 = max(0, ((src.height - ch) * 0.3f).toInt())
        val small = Bitmap.createScaledBitmap(Bitmap.createBitmap(src, x0, y0, cw, ch), COLS, ROWS, true)
        for (r in 0 until ROWS) for (c in 0 until COLS) {
            val i = r * COLS + c
            val p = small.getPixel(c, r)
            val l = (0.299f * ((p shr 16) and 255) + 0.587f * ((p shr 8) and 255) + 0.114f * (p and 255)) / 255f
            lum[i] = l
            val x = (c / (COLS - 1f)) * 2f - 1f
            val y = (r / (ROWS - 1f)) * 2f - 1f
            val e = x * x * 0.95f + y * y * 0.82f
            px[i] = x
            py[i] = y
            pz[i] = sqrt(max(0f, 1f - e * 0.85f)) * 0.55f + l * 0.14f
            edge[i] = (1.12f - e).coerceIn(0f, 1f)
        }
        ready = true
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> { dragging = true; lastX = ev.x; lastY = ev.y; parent?.requestDisallowInterceptTouchEvent(true) }
            MotionEvent.ACTION_MOVE -> {
                dragYaw = (dragYaw + (ev.x - lastX) / width * 3f).coerceIn(-0.9f, 0.9f)
                dragPitch = (dragPitch + (ev.y - lastY) / height * 2f).coerceIn(-0.4f, 0.4f)
                lastX = ev.x; lastY = ev.y
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> dragging = false
        }
        return true
    }

    override fun onDraw(c: Canvas) {
        val t = (System.currentTimeMillis() % 100000L) / 1000f
        val state = JarvisState.value
        if (!dragging) { dragYaw *= 0.94f; dragPitch *= 0.94f }
        val yaw = sin(t * 0.7f) * 0.32f + dragYaw
        val pitch = sin(t * 0.45f) * 0.06f + dragPitch
        val d = resources.displayMetrics.density
        val w = width.toFloat()
        val h = height.toFloat()
        val half = min(h * 0.46f, w * 0.40f)
        val cx = w / 2f
        val cy = h / 2f
        val energy = when (state) { "listening" -> 1f; "speaking" -> 0.95f; "thinking" -> 0.8f; else -> 0.7f }

        glow.shader = RadialGradient(cx, cy, half * 1.7f, intArrayOf(0x4425D0FF, 0x0025D0FF), null, Shader.TileMode.CLAMP)
        c.drawCircle(cx, cy, half * 1.7f, glow)

        if (ready) {
            val open = if (state == "speaking") abs(sin(t * 9f) * sin(t * 3.7f + 1f)) else 0f
            val cy1 = cos(yaw); val sy1 = sin(yaw); val cp = cos(pitch); val sp = sin(pitch)
            val sweep = ((t * 0.5f) % 1f) * 2.4f - 1.2f
            counts.fill(0)
            for (i in 0 until COLS * ROWS) {
                val e = edge[i]
                if (e < 0.06f) continue
                var y = py[i]
                // The lower face drops a little when Jarvis speaks.
                if (y > 0.35f && y < 0.75f) y += open * 0.05f * (1f - abs(y - 0.55f) * 4f).coerceAtLeast(0f)
                val x = px[i]
                val z = pz[i]
                val x1 = x * cy1 + z * sy1
                val z1 = -x * sy1 + z * cy1
                val y1 = y * cp - z1 * sp
                val z2 = y * sp + z1 * cp
                val s = 1f / (1f - z2 * 0.35f)
                val sx = cx + x1 * half * 0.92f * s
                val sy = cy + y1 * half * s
                var b = (lum[i] * 3.4f).toInt().coerceIn(0, 3)
                if (abs(y - sweep) < 0.05f) b = 4
                if (e < 0.35f) b = min(b, 1)
                val n = counts[b]
                buckets[b][n] = sx
                buckets[b][n + 1] = sy
                counts[b] = n + 2
            }
            val alphas = intArrayOf(70, 120, 185, 255, 255)
            val colors = intArrayOf(0x2593C4, 0x25B4E8, 0x25D0FF, 0x9FEFFF, 0xE6FBFF)
            for (b in 0 until 5) {
                dot.color = (colors[b] or 0xFF000000.toInt())
                dot.alpha = (alphas[b] * energy).toInt().coerceIn(0, 255)
                dot.strokeWidth = d * (if (b >= 3) 2.1f else 1.6f)
                c.drawPoints(buckets[b], 0, counts[b], dot)
            }
        } else {
            ring.strokeWidth = d * 2f
            ring.alpha = 160
            c.drawCircle(cx, cy, half * 0.6f, ring)
        }

        if (state == "thinking") {
            ring.strokeWidth = d * 2.4f
            ring.alpha = 220
            val rr = half * 1.15f
            oval.set(cx - rr, cy - rr, cx + rr, cy + rr)
            for (k in 0 until 3) c.drawArc(oval, t * 160f + k * 120f, 50f, false, ring)
        } else if (state == "listening") {
            val ph = (t * 1.1f) % 1f
            ring.strokeWidth = d * 1.4f
            ring.alpha = (170 * (1f - ph)).toInt()
            c.drawCircle(cx, cy, half * (1.0f + ph * 0.6f), ring)
        }
        postInvalidateOnAnimation()
    }
}
