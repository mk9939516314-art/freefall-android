package io.freefall.app

import android.content.Context
import android.content.Intent

/** The app's handle on the running agent: start, send a task, stop. */
object AgentController {
    @Volatile private var runner: AgentRunner? = null

    val isRunning: Boolean get() = runner != null && AgentState.running

    fun start(ctx: Context) {
        if (isRunning) return
        ctx.startForegroundService(Intent(ctx, AgentService::class.java))
    }

    internal fun attach(r: AgentRunner) { runner = r }
    internal fun detach() { runner = null }

    fun submit(text: String) { runner?.submit(text) }

    fun stopAll() { runner?.stopAll(); Speaker.stop() }

    fun shutdown(ctx: Context) { runner?.shutdown(); ctx.stopService(Intent(ctx, AgentService::class.java)) }
}
