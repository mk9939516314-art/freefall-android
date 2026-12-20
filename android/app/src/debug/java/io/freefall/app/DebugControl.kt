package io.freefall.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.system.Os
import android.view.WindowManager
import io.freefall.core.Json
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
            "submit" -> { AgentState.update(status = "Ready"); AgentController.submit(i.getStringExtra("text") ?: "") }
            "stopall" -> AgentController.stopAll()
            "setenv" -> {
                val name = i.getStringExtra("name") ?: return
                val value = i.getStringExtra("value") ?: ""
                Os.setenv(name, value, true)
                BrainService.push(name, value)
            }
            "clearbox" -> MainActivity.instance?.taskBox?.setText("")
        }
        probe(app)
    }

    private fun probe(ctx: Context) {
        val a = MainActivity.instance
        val m = LinkedHashMap<String, Any?>()
        m["acc"] = AgentAccessibilityService.instance != null
        m["running"] = AgentState.running
        m["status"] = AgentState.status
        m["detail"] = AgentState.detail
        m["box"] = a?.taskBox?.text?.toString()
        if (a != null) {
            val loc = IntArray(2)
            a.taskBox.getLocationOnScreen(loc)
            val b = ctx.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
            val scale = minOf(1f, 1280f / maxOf(b.width(), b.height()))
            m["fx"] = ((loc[0] + a.taskBox.width / 2) * scale).toInt()
            m["fy"] = ((loc[1] + a.taskBox.height / 2) * scale).toInt()
        }
        m["log"] = AgentState.logText().takeLast(1500)
        File(ctx.filesDir, "probe.json").writeText(Json.stringify(m))
    }
}
