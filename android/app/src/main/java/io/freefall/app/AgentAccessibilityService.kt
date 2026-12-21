package io.freefall.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import io.freefall.core.AxNode
import io.freefall.core.InputException
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** A node of the live tree, kept next to the [AxNode] built from it so an element command can act on the real thing. */
class LiveNode(val ax: AxNode, val info: AccessibilityNodeInfo)

class LiveTree(val roots: List<AxNode>, val all: List<LiveNode>)

/**
 * The Android form of the desktop Capture, Accessibility and Input seams: screenshots, the
 * accessibility tree (password fields are never read), taps, swipes, typing and system actions.
 * Called from the agent's worker thread only, never from the main thread.
 */
class AgentAccessibilityService : AccessibilityService() {
    private val main = Handler(Looper.getMainLooper())
    private val shotExecutor = Executors.newSingleThreadExecutor()

    /** Touch events until this uptime (ms) are ours (our gestures, our overlay): they never count as the user. */
    @Volatile var ownTouchUntil = 0L

    /** What the user did on the phone (touch, volume stop chord); null when no agent session listens. */
    @Volatile var userEventListener: ((kind: String) -> Unit)? = null

    override fun onServiceConnected() { instance = this; Overlay.attach(this) }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        Overlay.detach(); instance = null; return super.onUnbind(intent)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val e = event ?: return
        val own = android.os.SystemClock.uptimeMillis() < ownTouchUntil
        if (own) return
        when (e.eventType) {
            AccessibilityEvent.TYPE_TOUCH_INTERACTION_START -> userEventListener?.invoke("touch")
            AccessibilityEvent.TYPE_VIEW_SCROLLED -> userEventListener?.invoke("scroll")
        }
    }

    override fun onInterrupt() {}

    /** Volume up + down together, or the overlay stop, stops the agent. While it works, volume keys are not passed on. */
    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (!AgentState.running) return false
        if (event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || event.keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) userEventListener?.invoke("stop")
            return true
        }
        return false
    }

    // ------------------------------------------------------------------ capture

    /** A screenshot scaled so its long side is at most [maxSide], as JPEG. Null when the system refuses (secure window). */
    fun screenshotJpeg(maxSide: Int = 1280, quality: Int = 70): Triple<Int, Int, ByteArray>? {
        repeat(4) { attempt ->
            val latch = CountDownLatch(1)
            var bmp: Bitmap? = null
            var code = 0
            takeScreenshot(Display.DEFAULT_DISPLAY, shotExecutor, object : TakeScreenshotCallback {
                override fun onSuccess(r: ScreenshotResult) {
                    val hw = Bitmap.wrapHardwareBuffer(r.hardwareBuffer, r.colorSpace)
                    bmp = hw?.copy(Bitmap.Config.ARGB_8888, false)
                    r.hardwareBuffer.close()
                    latch.countDown()
                }
                override fun onFailure(errorCode: Int) { code = errorCode; latch.countDown() }
            })
            latch.await(5, TimeUnit.SECONDS)
            val b = bmp
            if (b != null) {
                val scale = minOf(1f, maxSide.toFloat() / maxOf(b.width, b.height))
                val out = if (scale < 1f) Bitmap.createScaledBitmap(b, (b.width * scale).toInt().coerceAtLeast(1), (b.height * scale).toInt().coerceAtLeast(1), true) else b
                val bytes = ByteArrayOutputStream().also { out.compress(Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray()
                val size = Triple(out.width, out.height, bytes)
                if (out !== b) b.recycle()
                return size
            }
            if (code == ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) Thread.sleep(400L * (attempt + 1)) else return null
        }
        return null
    }

    fun screenSize(): Pair<Int, Int> {
        val wm = getSystemService(android.view.WindowManager::class.java)
        val b = wm.maximumWindowMetrics.bounds
        return b.width() to b.height()
    }

    // ------------------------------------------------------------------ tree

    /** The visible windows' accessibility trees as [LiveNode]s. Frame coordinates come from [toFrame]. */
    fun liveTree(toFrame: (Rect) -> IntArray): LiveTree {
        val live = ArrayList<LiveNode>()
        val roots = ArrayList<AccessibilityNodeInfo>()
        val ws = windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION || it.type == AccessibilityWindowInfo.TYPE_SYSTEM }
            .sortedByDescending { it.layer }
        for (w in ws) w.root?.let { roots.add(it) }
        if (roots.isEmpty()) rootInActiveWindow?.let { roots.add(it) }
        var budget = MAX_NODES
        fun walk(n: AccessibilityNodeInfo, depth: Int): AxNode? {
            if (budget-- <= 0 || depth > 40) return null
            if (!n.isVisibleToUser) return null
            val r = Rect(); n.getBoundsInScreen(r)
            val f = toFrame(r)
            val children = ArrayList<AxNode>()
            if (!n.isPassword) for (i in 0 until n.childCount) n.getChild(i)?.let { c -> walk(c, depth + 1)?.let(children::add) }
            val text = n.text?.toString()?.take(300)?.takeIf { it.isNotBlank() && !n.isShowingHintTextCompat() }
            val desc = n.contentDescription?.toString()?.take(300)?.takeIf { it.isNotBlank() }
            val role = roleOf(n, text, desc)
            val hint = if (Build.VERSION.SDK_INT >= 26) n.hintText?.toString()?.take(200)?.takeIf { it.isNotBlank() } else null
            val title = text ?: if (role == "cell") children.mapNotNull { it.title }.take(3).joinToString(" · ").ifEmpty { null } else null
            val ax = AxNode(
                role = role, title = if (n.isEditable) null else title, label = desc, placeholder = hint,
                id = n.viewIdResourceName?.substringAfter(":id/"),
                value = if (n.isEditable && !n.isPassword) text else null,
                enabled = n.isEnabled, secure = n.isPassword, dialog = n.paneTitle != null,
                x = f[0], y = f[1], w = f[2], h = f[3], children = children,
            )
            live.add(LiveNode(ax, n))
            return ax
        }
        val rootAx = ArrayList<AxNode>()
        for (r in roots) walk(r, 0)?.let(rootAx::add)
        return LiveTree(rootAx, live)
    }

    private fun AccessibilityNodeInfo.isShowingHintTextCompat() = Build.VERSION.SDK_INT >= 26 && isShowingHintText

    private fun roleOf(n: AccessibilityNodeInfo, text: String?, desc: String?): String {
        val c = n.className?.toString() ?: ""
        return when {
            n.isEditable || c.endsWith("EditText") -> "field"
            c.endsWith("CheckBox") || c.endsWith("Switch") || c.endsWith("ToggleButton") || c.endsWith("SwitchCompat") -> "checkbox"
            c.endsWith("RadioButton") -> "radio"
            c.endsWith("Spinner") -> "combobox"
            c.endsWith("SeekBar") -> "slider"
            c.endsWith("Tab") || c.contains("TabLayout\$TabView") -> "tab"
            c.endsWith("Button") || c.endsWith("ImageButton") -> "button"
            n.isClickable && (text != null || desc != null) -> "button"
            n.isClickable -> "cell"
            c.endsWith("ImageView") && (desc != null) -> "image"
            c.endsWith("WebView") -> "document"
            text != null -> "text"
            else -> "group"
        }
    }

    // ------------------------------------------------------------------ input

    private fun stroke(x1: Float, y1: Float, x2: Float, y2: Float, start: Long, dur: Long): GestureDescription.StrokeDescription {
        val p = Path().apply { moveTo(x1, y1); if (x1 != x2 || y1 != y2) lineTo(x2, y2) }
        return GestureDescription.StrokeDescription(p, start, dur.coerceAtLeast(1))
    }

    /** Dispatches and waits for the gesture to finish. */
    fun dispatchSync(strokes: List<GestureDescription.StrokeDescription>): Boolean {
        val total = strokes.maxOf { it.startTime + it.duration }
        ownTouchUntil = android.os.SystemClock.uptimeMillis() + total + 600
        val g = GestureDescription.Builder().apply { strokes.forEach { addStroke(it) } }.build()
        val latch = CountDownLatch(1)
        var ok = false
        val accepted = dispatchGesture(g, object : GestureResultCallback() {
            override fun onCompleted(d: GestureDescription?) { ok = true; latch.countDown() }
            override fun onCancelled(d: GestureDescription?) { latch.countDown() }
        }, main)
        if (!accepted) return false
        latch.await(total + 3000, TimeUnit.MILLISECONDS)
        ownTouchUntil = android.os.SystemClock.uptimeMillis() + 500
        return ok
    }

    fun tap(x: Float, y: Float, count: Int, long: Boolean): Boolean {
        val dur = if (long) 750L else 45L
        val strokes = (0 until count.coerceIn(1, 3)).map { i -> stroke(x, y, x, y, i * 130L, dur) }
        return dispatchSync(strokes)
    }

    fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, ms: Long): Boolean = dispatchSync(listOf(stroke(x1, y1, x2, y2, 0, ms)))

    fun focusedInput(): AccessibilityNodeInfo? =
        findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: rootInActiveWindow?.let { r -> firstEditable(r, 0) }

    private fun firstEditable(n: AccessibilityNodeInfo, depth: Int): AccessibilityNodeInfo? {
        if (depth > 30) return null
        if (n.isEditable && n.isFocused) return n
        for (i in 0 until n.childCount) n.getChild(i)?.let { c -> firstEditable(c, depth + 1)?.let { return it } }
        return null
    }

    private fun currentText(n: AccessibilityNodeInfo): String =
        if (n.isShowingHintTextCompat()) "" else n.text?.toString() ?: ""

    fun setText(n: AccessibilityNodeInfo, text: String): Boolean {
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        return n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    /** Types into the focused field (appends, like a keyboard). */
    fun typeText(text: String) {
        val n = focusedInput() ?: throw InputException("no_focused_field: tap a text field first")
        val ok = setText(n, currentText(n) + text)
        if (!ok) throw InputException("input_refused: the field did not take the text")
    }

    /** The focused input's role and name for the safety gate. Never its text. A password field is named as one. */
    fun focusDescription(): Triple<String, String, String?>? {
        val n = findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return null
        val role = roleOf(n, null, null)
        if (n.isPassword) return Triple(role, "Password", null)
        fun name(x: AccessibilityNodeInfo): String? =
            (if (Build.VERSION.SDK_INT >= 26) x.hintText?.toString() else null)?.takeIf { it.isNotBlank() }
                ?: x.contentDescription?.toString()?.takeIf { it.isNotBlank() }
                ?: x.paneTitle?.toString()?.takeIf { it.isNotBlank() }
        var title = name(n)
        var up: AccessibilityNodeInfo? = n.parent
        var context: String? = null
        var depth = 0
        while (up != null && depth < 6) {
            if (title == null) title = name(up) ?: up.text?.toString()?.takeIf { it.isNotBlank() && !up!!.isEditable }
            if (context == null) context = up.paneTitle?.toString()?.takeIf { it.isNotBlank() }
            up = up.parent; depth++
        }
        return Triple(role, (title ?: role).take(200), context?.take(200))
    }

    fun appendTo(n: AccessibilityNodeInfo, text: String): Boolean = setText(n, currentText(n) + text)

    fun backspace() {
        val n = focusedInput() ?: throw InputException("no_focused_field: tap a text field first")
        val t = currentText(n)
        if (t.isNotEmpty() && !setText(n, t.dropLast(1))) throw InputException("input_refused: the field did not take the edit")
    }

    fun imeEnter() {
        val n = focusedInput() ?: throw InputException("no_focused_field: tap a text field first")
        if (Build.VERSION.SDK_INT >= 30 && n.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)) return
        // Multi-line fields take a newline.
        if (!setText(n, currentText(n) + "\n")) throw InputException("input_refused: enter was not accepted")
    }

    fun nodeAction(id: Int) {
        val n = focusedInput() ?: throw InputException("no_focused_field: tap a text field first")
        if (!n.performAction(id)) throw InputException("input_refused: the field did not accept the action")
    }

    fun selectAll() {
        val n = focusedInput() ?: throw InputException("no_focused_field: tap a text field first")
        val args = Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, currentText(n).length)
        }
        if (!n.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, args)) throw InputException("input_refused: select all failed")
    }

    fun scrollWhole(forward: Boolean) {
        val root = rootInActiveWindow ?: throw InputException("no_window")
        fun find(n: AccessibilityNodeInfo, d: Int): AccessibilityNodeInfo? {
            if (d > 30) return null
            if (n.isScrollable) return n
            for (i in 0 until n.childCount) n.getChild(i)?.let { c -> find(c, d + 1)?.let { return it } }
            return null
        }
        val s = find(root, 0) ?: throw InputException("nothing_scrollable")
        s.performAction(if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
    }

    fun global(action: Int): Boolean = performGlobalAction(action)

    companion object {
        const val MAX_NODES = 2500
        @Volatile var instance: AgentAccessibilityService? = null
        fun requireInstance(): AgentAccessibilityService =
            instance ?: throw InputException("accessibility_off: turn Freefall on under Settings > Accessibility")
    }
}
