package io.freefall.app

import android.accessibilityservice.AccessibilityService
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/**
 * What the user sees while the agent works: a status chip with a Stop button, a dot where it taps,
 * and the confirmation pill for sends, deletes and payments. All windows are accessibility overlays,
 * so no extra permission is needed. Touches on them never count as the user taking over from the agent.
 */
object Overlay {
    private val main = Handler(Looper.getMainLooper())
    private var svc: AccessibilityService? = null
    private var wm: WindowManager? = null
    private var chip: LinearLayout? = null
    private var chipText: TextView? = null
    private var dot: View? = null
    private var pill: LinearLayout? = null
    private var hideDot: Runnable? = null
    private var sentinel: View? = null

    private fun dp(v: Int): Int = ((svc?.resources?.displayMetrics?.density ?: 3f) * v).toInt()

    private fun bg(color: Int, radius: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(radius).toFloat() }

    fun attach(s: AccessibilityService) {
        svc = s
        wm = s.getSystemService(WindowManager::class.java)
    }

    fun detach() = main.post {
        listOf(chip, dot, pill, sentinel).forEach { v -> v?.let { try { wm?.removeView(it) } catch (_: Exception) {} } }
        chip = null; dot = null; pill = null; sentinel = null; svc = null; wm = null
    }

    private fun params(flags: Int, gravity: Int, w: Int = WindowManager.LayoutParams.WRAP_CONTENT) =
        WindowManager.LayoutParams(
            w, WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply { this.gravity = gravity }

    private fun markOwn(v: View) {
        v.setOnTouchListener { _, e ->
            if (e.action == MotionEvent.ACTION_DOWN) (svc as? AgentAccessibilityService)?.ownTouchUntil = SystemClock.uptimeMillis() + 900
            false
        }
    }

    /** Called on every state change: shows the chip while the agent runs, hides it when idle. */
    fun render() {
        val s = svc ?: return
        val manager = wm ?: return
        val showChip = AgentState.running && !AgentState.appVisible
        if (!AgentState.running) {
            chip?.let { try { manager.removeView(it) } catch (_: Exception) {} }
            sentinel?.let { try { manager.removeView(it) } catch (_: Exception) {} }
            chip = null; chipText = null; sentinel = null
            return
        }
        if (sentinel == null) {
            // A 1 px window that is told about every touch outside it: the reliable way to notice the user's finger,
            // since accessibility touch events only arrive for services that take over touch exploration.
            val v = View(s)
            v.setOnTouchListener { _, e ->
                if (e.action == MotionEvent.ACTION_OUTSIDE && SystemClock.uptimeMillis() >= ((svc as? AgentAccessibilityService)?.ownTouchUntil ?: 0L)) {
                    (svc as? AgentAccessibilityService)?.userEventListener?.invoke("touch")
                }
                false
            }
            sentinel = v
            manager.addView(
                v,
                WindowManager.LayoutParams(
                    1, 1, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
                    PixelFormat.TRANSLUCENT,
                ).apply { gravity = Gravity.TOP or Gravity.START },
            )
        }
        if (!showChip) {
            chip?.let { try { manager.removeView(it) } catch (_: Exception) {} }
            chip = null; chipText = null
            return
        }
        if (chip == null) {
            val ctx = ContextThemeWrapper(s, android.R.style.Theme_DeviceDefault)
            val text = TextView(ctx).apply { setTextColor(Color.WHITE); textSize = 13f; maxLines = 2; maxWidth = dp(220) }
            val stop = Button(ctx).apply {
                this.text = "Stop"; setTextColor(Color.WHITE); isAllCaps = false; textSize = 13f
                background = bg(0xFFD64545.toInt(), 18); minHeight = 0; minimumHeight = 0
                setPadding(dp(14), dp(6), dp(14), dp(6))
                setOnClickListener { AgentController.stopAll() }
            }
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(8), dp(8), dp(8)); background = bg(0xEE1B1B1F.toInt(), 26)
                addView(text); addView(stop, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(10) })
            }
            markOwn(row)
            chip = row; chipText = text
            manager.addView(row, params(WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { y = dp(56) })
        }
        chipText?.text = if (AgentState.detail.isNotEmpty() && AgentState.detail != AgentState.status) "${AgentState.status}: ${AgentState.detail}" else AgentState.status
    }

    /** The ghost cursor: a ring where the agent is about to tap. */
    fun pointer(x: Float, y: Float) = main.post {
        val s = svc ?: return@post
        val manager = wm ?: return@post
        val size = dp(40)
        val view = dot ?: View(s).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x552F7BFF); setStroke(dp(3), 0xFF2F7BFF.toInt()) }
            dot = this
            manager.addView(this, params(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE, Gravity.TOP or Gravity.START, size).apply { height = size })
        }
        val lp = view.layoutParams as WindowManager.LayoutParams
        lp.x = (x - size / 2).toInt(); lp.y = (y - size / 2).toInt(); lp.width = size; lp.height = size
        view.visibility = View.VISIBLE
        try { manager.updateViewLayout(view, lp) } catch (_: Exception) {}
        hideDot?.let { main.removeCallbacks(it) }
        hideDot = Runnable { view.visibility = View.INVISIBLE }.also { main.postDelayed(it, 1400) }
    }

    /** Asks the user. [done] gets true only for an explicit Approve; the countdown running out is a no. */
    fun confirm(summary: String, countdownS: Double, done: (Boolean) -> Unit) = main.post {
        val s = svc
        val manager = wm
        if (s == null || manager == null) { done(false); return@post }
        pill?.let { try { manager.removeView(it) } catch (_: Exception) {} }
        val ctx = ContextThemeWrapper(s, android.R.style.Theme_DeviceDefault)
        var finished = false
        lateinit var root: LinearLayout
        val finish = { ok: Boolean ->
            if (!finished) {
                finished = true
                try { manager.removeView(root) } catch (_: Exception) {}
                pill = null
                done(ok)
            }
        }
        val title = TextView(ctx).apply { text = "Freefall wants to:"; setTextColor(0xFFB8B8C0.toInt()); textSize = 12f }
        val body = TextView(ctx).apply { text = summary; setTextColor(Color.WHITE); textSize = 16f; setPadding(0, dp(4), 0, dp(10)) }
        val left = TextView(ctx).apply { setTextColor(0xFFB8B8C0.toInt()); textSize = 12f }
        fun button(label: String, color: Int, click: () -> Unit) = Button(ctx).apply {
            text = label; setTextColor(Color.WHITE); isAllCaps = false; background = bg(color, 20)
            setOnClickListener { click() }
        }
        val buttons = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(button("Don't", 0xFF55555E.toInt()) { finish(false) }, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(8) })
            addView(button("Allow", 0xFF2F9E5B.toInt()) { finish(true) }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(14), dp(18), dp(16)); background = bg(0xF01B1B1F.toInt(), 24)
            addView(title); addView(body); addView(buttons); addView(left)
        }
        markOwn(root)
        pill = root
        manager.addView(root, params(WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL, Gravity.BOTTOM, WindowManager.LayoutParams.MATCH_PARENT).apply { y = dp(24); horizontalMargin = 0.03f })
        val total = countdownS.coerceIn(3.0, 60.0)
        val start = SystemClock.uptimeMillis()
        lateinit var tick: Runnable
        tick = Runnable {
            if (finished) return@Runnable
            val remaining = total - (SystemClock.uptimeMillis() - start) / 1000.0
            if (remaining <= 0) finish(false) else { left.text = "Declines automatically in ${remaining.toInt() + 1}s"; main.postDelayed(tick, 250) }
        }
        main.post(tick)
    }
}
