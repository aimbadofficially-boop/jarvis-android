package com.jarvis.assistant

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.util.Base64
import android.view.Display
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume
import android.content.Intent
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/** Lets Jarvis read the screen and tap / type / scroll. Only works after the user enables it in Settings. */
class JarvisAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: JarvisAccessibilityService? = null
    }

    private var bubble: BubbleOverlay? = null

    override fun onServiceConnected() {
        instance = this
        applyBubble()
        ticker.removeCallbacks(tick)
        ticker.postDelayed(tick, 5000)
    }

    // ---- app and website blocking ----
    private val ticker = android.os.Handler(android.os.Looper.getMainLooper())
    private var curPkg = ""
    private var lastBlockAt = 0L
    private var lastSiteAt = 0L
    private var lastSiteCheck = 0L
    private var curSite = ""

    private val tick = object : Runnable {
        override fun run() {
            try {
                val pm = getSystemService(android.os.PowerManager::class.java)
                if (curPkg.isNotEmpty() && pm.isInteractive) {
                    if (Blocker.isTracked(this@JarvisAccessibilityService, curPkg)) {
                        Blocker.tick(this@JarvisAccessibilityService, curPkg, 5)
                        enforce(curPkg)
                    }
                    if (curPkg in Blocker.BROWSERS && curSite.isNotEmpty()) {
                        Blocker.tickSite(this@JarvisAccessibilityService, curSite, 5)
                        checkBrowser(curPkg, force = true)
                    }
                }
            } catch (e: Exception) {
                // never let the blocker crash the service
            }
            ticker.postDelayed(this, 5000)
        }
    }

    private fun ignored(pkg: String) =
        pkg == "com.android.systemui" || pkg == packageName || pkg.contains("inputmethod") || pkg.contains("keyboard")

    private fun blockToast(msg: String) {
        android.widget.Toast.makeText(applicationContext, msg, android.widget.Toast.LENGTH_LONG).show()
    }

    private fun enforce(pkg: String) {
        val msg = Blocker.blockReason(this, pkg) ?: return
        val now = System.currentTimeMillis()
        performGlobalAction(GLOBAL_ACTION_HOME)
        if (now - lastBlockAt > 2500) blockToast(msg)
        lastBlockAt = now
    }

    private fun findUrl(root: AccessibilityNodeInfo, pkg: String): String {
        val ids = listOf("url_bar", "url_bar_title", "mozac_browser_toolbar_url_view", "location_bar_edit_text", "url", "search_box_text", "urlbar")
        for (id in ids) {
            val nodes = try { root.findAccessibilityNodeInfosByViewId("$pkg:id/$id") } catch (e: Exception) { emptyList<AccessibilityNodeInfo>() }
            for (n in nodes) {
                val t = n.text?.toString().orEmpty()
                if (t.isNotBlank()) return t
            }
        }
        return ""
    }

    private fun checkBrowser(pkg: String, force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastSiteCheck < 700) return
        lastSiteCheck = now
        val root = rootInActiveWindow ?: return
        val addr = findUrl(root, pkg)
        curSite = addr
        if (addr.isEmpty()) return
        val msg = Blocker.siteReason(this, addr) ?: return
        // Go back once; if the site is still there a moment later, leave the browser.
        if (now - lastSiteAt < 4000) performGlobalAction(GLOBAL_ACTION_HOME) else performGlobalAction(GLOBAL_ACTION_BACK)
        if (now - lastSiteAt > 2500) blockToast(msg)
        lastSiteAt = now
    }

    /** Shows or hides the floating Jarvis button, following the setting. */
    fun applyBubble() {
        val on = getSharedPreferences("jarvis", MODE_PRIVATE).getBoolean("bubble", false)
        if (on) {
            val b = bubble ?: BubbleOverlay(this).also { bubble = it }
            b.show()
        } else {
            bubble?.hide()
        }
    }

    override fun onUnbind(intent: Intent?): Boolean {
        ticker.removeCallbacks(tick)
        bubble?.hide()
        instance = null
        return super.onUnbind(intent)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val e = event ?: return
        val pkg = e.packageName?.toString() ?: return
        try {
            if (e.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && !ignored(pkg)) {
                if (pkg != curPkg) curSite = ""
                curPkg = pkg
                enforce(pkg)
            }
            if (pkg in Blocker.BROWSERS && !ignored(pkg) && Blocker.hasSites(this)) checkBrowser(pkg)
        } catch (ex: Exception) {
            // ignore
        }
    }
    override fun onInterrupt() {}

    /** Takes a screenshot and returns it as a small base64 JPEG, or null if the phone refuses (Android 11+ only). */
    suspend fun screenshotBase64(): String? {
        if (android.os.Build.VERSION.SDK_INT < 30) return null
        val bmp: Bitmap? = suspendCancellableCoroutine { c ->
            try {
                takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
                    override fun onSuccess(result: ScreenshotResult) {
                        val hw = Bitmap.wrapHardwareBuffer(result.hardwareBuffer, result.colorSpace)
                        val soft = hw?.copy(Bitmap.Config.ARGB_8888, false)
                        result.hardwareBuffer.close()
                        if (c.isActive) c.resume(soft)
                    }

                    override fun onFailure(errorCode: Int) {
                        if (c.isActive) c.resume(null)
                    }
                })
            } catch (e: Exception) {
                if (c.isActive) c.resume(null)
            }
        }
        if (bmp == null) return null
        val scale = 900f / maxOf(bmp.width, bmp.height)
        val small = if (scale < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt(), (bmp.height * scale).toInt(), true) else bmp
        val out = ByteArrayOutputStream()
        small.compress(Bitmap.CompressFormat.JPEG, 60, out)
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    fun readScreen(): String {
        val root = rootInActiveWindow ?: return "No screen content available."
        val sb = StringBuilder()
        fun walk(n: AccessibilityNodeInfo?) {
            if (n == null || sb.length > 6000) return
            val t = n.text?.toString() ?: n.contentDescription?.toString()
            val r = android.graphics.Rect()
            n.getBoundsInScreen(r)
            val at = " @${r.centerX()},${r.centerY()}"
            if (!t.isNullOrBlank()) {
                if (n.isEditable) sb.append("[text field] ")
                else if (n.isClickable) sb.append("[tappable] ")
                sb.append(t.take(200))
                if (n.isClickable || n.isEditable) sb.append(at)
                sb.append('\n')
            } else if ((n.isClickable || n.isEditable) && r.width() > 20 && r.height() > 20) {
                sb.append(if (n.isEditable) "[text field, no label]" else "[tappable, no label]").append(at).append('\n')
            }
            for (i in 0 until n.childCount) walk(n.getChild(i))
        }
        walk(root)
        return sb.toString().ifBlank { "The screen has no readable text." }
    }

    fun clickText(text: String): Boolean {
        val root = rootInActiveWindow ?: return false
        for (node in root.findAccessibilityNodeInfosByText(text)) {
            var cur: AccessibilityNodeInfo? = node
            while (cur != null) {
                if (cur.isClickable) return cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                cur = cur.parent
            }
        }
        return false
    }

    fun typeText(text: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val field = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
        val args = Bundle()
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        return field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    fun scroll(forward: Boolean): Boolean {
        val root = rootInActiveWindow ?: return false
        fun find(n: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (n == null) return null
            if (n.isScrollable) return n
            for (i in 0 until n.childCount) {
                val r = find(n.getChild(i))
                if (r != null) return r
            }
            return null
        }
        val target = find(root) ?: return false
        val action = if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        return target.performAction(action)
    }

    /** Swipes the finger across the screen. "up" moves the finger up, which scrolls the page down. */
    fun swipe(direction: String): Boolean {
        val dm = resources.displayMetrics
        val w = dm.widthPixels.toFloat()
        val h = dm.heightPixels.toFloat()
        val path = Path()
        when (direction) {
            "up" -> { path.moveTo(w / 2, h * 0.75f); path.lineTo(w / 2, h * 0.25f) }
            "down" -> { path.moveTo(w / 2, h * 0.25f); path.lineTo(w / 2, h * 0.75f) }
            "left" -> { path.moveTo(w * 0.8f, h / 2); path.lineTo(w * 0.2f, h / 2) }
            "right" -> { path.moveTo(w * 0.2f, h / 2); path.lineTo(w * 0.8f, h / 2) }
            else -> return false
        }
        val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, 300)).build()
        return dispatchGesture(g, null, null)
    }

    fun longPressAt(x: Float, y: Float): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, 800)).build()
        return dispatchGesture(g, null, null)
    }

    /** Two quick taps, which likes a post in Instagram and TikTok. */
    fun doubleTapAt(x: Float, y: Float): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 50))
            .addStroke(GestureDescription.StrokeDescription(path, 140, 50))
            .build()
        return dispatchGesture(g, null, null)
    }

    fun swipePath(x1: Float, y1: Float, x2: Float, y2: Float): Boolean {
        val path = Path().apply { moveTo(x1, y1); lineTo(x2, y2) }
        val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, 300)).build()
        return dispatchGesture(g, null, null)
    }

    /** Presses and holds one spot for [ms] milliseconds (walk forward, charge a shot, hold a button). */
    fun holdAt(x: Float, y: Float, ms: Long): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, ms.coerceIn(50, 8000))).build()
        return dispatchGesture(g, null, null)
    }

    /** Drags from one spot to another over [ms] milliseconds (steer a joystick, look around, aim). */
    fun drag(x1: Float, y1: Float, x2: Float, y2: Float, ms: Long): Boolean {
        val path = Path().apply { moveTo(x1, y1); lineTo(x2, y2) }
        val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, ms.coerceIn(50, 8000))).build()
        return dispatchGesture(g, null, null)
    }

    /** Two fingers at once for [ms] milliseconds: for example hold a joystick with one and tap jump with the other. */
    fun twoFingers(a1: Float, b1: Float, a2: Float, b2: Float, c1: Float, d1: Float, c2: Float, d2: Float, ms: Long): Boolean {
        val d = ms.coerceIn(50, 8000)
        val p1 = Path().apply { moveTo(a1, b1); if (a1 != a2 || b1 != b2) lineTo(a2, b2) }
        val p2 = Path().apply { moveTo(c1, d1); if (c1 != c2 || d1 != d2) lineTo(c2, d2) }
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(p1, 0, d))
            .addStroke(GestureDescription.StrokeDescription(p2, 0, d))
            .build()
        return dispatchGesture(g, null, null)
    }

    fun tapAt(x: Float, y: Float): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, 60)).build()
        return dispatchGesture(g, null, null)
    }

    fun press(button: String): Boolean = when (button) {
        "back" -> performGlobalAction(GLOBAL_ACTION_BACK)
        "home" -> performGlobalAction(GLOBAL_ACTION_HOME)
        "recents" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
        "notifications" -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
        "screenshot" -> performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT)
        "lock" -> performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
        else -> false
    }
}
