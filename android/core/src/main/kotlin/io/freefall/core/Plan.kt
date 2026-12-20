package io.freefall.core

/** Maps a frame pixel to a screen pixel. [region] is [x, y, w, h] of the captured area in screen pixels. */
data class Mapping(val region: DoubleArray, val frameW: Int, val frameH: Int) {
    fun toGlobal(px: Long, py: Long): Pair<Double, Double> {
        if (px < 0 || py < 0 || px >= frameW || py >= frameH) throw LineError("bad_command: point outside the frame")
        val sx = region[2] / frameW
        val sy = region[3] / frameH
        return (region[0] + (px + 0.5) * sx) to (region[1] + (py + 0.5) * sy)
    }
    override fun equals(other: Any?) = other is Mapping && region.contentEquals(other.region) && frameW == other.frameW && frameH == other.frameH
    override fun hashCode() = region.contentHashCode() * 31 + frameW * 7 + frameH
}

/**
 * What the phone is asked to do. A desktop client posts mouse and key events; a touch screen has
 * taps, swipes, text and system actions, so each command line becomes one of these.
 */
sealed class Act {
    data class MovePointer(val x: Double, val y: Double) : Act()
    /** [long] is a long press (also what a right click becomes: the context menu). */
    data class Tap(val x: Double, val y: Double, val count: Int = 1, val long: Boolean = false) : Act()
    data class Swipe(val x1: Double, val y1: Double, val x2: Double, val y2: Double, val ms: Long) : Act()
    data class Text(val text: String) : Act()
    data class Keys(val keys: List<String>) : Act()
    /** hold mouse: finger down at the pointer; the matching release lifts it (a long press or a drag). */
    object FingerDown : Act()
    object FingerUp : Act()
    data class Sleep(val ms: Long) : Act()

    /** The line a dry run reports (data classes have their own toString). */
    fun describe(): String = when (this) {
        is MovePointer -> "move %.0f %.0f".format(x, y)
        is Tap -> (if (long) "longpress" else "tap") + " %.0f %.0f".format(x, y) + (if (count > 1) " x$count" else "")
        is Swipe -> "swipe %.0f %.0f -> %.0f %.0f %dms".format(x1, y1, x2, y2, ms)
        is Text -> "text ${text.length} chars"
        is Keys -> "keys " + keys.joinToString("+")
        is Sleep -> "sleep $ms"
        FingerDown -> "finger down"
        FingerUp -> "finger up"
    }
}

object Plan {
    const val SWIPE_MIN_MS = 200L
    const val SWIPE_MAX_MS = 1200L
    const val SCROLL_MS = 320L
    private val MOUSE = mapOf("mouse_left" to "left", "mouse_right" to "right", "mouse_middle" to "middle")

    /** The acts for one pointer or key line. Element lines are handled by the client. */
    fun plan(line: Line, map: Mapping): List<Act> = when (line) {
        is Line.Move -> map.toGlobal(line.x, line.y).let { listOf(Act.MovePointer(it.first, it.second)) }
        is Line.Click -> map.toGlobal(line.x, line.y).let { (x, y) ->
            // Right click is the context menu: a long press. Middle click has no touch form: a tap.
            listOf(Act.MovePointer(x, y), Act.Tap(x, y, line.count, long = line.button == Button.Right))
        }
        is Line.DoubleClick -> map.toGlobal(line.x, line.y).let { (x, y) -> listOf(Act.MovePointer(x, y), Act.Tap(x, y, 2)) }
        is Line.Drag -> {
            val a = map.toGlobal(line.x1, line.y1)
            val b = map.toGlobal(line.x2, line.y2)
            val dist = Math.hypot(b.first - a.first, b.second - a.second)
            listOf(Act.Swipe(a.first, a.second, b.first, b.second, (dist * 0.6).toLong().coerceIn(SWIPE_MIN_MS, SWIPE_MAX_MS)))
        }
        is Line.Scroll -> {
            // Content moves with the finger, so scrolling down by dy is a swipe up by dy.
            val (x, y) = map.toGlobal(line.x, line.y)
            val (rx, ry, rw, rh) = map.region.toList()
            val x1 = (x + line.dx / 2.0).coerceIn(rx + 2, rx + rw - 2)
            val y1 = (y + line.dy / 2.0).coerceIn(ry + 2, ry + rh - 2)
            val x2 = (x - line.dx / 2.0).coerceIn(rx + 2, rx + rw - 2)
            val y2 = (y - line.dy / 2.0).coerceIn(ry + 2, ry + rh - 2)
            listOf(Act.MovePointer(x, y), Act.Swipe(x1, y1, x2, y2, SCROLL_MS))
        }
        is Line.Type -> listOf(Act.Text(line.text))
        is Line.Press -> listOf(Act.Keys(line.keys))
        is Line.Hold -> if (line.key in MOUSE) listOf(Act.FingerDown) else throw LineError("bad_command: a phone cannot hold ${line.key}")
        is Line.Release -> when {
            line.key == "all" -> emptyList()
            line.key in MOUSE -> listOf(Act.FingerUp)
            else -> throw LineError("bad_command: a phone cannot release ${line.key}")
        }
        is Line.Wait -> listOf(Act.Sleep(line.ms))
        else -> throw LineError("bad_command: no input to plan for this line")
    }
}
