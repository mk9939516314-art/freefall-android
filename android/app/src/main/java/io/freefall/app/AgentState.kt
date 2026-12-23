package io.freefall.app

import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.concurrent.CopyOnWriteArrayList

/**
 * What the screens and the overlay show about the agent. The fields are Compose snapshot state, so any screen that
 * reads them redraws when the worker thread changes them: no manual refresh, nothing to forget.
 */
object AgentState {
    var running by mutableStateOf(false)
    var status by mutableStateOf("Idle")
    var detail by mutableStateOf("")
    /** True while the app's own screen is in front: the floating chip is only for when the user is in another app. */
    var appVisible by mutableStateOf(false)
    /** True while the microphone hears the user speaking. */
    var listening by mutableStateOf(false)
    /** The microphone is on (tap to talk or hands-free). */
    var micOn by mutableStateOf(false)
    private var logVersion by mutableIntStateOf(0)
    private val lines = ArrayDeque<String>()
    /** Plain callbacks for non-Compose observers (the debug bench). */
    val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())

    fun update(status: String? = null, detail: String? = null, running: Boolean? = null) {
        status?.let { this.status = it }
        detail?.let { this.detail = it }
        running?.let { this.running = it }
        main.post { Overlay.render(); listeners.forEach { it() } }
    }

    fun log(line: String) {
        synchronized(lines) { lines.addLast(line); while (lines.size > 80) lines.removeFirst() }
        logVersion++
        main.post { listeners.forEach { it() } }
    }

    fun logText(): String { logVersion; return synchronized(lines) { lines.joinToString("\n") } }
}
