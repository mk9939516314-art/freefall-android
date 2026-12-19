package io.freefall.core

/**
 * The command lines the brain sends in `computer.commands`.
 * Kotlin port of clients/core/src/lines.rs (same grammar as the Python and Swift parsers):
 *
 *   move X Y   click X Y [left|right|middle] [xN]   double X Y
 *   drag X1 Y1 X2 Y2   scroll X Y DX DY   type "text"
 *   press KEY[+KEY]   hold KEY | release KEY   wait MS
 *   press #N   type #N "text"   focus #N   open "App"
 *   inspect/say/done/note/task/point ...   (no input: acknowledged as noop)
 */
enum class Button { Left, Right, Middle }

sealed class Line {
    data class Move(val x: Long, val y: Long) : Line()
    data class Click(val x: Long, val y: Long, val button: Button, val count: Int) : Line()
    data class DoubleClick(val x: Long, val y: Long) : Line()
    data class Drag(val x1: Long, val y1: Long, val x2: Long, val y2: Long) : Line()
    data class Scroll(val x: Long, val y: Long, val dx: Long, val dy: Long) : Line()
    data class Type(val text: String) : Line()
    data class Press(val keys: List<String>) : Line()
    data class Hold(val key: String) : Line()
    data class Release(val key: String) : Line()
    data class Wait(val ms: Long) : Line()
    data class PressElement(val n: Int) : Line()
    data class TypeElement(val n: Int, val text: String) : Line()
    data class FocusElement(val n: Int) : Line()
    /** Open or bring forward an app by name. Posts no input events, but it acts. */
    data class Open(val target: String) : Line()
    /** say, done, note, task, inspect, point: nothing is posted. */
    data class NoInput(val verb: String) : Line()

    val isElement: Boolean
        get() = this is PressElement || this is TypeElement || this is FocusElement

    /** The frame-pixel point a pointer line acts on (first point for drag). */
    fun point(): Pair<Long, Long>? = when (this) {
        is Move -> x to y
        is Click -> x to y
        is DoubleClick -> x to y
        is Scroll -> x to y
        is Drag -> x1 to y1
        else -> null
    }

    fun postsInput(): Boolean = !(this is NoInput || this is Wait)
}

class LineError(message: String) : Exception(message)

object Lines {
    const val MAX_TYPE_CHARS = 2_000
    const val MAX_WAIT_MS = 10_000L
    const val MAX_OPEN_CHARS = 200

    private fun fail(msg: String): Nothing = throw LineError(msg)

    private fun asciiLower(s: String): String =
        buildString(s.length) { for (c in s) append(if (c in 'A'..'Z') c + 32 else c) }

    private fun isAsciiAlpha(c: Char) = c in 'a'..'z' || c in 'A'..'Z'

    /** Rust char::is_alphanumeric or '_'. */
    private fun isWord(c: Char): Boolean {
        if (c == '_' || Character.isLetterOrDigit(c)) return true
        val t = Character.getType(c)
        return t == Character.LETTER_NUMBER.toInt() || t == Character.OTHER_NUMBER.toInt()
    }

    /** Arguments, separated by whitespace or commas. */
    private fun tokens(rest: String): List<String> =
        rest.split(Regex("[\\s,]")).filter { it.isNotEmpty() }

    /** A whole or decimal number in the i32 range, rounded half to even. No exponents. */
    private fun int(tok: String?): Long {
        val t = tok ?: fail("missing number")
        val unsigned = t.removePrefix("-")
        val dot = unsigned.indexOf('.')
        val whole = if (dot < 0) unsigned else unsigned.substring(0, dot)
        val part = if (dot < 0) "0" else unsigned.substring(dot + 1)
        for (s in listOf(whole, part)) {
            if (s.isEmpty() || !s.all { it in '0'..'9' }) fail("not a number")
        }
        val v = t.toDoubleOrNull() ?: fail("not a number")
        if (v < Int.MIN_VALUE.toDouble() || v > Int.MAX_VALUE.toDouble()) fail("number out of range")
        return Math.rint(v).toLong()
    }

    /** `#N` and what follows it. */
    private fun elementId(rest: String): Pair<Int, String> {
        if (!rest.startsWith("#")) fail("missing #N")
        val digits = rest.substring(1)
        var end = digits.indexOfFirst { it !in '0'..'9' }
        if (end < 0) end = digits.length
        val n = digits.substring(0, end).toLongOrNull()
        val tail = digits.substring(end)
        if (n != null && n in 1..100_000 && !(tail.isNotEmpty() && isWord(tail[0]))) {
            return n.toInt() to tail.trim()
        }
        fail("bad element id")
    }

    private fun isQuoted(s: String) =
        s.length >= 2 && (s[0] == '"' || s[0] == '\'') && s[0] == s[s.length - 1]

    /** Quoted (" or ', with \\ \" \' \n \t escapes) or as written. */
    private fun unquote(input: String): String {
        val s = input.trim()
        val quote = s.firstOrNull()?.takeIf { it == '"' || it == '\'' } ?: return s
        var escaped = false
        var closed = false
        for (c in s.substring(1)) {
            val end = !escaped && c == quote
            escaped = !escaped && c == '\\'
            if (end) { closed = true; break }
        }
        if (!closed) fail("unterminated string")
        if (!isQuoted(s)) return s
        val inner = s.substring(1, s.length - 1)
        val out = StringBuilder()
        var i = 0
        while (i < inner.length) {
            val c = inner[i++]
            if (c != '\\') { out.append(c); continue }
            if (i >= inner.length) { out.append('\\'); break }
            when (val e = inner[i++]) {
                'n' -> out.append('\n')
                't' -> out.append('\t')
                '"', '\'', '\\' -> out.append(e)
                else -> { out.append('\\'); out.append(e) }
            }
        }
        return out.toString()
    }

