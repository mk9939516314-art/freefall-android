package io.freefall.app

import android.os.Handler
import android.os.Looper
import java.util.concurrent.CopyOnWriteArrayList

/** What the UI and the overlay show about the agent. Written from the worker thread, read on the main thread. */
object AgentState {
    @Volatile var running = false
    @Volatile var status = "Idle"
    @Volatile var detail = ""
    private val lines = ArrayDeque<String>()
    val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())

    fun update(status: String? = null, detail: String? = null, running: Boolean? = null) {
        status?.let { this.status = it }
        detail?.let { this.detail = it }
        running?.let { this.running = it }
        main.post { Overlay.render(); listeners.forEach { it() } }
    }

    fun log(line: String) {
        synchronized(lines) { lines.addLast(line); while (lines.size > 60) lines.removeFirst() }
        main.post { listeners.forEach { it() } }
    }

    fun logText(): String = synchronized(lines) { lines.joinToString("\n") }
}
