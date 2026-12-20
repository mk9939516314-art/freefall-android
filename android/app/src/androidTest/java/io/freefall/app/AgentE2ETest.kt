package io.freefall.app

import android.app.UiAutomation
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.system.Os
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import io.freefall.core.Client
import io.freefall.core.ClientConfig
import io.freefall.core.ClientException
import io.freefall.core.Wire
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * The whole product on a real (emulated) phone: the real accessibility service, the real
 * on-device Python brain, a scripted model, and a real field on screen to tap and type into.
 */
@RunWith(AndroidJUnit4::class)
class AgentE2ETest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext
    // UiAutomation switches every other accessibility service off unless told not to: ask first, before UiDevice does.
    private val ui = inst.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
    private val device = UiDevice.getInstance(inst)

    private fun shell(cmd: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(cmd)).use { it.readBytes().decodeToString() }

    /**
     * Starting instrumentation force-stops the app, and a force stop switches its accessibility service off.
     * So the service is enabled again here (toggled, to be sure the system notices) and waited for.
     */
    private fun ensureAccessibility() {
        if (AgentAccessibilityService.instance != null) return
        val svc = "io.freefall.android/io.freefall.app.AgentAccessibilityService"
        repeat(4) { attempt ->
            shell("settings put secure enabled_accessibility_services null")
            SystemClock.sleep(800)
            shell("settings put secure enabled_accessibility_services $svc")
            shell("settings put secure accessibility_enabled 1")
            val end = SystemClock.uptimeMillis() + 25_000
            while (SystemClock.uptimeMillis() < end) {
                if (AgentAccessibilityService.instance != null) return
                SystemClock.sleep(250)
            }
        }
        val diag = shell("settings get secure enabled_accessibility_services") + "\n" +
            shell("dumpsys accessibility").lines().filter { it.contains("freefall", true) || it.contains("Binding", true) || it.contains("crash", true) }.take(25).joinToString("\n")
        fail("the accessibility service never connected. settings/dumpsys:\n$diag")
    }

    private fun waitFor(what: String, timeoutMs: Long, cond: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < end) { if (cond()) return; SystemClock.sleep(200) }
        fail("timed out waiting for $what; status=${AgentState.status}/${AgentState.detail}\n${AgentState.logText()}")
    }

    private fun script(vararg replies: String) {
        val f = File(ctx.filesDir, "script.txt")
        f.writeText(replies.joinToString("\n---\n"))
        Os.setenv("FREEFALL_FAKE_SCRIPT_FILE", f.absolutePath, true)
        BrainService.push("FREEFALL_FAKE_SCRIPT_FILE", f.absolutePath)
    }

    private fun startAgent(mode: String) {
        val p = Prefs(ctx)
        p.provider = "fake:script"; p.mode = mode; p.driveConsent = mode == "drive"; p.speak = false
        AgentController.start(ctx)
        waitFor("agent ready ($mode)", 240_000) { AgentState.status.startsWith("Ready") }
    }

    private fun stopAgent() {
        AgentController.shutdown(ctx)
        waitFor("agent stopped", 15_000) { !AgentState.running }
    }

    private fun runTask(text: String, until: String = "Done", timeoutMs: Long = 60_000) {
        AgentState.update(status = "Ready")
        AgentController.submit(text)
        waitFor("task '$text' to reach $until", timeoutMs) { AgentState.status == until }
    }

    /** Frame coordinates (what the brain sees) of the centre of the task box. */
    private fun taskBoxFrameCenter(scenario: ActivityScenario<MainActivity>): Pair<Int, Int> {
        var screen = intArrayOf(0, 0)
        scenario.onActivity { a ->
            val loc = IntArray(2); a.taskBox.getLocationOnScreen(loc)
            screen = intArrayOf(loc[0] + a.taskBox.width / 2, loc[1] + a.taskBox.height / 2)
        }
        val (w, h) = AgentAccessibilityService.requireInstance().screenSize()
        val scale = minOf(1f, 1280f / maxOf(w, h))
        return (screen[0] * scale).toInt() to (screen[1] * scale).toInt()
    }

    private fun boxText(scenario: ActivityScenario<MainActivity>): String {
        var t = ""
        scenario.onActivity { t = it.taskBox.text.toString() }
        return t
    }

    @Test fun theWholeProductOnAPhone() {
        ensureAccessibility()
        device.wakeUp()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val (fx, fy) = taskBoxFrameCenter(scenario)
            val typeIt = "click $fx $fy\nwait 400\ntype \"hello from Freefall\"\ndone \"typed\"\n"

            // 1. Plan only: it plans the tap and the typing and posts nothing.
            script(typeIt)
            startAgent("dry-run")
            runTask("type hello")
            assertEquals("plan only must not touch the screen", "", boxText(scenario))
            stopAgent()

            // 2. Act: a real tap focuses the field and the text lands in it.
            startAgent("drive")
            runTask("type hello")
            waitFor("the typed text", 10_000) { boxText(scenario) == "hello from Freefall" }
            scenario.onActivity { it.taskBox.setText("") }

            // 3. Stop: pressing Stop in the middle of a long plan drops what has not run yet.
            script("wait 6000\ntype \"SHOULD NOT APPEAR\"\ndone \"x\"\n")
            AgentState.update(status = "Ready")
            AgentController.submit("slow")
            SystemClock.sleep(1500)
            AgentController.stopAll()
            waitFor("Stopped", 10_000) { AgentState.status == "Stopped" }
            SystemClock.sleep(7000)
            assertTrue("a stopped agent never types", !boxText(scenario).contains("SHOULD NOT"))
            stopAgent()

            // 4. Open an app by name, the way a person would ask.
            script("open \"Settings\"\nwait 800\ndone \"opened\"\n")
            startAgent("drive")
            runTask("open settings")
            waitFor("Settings in the foreground", 15_000) { device.currentPackageName == "com.android.settings" }
            device.pressHome()
            stopAgent()
        }

        // 5. Another app on the phone that can reach 127.0.0.1:8765 gets nothing from the brain.
        val intruder = Client(ClientConfig(clientName = "intruder/1.0"), OkHttpTransport(Wire.DEFAULT_BRAIN_URL), io.freefall.core.Backends(AndroidCapture(), AndroidAx(), AndroidInput(), AndroidDevice()))
        try { intruder.start(4_000); fail("a client without the owner token got a session") } catch (_: ClientException) {}
    }
}