    private fun typed(text: String): String {
        val n = text.codePointCount(0, text.length)
        if (n == 0) fail("type needs text")
        if (n > MAX_TYPE_CHARS) fail("text too long")
        return text
    }

    /** `cmd+shift+t`, `ctrl + t`, `cmd++` (cmd and "+"). */
    private fun combo(rest: String): List<String> {
        if (!rest.contains('+')) {
            return listOf(asciiLower(tokens(rest).firstOrNull() ?: fail("missing key")))
        }
        val text = asciiLower(rest.split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(""))
        var keys = text.split("+").toMutableList()
        if (text.endsWith("++")) {
            keys = keys.subList(0, keys.size - 2).toMutableList()
            keys.add("+")
        }
        if (keys.any { it.isEmpty() }) fail("empty key in combo")
        return keys
    }

    private fun canonical(verb: String): String = when (verb) {
        "doubleclick", "double_click", "dblclick" -> "double"
        "rightclick", "right_click" -> "click"
        "mouse_move", "hover" -> "move"
        "key", "hotkey", "keypress" -> "press"
        "sleep" -> "wait"
        "finish" -> "done"
        "write" -> "type"
        else -> verb
    }

    @JvmStatic
    fun parse(input: String): Line {
        val line = input.trim()
        var end = line.indexOfFirst { !(isAsciiAlpha(it) || it == '_') }
        if (end < 0) end = line.length
        val rawWord = line.substring(0, end)
        val tail = line.substring(end)
        if (tail.isNotEmpty() && isWord(tail[0])) {
            fail("unknown verb " + (line.split(Regex("\\s+")).firstOrNull() ?: ""))
        }
        val word = asciiLower(rawWord)
        val right = word == "rightclick" || word == "right_click"
        val verb = canonical(word)
        val rest = tail.trim()
        if (verb == "focus" || ((verb == "press" || verb == "click" || verb == "type") && rest.startsWith("#"))) {
            return element(verb, right, rest)
        }
        val quoted = rest.removePrefix(":")
        val toks = tokens(rest).iterator()
        fun next(): String? = if (toks.hasNext()) toks.next() else null
        return when (verb) {
            "move" -> Line.Move(int(next()), int(next()))
            "click" -> {
                val x = int(next()); val y = int(next())
                var button = if (right) Button.Right else Button.Left
                var count = 1
                while (toks.hasNext()) {
                    val t = toks.next()
                    when (asciiLower(t)) {
                        "left" -> button = Button.Left
                        "right" -> button = Button.Right
                        "middle" -> button = Button.Middle
                        "x1" -> count = 1
                        "x2" -> count = 2
                        "x3" -> count = 3
                        else -> fail("unknown click option $t")
                    }
                }
                Line.Click(x, y, button, count)
            }
            "double" -> Line.DoubleClick(int(next()), int(next()))
            "drag" -> Line.Drag(int(next()), int(next()), int(next()), int(next()))
            "scroll" -> Line.Scroll(int(next()), int(next()), int(next()), int(next()))
            "type" -> Line.Type(typed(unquote(quoted)))
            "press" -> Line.Press(combo(rest))
            "hold", "release" -> {
                var key = asciiLower(next() ?: fail("missing key"))
                if (key == "mouse") {
                    val button = next()?.let { asciiLower(it) } ?: "left"
                    if (button != "left" && button != "right" && button != "middle") {
                        fail("unknown mouse button \"$button\"")
                    }
                    key = "mouse_$button"
                }
                if (verb == "hold") Line.Hold(key) else Line.Release(key)
            }
            "wait" -> {
                val ms = int(next())
                if (ms in 0..MAX_WAIT_MS) Line.Wait(ms) else fail("wait out of range")
            }
            "open" -> {
                val target = unquote(quoted)
                if (target.isBlank() ||
                    target.codePointCount(0, target.length) > MAX_OPEN_CHARS ||
                    target.any { Character.getType(it) == Character.CONTROL.toInt() }
                ) fail("open needs an app or folder name")
                Line.Open(target)
            }
            "inspect", "say", "done", "note", "task", "point" -> Line.NoInput(verb)
            "" -> fail("empty line")
            else -> fail("unknown verb $verb")
        }
    }

    /** `press #N`, `click #N`, `type #N "text"`, `focus #N`. */
    private fun element(verb: String, right: Boolean, rest: String): Line {
        val (n, tail) = elementId(rest)
        if (verb == "type") {
            if (!isQuoted(tail)) fail("type #N needs quoted text")
            return Line.TypeElement(n, typed(unquote(tail)))
        }
        if (right || tail.isNotEmpty()) fail("$verb #N takes no options")
        return if (verb == "focus") Line.FocusElement(n) else Line.PressElement(n)
    }

    @JvmStatic
    fun parseOrNull(input: String): Line? = try { parse(input) } catch (_: LineError) { null }
}
