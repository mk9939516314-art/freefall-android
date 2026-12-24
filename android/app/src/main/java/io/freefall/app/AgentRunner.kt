package io.freefall.app

import android.content.Context
import io.freefall.core.BrainEvent
import io.freefall.core.Backends
import io.freefall.core.Client
import io.freefall.core.ClientConfig
import io.freefall.core.ClientException
import io.freefall.core.Decision
import io.freefall.core.Mode
import io.freefall.core.UserEvent
import io.freefall.core.Wire
import java.util.concurrent.CompletableFuture
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * One agent session on a worker thread: connects to the on-device brain, sends what is on screen,
 * runs the command lines the brain plans, and hands the phone back whenever the user touches it.
 */
class AgentRunner(private val app: Context, private val prefs: Prefs) {
    private val jobs = LinkedBlockingQueue<() -> Unit>()
    @Volatile private var alive = true
    private var client: Client? = null
    private var transport: OkHttpTransport? = null
    @Volatile private var taskActive = false
    private var taskId: String? = null
    private var lastCapture = 0L
    private var lastText: String? = null
    private var seenClientLog = 0

    private var voice: VoiceInput? = null
    private val fast by lazy { FastExecutor(app, { on -> setHandsFree(on) }, { stopAll() }) }
    private var handsFree = prefs.handsFree

    /** The agent never gives up: when the brain, the network or the accessibility service drops, it waits and reconnects. */
    fun start() {
        thread(name = "freefall-agent", isDaemon = true) {
            var backoff = 3_000L
            while (alive) {
                val began = System.currentTimeMillis()
                loop()
                if (!alive) break
                backoff = if (System.currentTimeMillis() - began > 60_000) 3_000L else minOf(backoff * 2, 30_000L)
                AgentState.update(status = "Reconnecting", detail = "")
                Thread.sleep(backoff)
            }
        }
    }

    private fun micAllowed() = app.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED

    private fun ensureVoice(): VoiceInput = voice ?: VoiceInput({ Speaker.speaking }, ::submitAudio).also { voice = it }

    /** Tap to talk: listen for one sentence. */
    fun listenOnce() { jobs.add { if (micAllowed()) { ensureVoice().start(once = true); AgentState.micOn = true } else AgentState.log("microphone permission is off") } }

    fun setHandsFree(on: Boolean) {
        handsFree = on; prefs.handsFree = on
        jobs.add {
            if (on && micAllowed()) { ensureVoice().start(once = false); AgentState.micOn = true }
            else if (!on) { voice?.stop(); AgentState.micOn = false }
        }
    }

    /** The fast lane: simple commands are done at once on the phone. True when the request was handled. */
    private fun tryFast(text: String): Boolean {
        val r = try { io.freefall.core.FastLane.parse(text, fast.env(), handsFree) } catch (e: Exception) { AgentState.log("fast lane error: ${e.message}"); null } ?: return false
        return try {
            val follow = fast.run(r)
            AgentState.log("fast: ${r.actions.joinToString { it.javaClass.simpleName }}".trimEnd())
            if (r.say.isNotEmpty()) { AgentState.log("agent: ${r.say}"); if (prefs.speak) Speaker.speak(r.say) }
            if (follow != null) { client?.let { c -> if (taskActive) c.supersede(); c.sendText(follow); taskActive = true; lastCapture = 0; AgentState.update(status = "Working", detail = "Playing") } }
            else AgentState.update(status = "Done", detail = r.say.take(60))
            true
        } catch (e: Exception) {
            AgentState.log("fast action failed: ${e.message}"); false
        }
    }

    /** What the microphone heard: transcribed here (any language) so a simple command needs no round trip; otherwise the brain gets the text. */
    fun submitAudio(pcm: ByteArray) {
        val key = prefs.key("groq")
        if (key.isEmpty()) { submitAudioToBrain(pcm); return }
        thread(name = "freefall-stt", isDaemon = true) {
            val text = GroqStt.transcribe(key, pcm)
            when {
                text == null -> submitAudioToBrain(pcm)
                text.isBlank() -> Unit
                else -> { AgentState.log("heard: $text"); submit(text) }
            }
        }
    }

    /** The raw recording goes to the brain, which transcribes it in any language and acts. */
    private fun submitAudioToBrain(pcm: ByteArray) {
        jobs.add {
            val c = client ?: return@add
            if (c.stopped) c.resume()
            if (taskActive) c.supersede()
            c.sendAudio(pcm)
            taskActive = true
            lastCapture = 0
            AgentState.update(status = "Working", detail = "Heard you")
        }
    }

    fun submit(text: String) {
        jobs.add {
            val c = client ?: return@add
            if (c.stopped) c.resume()
            if (tryFast(text)) return@add
            if (taskActive) c.supersede()
            lastText = text
            c.sendText(text)
            taskActive = true
            lastCapture = 0
            AgentState.update(status = "Working", detail = text.take(60))
        }
    }

    /** The big Stop: two stop presses in a row stop everything and drop the task. */
    fun stopAll() {
        client?.let { it.stopPressed(); it.stopPressed() }
        jobs.add { dismissTask(); AgentState.update(status = "Stopped", detail = "") }
    }

