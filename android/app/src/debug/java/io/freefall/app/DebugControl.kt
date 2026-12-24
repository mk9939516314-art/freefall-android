package io.freefall.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.system.Os
import android.view.WindowManager
import android.view.View
import android.widget.LinearLayout
import io.freefall.core.Act
import io.freefall.core.Json
import io.freefall.core.Mode
import kotlin.concurrent.thread
import java.io.File

/** Debug builds only. `adb shell am broadcast -n io.freefall.android/.DebugControl --es cmd <name> ...` */
class DebugControl : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        val app = ctx.applicationContext
        val prefs = Prefs(app)
        when (i.getStringExtra("cmd")) {
            "config" -> {
                prefs.provider = i.getStringExtra("provider") ?: "fake:script"
                prefs.mode = i.getStringExtra("mode") ?: "dry-run"
                prefs.driveConsent = i.getStringExtra("consent") == "1"
                prefs.speak = false
            }
            "start" -> AgentController.start(app)
            "shutdown" -> AgentController.shutdown(app)
            "submit" -> {
                val text = i.getStringExtra("text_b64")?.let { String(android.util.Base64.decode(it, android.util.Base64.DEFAULT), Charsets.UTF_8) } ?: i.getStringExtra("text") ?: ""
                AgentState.update(status = "Ready"); AgentController.submit(text)
            }
            "stopall" -> AgentController.stopAll()
            "setenv" -> {
                val name = i.getStringExtra("name") ?: return
                val value = i.getStringExtra("value") ?: ""
                Os.setenv(name, value, true)
                BrainService.push(name, value)
            }
            "clearbox" -> BenchActivity.instance?.taskBox?.setText("")
            "reveal" -> BenchActivity.instance?.let { a -> a.scroller.post { a.scroller.scrollTo(0, (a.taskBox.top - 700).coerceAtLeast(0)) } }
            // What is on screen right now, read through the agent's own accessibility service.
            "screentext" -> {
                val svc = AgentAccessibilityService.instance
                val out = StringBuilder()
                if (svc != null) svc.liveTree { r -> intArrayOf(r.left, r.top, r.width(), r.height()) }.all.forEach { n ->
                    listOfNotNull(n.ax.title, n.ax.label, n.ax.value, n.ax.placeholder).forEach { out.append(it).append('\n') }
                }
                File(ctx.filesDir, "screen.txt").writeText(out.toString())
            }
            // Feeds a recorded utterance (PCM16 mono 24 kHz) through the same path as the microphone.
            "voicefile" -> File(ctx.filesDir, "voice.pcm").takeIf { it.exists() }?.let { AgentController.submitAudio(it.readBytes()) }
            "pad" -> BenchActivity.instance?.let { a ->
                (a.scroller.getChildAt(0) as LinearLayout).addView(View(a), LinearLayout.LayoutParams(1, 6000))
            }
            // A real accessibility tap through the Android input backend (what the agent uses for click).
            "tap" -> {
                val x = i.getStringExtra("x")?.toDoubleOrNull() ?: return
                val y = i.getStringExtra("y")?.toDoubleOrNull() ?: return
                thread { try { AndroidInput().post(listOf(Act.Tap(x, y)), Mode.Drive) } catch (e: Exception) { AgentState.log("tap failed: ${e.message}") } }
            }
        }
        probe(app)
    }

    private fun probe(ctx: Context) {
        val a = BenchActivity.instance
        val m = LinkedHashMap<String, Any?>()
        m["acc"] = AgentAccessibilityService.instance != null
        m["running"] = AgentState.running
        m["status"] = AgentState.status
        m["detail"] = AgentState.detail
        m["box"] = a?.taskBox?.text?.toString()
        m["vol"] = ctx.getSystemService(android.media.AudioManager::class.java).getStreamVolume(android.media.AudioManager.STREAM_MUSIC)
        if (a != null) {
            val loc = IntArray(2)
            a.taskBox.getLocationOnScreen(loc)
            val b = ctx.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
            val scale = minOf(1f, 1280f / maxOf(b.width(), b.height()))
            m["sx"] = loc[0] + a.taskBox.width / 2
            m["sy"] = loc[1] + a.taskBox.height / 2
            m["focused"] = a.taskBox.hasFocus()
            m["scrolly"] = a.scroller.scrollY
            m["fx"] = ((loc[0] + a.taskBox.width / 2) * scale).toInt()
            m["fy"] = ((loc[1] + a.taskBox.height / 2) * scale).toInt()
        }
        m["log"] = AgentState.logText().takeLast(1500)
        File(ctx.filesDir, "probe.json").writeText(Json.stringify(m))
    }
}
