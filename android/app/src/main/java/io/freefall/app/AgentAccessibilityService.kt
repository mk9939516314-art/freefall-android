package io.freefall.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.os.Bundle
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.concurrent.Executor

/**
 * The Android replacement for the desktop Capture / Accessibility / Input seams:
 * screenshots, the accessibility tree, taps, swipes, typing and element actions.
 */
class AgentAccessibilityService : AccessibilityService() {
    override fun onServiceConnected() { instance = this }
    override fun onUnbind(intent: android.content.Intent?): Boolean { instance = null; return super.onUnbind(intent) }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    /** A tap, long press or multi-tap at screen pixels. */
    fun tap(x: Float, y: Float, durationMs: Long = 40, done: (Boolean) -> Unit = {}) =
        gesture(listOf(stroke(x, y, x, y, durationMs)), done)

    fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long = 300, done: (Boolean) -> Unit = {}) =
        gesture(listOf(stroke(x1, y1, x2, y2, durationMs)), done)

    private fun stroke(x1: Float, y1: Float, x2: Float, y2: Float, d: Long): GestureDescription.StrokeDescription {
        val p = Path().apply { moveTo(x1, y1); if (x1 != x2 || y1 != y2) lineTo(x2, y2) }
        return GestureDescription.StrokeDescription(p, 0, d.coerceAtLeast(1))
    }

    private fun gesture(strokes: List<GestureDescription.StrokeDescription>, done: (Boolean) -> Unit) {
        val g = GestureDescription.Builder().apply { strokes.forEach { addStroke(it) } }.build()
        val ok = dispatchGesture(g, object : GestureResultCallback() {
            override fun onCompleted(d: GestureDescription?) = done(true)
            override fun onCancelled(d: GestureDescription?) = done(false)
        }, null)
        if (!ok) done(false)
    }

    /** Sets the text of the focused editable field (the Android form of `type`). */
    fun typeIntoFocused(text: String): Boolean {
        val node = findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    fun screenshot(executor: Executor, onBitmap: (Bitmap?) -> Unit) {
        takeScreenshot(Display.DEFAULT_DISPLAY, executor, object : TakeScreenshotCallback {
            override fun onSuccess(r: ScreenshotResult) {
                val hw = Bitmap.wrapHardwareBuffer(r.hardwareBuffer, r.colorSpace)
                onBitmap(hw?.copy(Bitmap.Config.ARGB_8888, false))
                r.hardwareBuffer.close()
            }
            override fun onFailure(code: Int) = onBitmap(null)
        })
    }

    companion object {
        @Volatile var instance: AgentAccessibilityService? = null
    }
}
