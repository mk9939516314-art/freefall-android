package io.freefall.app

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.graphics.Rect
import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import io.freefall.core.Act
import io.freefall.core.AxAction
import io.freefall.core.AxBackend
import io.freefall.core.AxElement
import io.freefall.core.AxFocus
import io.freefall.core.AxNode
import io.freefall.core.CaptureBackend
import io.freefall.core.DeviceBackend
import io.freefall.core.DisplayInfo
import io.freefall.core.Frame
import io.freefall.core.InputBackend
import io.freefall.core.InputException
import io.freefall.core.Mode

/** Screen capture through the accessibility service: no projection prompt, and secure windows come back refused. */
class AndroidCapture : CaptureBackend {
    private fun size() = AgentAccessibilityService.requireInstance().screenSize()
    override fun displays(): List<DisplayInfo> = size().let { listOf(DisplayInfo(1, it.first.toDouble(), it.second.toDouble(), 1.0)) }
    override fun region(): DoubleArray = size().let { doubleArrayOf(0.0, 0.0, it.first.toDouble(), it.second.toDouble()) }
    override fun grab(): Frame {
        val shot = AgentAccessibilityService.requireInstance().screenshotJpeg()
            ?: throw InputException("capture_refused: the system would not give a screenshot (secure screen?)")
        return Frame(shot.first, shot.second, shot.third)
    }
}

/** The element table's source and the element actions (press, focus, insert) on the live accessibility nodes. */
class AndroidAx : AxBackend {
    @Volatile private var last: List<LiveNode> = emptyList()

    override fun tree(frameW: Int, frameH: Int, region: DoubleArray): List<AxNode> {
        val svc = AgentAccessibilityService.requireInstance()
        val sx = frameW / region[2]
        val sy = frameH / region[3]
        val tree = svc.liveTree { r: Rect ->
            intArrayOf(
                ((r.left - region[0]) * sx).toInt(), ((r.top - region[1]) * sy).toInt(),
                (r.width() * sx).toInt(), (r.height() * sy).toInt(),
            )
        }
        last = tree.all
        return tree.roots
    }

    private fun find(el: AxElement): LiveNode? {
        fun same(n: AxNode) = n.role == el.role && n.title == el.title && n.label == el.label && n.placeholder == el.placeholder && n.id == el.id
        fun near(n: AxNode, d: Int) = Math.abs(n.x - el.x) <= d && Math.abs(n.y - el.y) <= d && Math.abs(n.w - el.w) <= d && Math.abs(n.h - el.h) <= d
        return last.firstOrNull { same(it.ax) && near(it.ax, 2) } ?: last.filter { same(it.ax) }.singleOrNull()
    }

    override fun focus(): AxFocus? = AgentAccessibilityService.instance?.focusDescription()?.let { AxFocus(it.first, it.second, it.third) }

    override fun act(el: AxElement, action: AxAction): String {
        val svc = AgentAccessibilityService.requireInstance()
        val node = find(el) ?: throw InputException("stale_target")
        val info = node.info
        return when (action) {
            is AxAction.Press -> {
                var n: AccessibilityNodeInfo? = info
                var depth = 0
                while (n != null && depth < 6) {
                    if (n.isClickable && n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return "ax-click"
                    n = n.parent; depth++
                }
                val r = Rect(); info.getBoundsInScreen(r)
                if (svc.tap(r.exactCenterX(), r.exactCenterY(), 1, false)) "tap" else throw InputException("ax_failed: nothing took the press")
            }
            is AxAction.Focus -> {
                if (info.performAction(AccessibilityNodeInfo.ACTION_FOCUS) || info.performAction(AccessibilityNodeInfo.ACTION_CLICK)) "ax-focus"
                else throw InputException("ax_failed: could not focus")
            }
            is AxAction.Insert -> {
                if (!info.isFocused) { info.performAction(AccessibilityNodeInfo.ACTION_FOCUS); info.performAction(AccessibilityNodeInfo.ACTION_CLICK) }
                if (svc.appendTo(info, action.text)) "ax-set-text" else throw InputException("ax_failed: the field did not take the text")
            }
        }
    }
}

/** Touch input: gestures and system actions. A phone has no mouse and no hardware keys, so the acts differ from the desktop's. */
class AndroidInput : InputBackend {
    override val name = "android-accessibility"
    private var pointer = 0f to 0f
    private var downAt: Pair<Float, Float>? = null
    private var downTime = 0L