    fun shutdown() { alive = false; voice?.stop(); jobs.add { } }

    private fun dismissTask() {
        taskActive = false
        val id = taskId ?: return
        try { client?.sendRaw("task.dismiss", linkedMapOf("task_id" to id)) } catch (_: Exception) {}
        taskId = null
    }

    private fun loop() {
        try {
            AgentState.update(status = "Starting the brain", detail = "", running = true)
            BrainService.ensureStarted(app)
            if (!BrainService.waitUntilListening(120_000)) throw ClientException("the brain did not start (see the log)")
            prefs.brainEnv().forEach { (k, v) -> BrainService.push(k, v) }

            val svc = AgentAccessibilityService.instance ?: throw ClientException("Turn Freefall on under Settings > Accessibility first")
            val wantDrive = prefs.mode == "drive" && prefs.driveConsent
            val mode = if (wantDrive) Mode.Drive else Mode.DryRun
            val cfg = ClientConfig(
                clientName = "freefall-android/0.1", mode = mode, driveConsent = wantDrive,
                ownerToken = BrainService.ownerToken, platform = "android",
            )
            cfg.confirmer = { req -> askUser(req) }
            val t = OkHttpTransport(Wire.DEFAULT_BRAIN_URL).also { transport = it }
            val c = Client(cfg, t, Backends(AndroidCapture(), AndroidAx(), AndroidInput(), AndroidDevice())).also { client = it }
            c.onEvent = ::onBrainEvent
            svc.userEventListener = { kind ->
                when (kind) {
                    "touch" -> c.postUserEvent(UserEvent.Touch(c.now()))
                    "scroll" -> c.postUserEvent(UserEvent.Scroll(c.now()))
                    "stop" -> c.stopPressed()
                }
            }
            val created = c.start(20_000)
            AgentState.log("connected to ${created.brain} (${if (wantDrive) "act" else "plan only"} mode)")
            AgentState.update(status = if (wantDrive) "Ready (acting)" else "Ready (plan only)", detail = "")
            try { c.captureOnce() } catch (e: Exception) { AgentState.log("first capture failed: ${e.message}") }
            if (handsFree && micAllowed()) { ensureVoice().start(once = false); AgentState.micOn = true }

            var seenResults = 0
            while (alive) {
                jobs.poll()?.invoke()
                if (c.poll() == Decision.KillAll) {
                    dismissTask(); AgentState.update(status = "Stopped", detail = "")
                }
                c.pump(100)
                while (seenClientLog < c.log.size) AgentState.log(c.log[seenClientLog++])
                while (seenResults < c.results.size) {
                    val r = c.results[seenResults++]
                    AgentState.log((if (r.ok) "ran " else "failed ") + (r.observed?.get("via") ?: r.error ?: ""))
                }
                val now = System.currentTimeMillis()
                if (taskActive && !c.stopped && now - lastCapture > CAPTURE_EVERY_MS) {
                    try { c.captureOnce() } catch (e: Exception) { AgentState.log("capture failed: ${e.message}") }
                    lastCapture = System.currentTimeMillis()
                }
            }
            c.close()
        } catch (e: Exception) {
            AgentState.log("session ended: ${e.message ?: e.javaClass.simpleName}")
            AgentState.update(status = "Stopped", detail = e.message ?: "")
        } finally {
            AgentAccessibilityService.instance?.userEventListener = null
            voice?.stop(); AgentState.micOn = false
            transport?.close(); transport = null; client = null
            AgentState.update(running = false)
        }
    }

    private fun onBrainEvent(ev: BrainEvent) {
        when (ev) {
            is BrainEvent.Say -> { AgentState.log("agent: ${ev.text}"); if (prefs.speak) Speaker.speak(ev.text) }
            is BrainEvent.Label -> AgentState.update(detail = ev.label)
            is BrainEvent.Error -> { AgentState.log("brain ${ev.code}: ${ev.message}"); if (ev.message.contains("busy", true)) lastText?.let { t -> lastText = null; jobs.add { client?.let { c -> c.supersede(); c.sendText(t) } } }; if (ev.speechFallback) AgentState.log("could not understand the audio"); AgentState.update(status = "Problem", detail = ev.message.take(80)) }
            is BrainEvent.TaskUpdated -> {
                taskId = ev.taskId
                if (ev.state == "done" || ev.state == "stopped") {
                    taskActive = false; taskId = null
                    AgentState.update(status = if (ev.state == "done") "Done" else "Stopped", detail = ev.title.take(60))
                }
            }
            else -> Unit
        }
    }

    private fun askUser(req: BrainEvent.ConfirmRequest): Boolean {
        val answer = CompletableFuture<Boolean>()
        AgentState.update(status = "Needs your OK", detail = req.summary.take(60))
        Overlay.confirm(req.summary, req.countdownS) { answer.complete(it) }
        return try { answer.get(req.countdownS.toLong().coerceIn(3, 60) + 3, TimeUnit.SECONDS) } catch (_: Exception) { false }
    }

    companion object { const val CAPTURE_EVERY_MS = 700L }
}
