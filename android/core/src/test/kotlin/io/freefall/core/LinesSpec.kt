package io.freefall.core

import io.freefall.core.Lines.parse

/** Port of the tests in clients/core/src/lines.rs. Plain checks so the same spec runs under JUnit and locally. */
object LinesSpec {
    private fun eq(actual: Any?, expected: Any?, what: String = "") {
        check(actual == expected) { "FAIL $what: expected <$expected> got <$actual>" }
    }
    private fun bad(line: String) {
        check(Lines.parseOrNull(line) == null) { "expected an error for <$line> but it parsed" }
    }

    fun parsesTheDemoScriptAndElements() {
        eq(parse("move 640 360"), Line.Move(640, 360))
        eq(parse("click 640 360 right x2"), Line.Click(640, 360, Button.Right, 2))
        eq(parse("type \"hello \\\"you\\\"\\n\""), Line.Type("hello \"you\"\n"))
        eq(parse("press cmd+Space"), Line.Press(listOf("cmd", "space")))
        eq(parse("press #3"), Line.PressElement(3))
        eq(parse("click #3"), Line.PressElement(3))
        eq(parse("type #2 \"Jev\""), Line.TypeElement(2, "Jev"))
        eq(parse("focus #9"), Line.FocusElement(9))
        eq(parse("say \"This is a dry run.\""), Line.NoInput("say"))
        eq(parse("drag 1 2 3 4").point(), 1L to 2L)
        eq(parse("hold Control"), Line.Hold("control"))
        eq(parse("hold mouse"), Line.Hold("mouse_left"))
        eq(parse("hold mouse right"), Line.Hold("mouse_right"))
        eq(parse("release mouse"), Line.Release("mouse_left"))
        eq(parse("release all"), Line.Release("all"))
        bad("hold mouse sideways")
    }

    fun readsLinesAsModelsWriteThem() {
        fun click(x: Long, y: Long, b: Button) = Line.Click(x, y, b, 1)
        eq(parse("CLICK 10, 20"), click(10, 20, Button.Left))
        eq(parse("click 10.6 20.5"), click(11, 20, Button.Left), "half to even")
        eq(parse("right_click 3 4"), click(3, 4, Button.Right))
        eq(parse("double_click 3 4"), Line.DoubleClick(3, 4))
        eq(parse("hover 3 4"), Line.Move(3, 4))
        eq(parse("sleep 250 ms"), Line.Wait(250))
        for ((line, keys) in listOf(
            "hotkey ctrl + t" to listOf("ctrl", "t"),
            "press cmd++" to listOf("cmd", "+"),
            "press cmd+," to listOf("cmd", ","),
        )) eq(parse(line), Line.Press(keys), line)
        for ((line, text) in listOf(
            "type hello" to "hello",
            "write 'hi'" to "hi",
            "type: \"a\"" to "a",
            "type \"it\\'s\"" to "it's",
            "type \"C:\\dir\"" to "C:\\dir",
            "type \"a\" b" to "\"a\" b",
        )) eq(parse(line), Line.Type(text), line)
    }

    fun parsesOpen() {
        val open = parse("open \"Notepad\"")
        eq(open, Line.Open("Notepad"))
        check(open.postsInput()) { "open acts, so the mode gate applies" }
    }

    fun rejectsMalformedLines() {
        for (b in listOf(
            "", "click", "click 1", "click 1 2 sideways", "click 1 2 x9", "click 1e3 2", "click1 2",
            "type \"cut off", "type \"\"", "press", "press a++b", "press +", "focus 3", "press #0",
            "press #3 x2", "right_click #3", "type #2 hello", "hold mouse sideways", "wait 99999",
            "scroll 0 0 0 2147483648", "open \"\"", "open \"a\nb\"", "rm -rf /",
        )) bad(b)
        bad("type \"" + "a".repeat(Lines.MAX_TYPE_CHARS + 1) + "\"")
    }

    fun runAll(): Int {
        val tests = listOf(
            "parsesTheDemoScriptAndElements" to ::parsesTheDemoScriptAndElements,
            "readsLinesAsModelsWriteThem" to ::readsLinesAsModelsWriteThem,
            "parsesOpen" to ::parsesOpen,
            "rejectsMalformedLines" to ::rejectsMalformedLines,
        )
        var failed = 0
        for ((name, t) in tests) {
            try { t(); println("ok   LinesSpec.$name") } catch (e: Throwable) { failed++; println("FAIL LinesSpec.$name: ${e.message}") }
        }
        return failed
    }
}