    override fun post(acts: List<Act>, mode: Mode): String {
        if (mode == Mode.Background) throw InputException("bad_command: Background mode is not available on Android; use Drive")
        val svc = AgentAccessibilityService.requireInstance()
        for (a in acts) when (a) {
            is Act.MovePointer -> { pointer = a.x.toFloat() to a.y.toFloat(); Overlay.pointer(a.x.toFloat(), a.y.toFloat()) }
            is Act.Tap -> {
                Overlay.pointer(a.x.toFloat(), a.y.toFloat())
                if (!svc.tap(a.x.toFloat(), a.y.toFloat(), a.count, a.long)) throw InputException("gesture_refused: the system did not run the tap")
            }
            is Act.Swipe -> {
                if (!svc.swipe(a.x1.toFloat(), a.y1.toFloat(), a.x2.toFloat(), a.y2.toFloat(), a.ms)) throw InputException("gesture_refused: the system did not run the swipe")
            }
            is Act.Text -> svc.typeText(a.text)
            is Act.Keys -> pressKeys(svc, a.keys)
            Act.FingerDown -> { downAt = pointer; downTime = System.currentTimeMillis() }
            Act.FingerUp -> fingerUp(svc)
            is Act.Sleep -> Thread.sleep(a.ms)
        }
        return "gesture"
    }

    private fun fingerUp(svc: AgentAccessibilityService) {
        val from = downAt ?: return
        downAt = null
        val held = System.currentTimeMillis() - downTime
        val moved = Math.hypot((pointer.first - from.first).toDouble(), (pointer.second - from.second).toDouble())
        val ok = if (moved > 24) svc.swipe(from.first, from.second, pointer.first, pointer.second, held.coerceIn(300, 2000))
        else svc.tap(from.first, from.second, 1, true)
        if (!ok) throw InputException("gesture_refused: the system did not run the hold")
    }

    private fun pressKeys(svc: AgentAccessibilityService, keys: List<String>) {
        val mods = keys.filter { it in MODS }
        val key = keys.last()
        if (mods.isNotEmpty() && keys.size > 1) {
            val shortcut = mods.any { it == "control" || it == "cmd" }
            when {
                shortcut && key == "a" -> svc.selectAll()
                shortcut && key == "c" -> svc.nodeAction(AccessibilityNodeInfo.ACTION_COPY)
                shortcut && key == "v" -> svc.nodeAction(AccessibilityNodeInfo.ACTION_PASTE)
                shortcut && key == "x" -> svc.nodeAction(AccessibilityNodeInfo.ACTION_CUT)
                mods == listOf("shift") && key.length == 1 -> svc.typeText(key.uppercase())
                else -> throw InputException("bad_command: ${keys.joinToString("+")} has no Android equivalent")
            }
            return
        }
        when (key) {
            "back", "escape" -> global(svc, AccessibilityService.GLOBAL_ACTION_BACK)
            "home" -> global(svc, AccessibilityService.GLOBAL_ACTION_HOME)
            "recents" -> global(svc, AccessibilityService.GLOBAL_ACTION_RECENTS)
            "notifications" -> global(svc, AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)
            "quicksettings" -> global(svc, AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS)
            "lockscreen" -> if (Build.VERSION.SDK_INT >= 28) global(svc, AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN) else throw InputException("bad_command: lockscreen needs Android 9")
            "return" -> svc.imeEnter()
            "delete", "forwarddelete" -> svc.backspace()
            "space" -> svc.typeText(" ")
            "down", "pagedown" -> svc.scrollWhole(true)
            "up", "pageup" -> svc.scrollWhole(false)
            else -> if (key.length == 1) svc.typeText(key) else throw InputException("bad_command: key $key has no Android equivalent")
        }
    }

    private fun global(svc: AgentAccessibilityService, action: Int) {
        if (!svc.global(action)) throw InputException("input_refused: the system did not run that action")
    }

    override fun held(): List<String> = if (downAt != null) listOf("mouse_left") else emptyList()
    override fun releaseAll(): List<String> = held().also { downAt = null }
    override fun letGo(): List<String> = releaseAll()

    companion object { private val MODS = setOf("control", "cmd", "option", "shift") }
}

/** Opens apps by their launcher name (the Android form of Spotlight / the Start menu). */
class AndroidDevice : DeviceBackend {
    override fun openApp(name: String): String {
        val svc = AgentAccessibilityService.requireInstance()
        val pm = svc.packageManager
        val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(main, 0)
        val want = name.trim().lowercase()
        fun label(r: android.content.pm.ResolveInfo) = r.loadLabel(pm).toString().lowercase()
        val hit = apps.firstOrNull { label(it) == want }
            ?: apps.firstOrNull { label(it).contains(want) }
            ?: apps.firstOrNull { want.contains(label(it)) && label(it).length > 2 }
            ?: apps.firstOrNull { it.activityInfo.packageName.lowercase().contains(want.replace(" ", "")) }
            ?: throw InputException("app_not_found: no app named \"$name\" on this phone")
        val launch = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            .setClassName(hit.activityInfo.packageName, hit.activityInfo.name)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        try { svc.startActivity(launch) } catch (e: Exception) {
            throw InputException("launch_refused: ${e.message ?: "the system blocked the launch"} (allow Display over other apps for Freefall)")
        }
        Thread.sleep(900)
        return "launch-intent"
    }
}
