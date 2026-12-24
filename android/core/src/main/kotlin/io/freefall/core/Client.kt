package io.freefall.core

import java.util.ArrayDeque
import java.util.concurrent.ConcurrentLinkedQueue

sealed class Incoming {
    data class Text(val text: String) : Incoming()
    class Binary(val bytes: ByteArray) : Incoming()
    object Closed : Incoming()
}

/** The wire to the brain. Blocking: one worker thread drives a [Client]. */
interface Transport {
    fun sendText(text: String)
    fun sendBinary(bytes: ByteArray)
    /** Null on timeout. */
    fun recv(timeoutMs: Long): Incoming?
    fun closeReason(): String?
}

class Frame(val width: Int, val height: Int, val jpeg: ByteArray)

interface CaptureBackend {
    fun displays(): List<DisplayInfo>
    /** [x, y, w, h] of what a frame shows, in screen pixels. */
    fun region(): DoubleArray
    fun grab(): Frame
}

sealed class AxAction {
    object Press : AxAction()
    object Focus : AxAction()
    data class Insert(val text: String) : AxAction()
}

interface AxBackend {
    fun tree(frameW: Int, frameH: Int, region: DoubleArray): List<AxNode>
    /** Acts on the live node that matches [el] and returns how ("ax-action", "ax-set-value"). */
    fun act(el: AxElement, action: AxAction): String
    /** The focused input element (role and name, never its value), or null when none is focused. */
    fun focus(): AxFocus? = null
}

class InputException(message: String) : Exception(message)

interface InputBackend {
    val name: String
    /** Posts the acts for real and returns how they went in ("gesture", "ime"...). Throws [InputException]. */
    fun post(acts: List<Act>, mode: Mode): String
    fun held(): List<String>
    fun releaseAll(): List<String>
    fun letGo(): List<String>
}

interface DeviceBackend {
    /** Opens or brings forward an app by its name and returns how. Throws [InputException]. */
    fun openApp(name: String): String
}

class Backends(val capture: CaptureBackend, val ax: AxBackend, val input: InputBackend, val device: DeviceBackend)

class ClientConfig(
    val clientName: String = "freefall-android/0.1",
    var mode: Mode = Mode.DryRun,
    var driveConsent: Boolean = false,
    var confirm: ConfirmPolicy = ConfirmPolicy.Deny,
    val platform: String? = "android",
    /** The token the app started the brain with: set, the brain must prove it before anything is acted on. */
    val ownerToken: String? = null,
    /** Called on the worker thread; returns whether the user approved. Null falls back to [confirm]. */
    var confirmer: ((BrainEvent.ConfirmRequest) -> Boolean)? = null,
    /** The app Background mode is bound to (its package label), if the user picked one. */
    var targetApp: String? = null,
)

class ClientException(message: String) : Exception(message)

/**
 * One session with the brain: sends frames and element tables, runs the brain's command lines
 * through the mode gate, answers confirmations and queries. Port of clients/core/src/session.rs.
 * Defaults are the safe ones: dry-run, confirmations denied without UI, stop twice stops everything.
 */
class Client(val cfg: ClientConfig, private val t: Transport, private val b: Backends) {
    private val startedNs = System.nanoTime()
    private var ids = 0L
    var session: String? = null
        private set
    private var seq = 0L
    private val frames = ArrayDeque<Pair<Long, Mapping>>()
    private val tables = ArrayDeque<Pair<String, List<AxElement>>>()
    private var lastTable: Pair<List<AxElement>, Pair<Int, Int>>? = null
    private var tableSerial = 0
    private val arbiter = InputArbiter()
    private val queue = ArrayDeque<WireCommand>()
    private var wakeNs: Long? = null
    private val finished = ArrayList<CommandResult>()
    private val userEvents = ConcurrentLinkedQueue<UserEvent>()
    private var lastCmdId: String? = null

    @Volatile var stopped = false
        private set
    val log = ArrayList<String>()
    val said = ArrayList<String>()
    val labels = ArrayList<String>()
    val results = ArrayList<CommandResult>()
    /** Anything that wants to show the agent's state (overlay, notification) listens here. */
    var onEvent: ((BrainEvent) -> Unit)? = null

    fun now(): Double = (System.nanoTime() - startedNs) / 1e9

    private fun send(kind: String, data: Any?) {
        ids++
        t.sendText(Protocol.encode(kind, session, now(), ids, data))
    }

    private val bound: Boolean get() = cfg.targetApp != null

    /** Opens the session. With an owner token the brain must prove it holds the same one. */
    fun start(timeoutMs: Long = 10_000): BrainEvent.SessionCreated {
        val modes = ArrayList<Mode>().apply { add(Mode.DryRun); if (cfg.mode != Mode.DryRun) add(cfg.mode) }
        val caps = listOf(Wire.CAP_AX_QUERY, Wire.CAP_AX_ELEMENTS)
        var nonce: String? = null
        var proof: String? = null
        var expected: String? = null
        cfg.ownerToken?.let { token ->
            nonce = Owner.nonce()
            proof = Owner.proof(token, Owner.Role.App, nonce!!)
            expected = Owner.proof(token, Owner.Role.Brain, nonce!!)
        }
        val create = Protocol.sessionCreate(
            cfg.clientName, b.capture.displays(), modes, cfg.mode,
            if (cfg.mode.postsNothing) "dry-run" else b.input.name, caps,
            if (cfg.mode == Mode.Drive) cfg.driveConsent else null, cfg.platform, nonce, proof,
        )
        send(Ev.SESSION_CREATE, create)
        val deadline = System.nanoTime() + timeoutMs * 1_000_000
        while (System.nanoTime() < deadline) {
            val left = ((deadline - System.nanoTime()) / 1_000_000).coerceAtLeast(1)
            when (val inc = t.recv(left)) {
                null, is Incoming.Binary -> continue
                is Incoming.Closed -> throw ClientException(
                    if (expected != null) "$NOT_OURS (${closed(t.closeReason())})" else closed(t.closeReason()),
                )
                is Incoming.Text -> {
                    val ev = Protocol.parseEvent(inc.text)
                    // Until the brain proves the token, only session.created is read; nothing else is acted on.
                    if (ev !is BrainEvent.SessionCreated) continue
                    if (expected != null && ev.ownerProof?.let { Owner.matches(it, expected!!) } != true) throw ClientException(NOT_OURS)
                    session = ev.session
                    return ev
                }
            }
        }
        throw ClientException(if (expected != null) "$NOT_OURS (no session.created from the brain)" else "no session.created from the brain")
    }

    fun sendText(text: String) = send(Ev.INPUT_TEXT_APPEND, linkedMapOf("text" to text))

    private var audioSeq = 0L

    /** One spoken utterance (PCM16, mono, 24 kHz) to the brain, which transcribes it (any language) and acts on it. */
    fun sendAudio(pcm: ByteArray, chunkBytes: Int = 9_600) {
        var i = 0
        while (i < pcm.size) {
            val end = minOf(pcm.size, i + chunkBytes)
            audioSeq++
            t.sendBinary(Media.encode(MediaKind.AudioIn, now(), audioSeq, pcm.copyOfRange(i, end)))
            i = end
        }
        send(Ev.INPUT_AUDIO_END, linkedMapOf<String, Any?>())
    }

    /** Any client-to-brain event with a plain payload (task.dismiss, task.finish...). */
    fun sendRaw(kind: String, data: Any?) = send(kind, data)

    /** One frame (and element table) to the brain. False when stopped or nothing could be grabbed. */
    fun captureOnce(withTable: Boolean = true): Boolean {
        if (stopped) return false
        val region = b.capture.region()
        val captured = now()
        val frame = b.capture.grab()
        seq++
        t.sendBinary(Media.encode(MediaKind.ScreenFrame, now(), seq, frame.jpeg))
        send(
            Ev.FRAME_META,
            linkedMapOf(
                "seq" to seq, "width" to frame.width, "height" to frame.height, "display" to 1,
                "scale" to frame.width / region[2], "windows" to 1, "captured" to captured,
            ),
        )
        frames.addLast(seq to Mapping(region, frame.width, frame.height))
        while (frames.size > KEEP_FRAMES) frames.removeFirst()
        if (withTable) sendTable(seq, region, frame.width, frame.height)
        reportState()
        return true
    }

    private fun sendTable(seq: Long, region: DoubleArray, w: Int, h: Int) {
        val built = ElementTable.build(b.ax.tree(w, h, region), w, h)
        val prev = lastTable
        if (prev != null && prev.first == built.elements && prev.second == (w to h) && tables.isNotEmpty()) {
            send(
                Ev.AX_ELEMENTS,
                linkedMapOf("table" to tables.last.first, "frame_seq" to seq, "frame" to listOf(w, h), "unchanged" to true),
            )
            return
        }
        tableSerial++
        val id = "t$tableSerial"
        tables.addLast(id to built.elements)
        while (tables.size > KEEP_TABLES) tables.removeFirst()
        lastTable = built.elements to (w to h)
        val data = linkedMapOf<String, Any?>(
            "table" to id, "frame_seq" to seq, "frame" to listOf(w, h), "elements" to built.elements.map { it.toJson() },
        )
        if (built.truncated) data["truncated"] = true
        send(Ev.AX_ELEMENTS, data)
    }

    /** Reads one brain event (or runs due commands on timeout). */
    fun pump(timeoutMs: Long): BrainEvent? {
        val wake = wakeNs
        var wait = timeoutMs
        if (wake != null) wait = minOf(wait, ((wake - System.nanoTime()) / 1_000_000).coerceAtLeast(0))
        val inc = t.recv(wait)
        when (inc) {
            null -> { runQueue(); return null }
            is Incoming.Binary -> return null // agent voice: played by the app's audio layer
            is Incoming.Closed -> throw ClientException(closed(t.closeReason()))
            is Incoming.Text -> {
                val ev = Protocol.parseEvent(inc.text)
                handle(ev)
                onEvent?.invoke(ev)
                return ev
            }
        }
    }

    private fun handle(ev: BrainEvent) {
        when (ev) {
            is BrainEvent.SessionCreated -> session = ev.session
            is BrainEvent.Label -> {
                if (ev.label == "Paused" || ev.label == "Listening") {
                    queue.clear(); wakeNs = null; releaseInput()
                }
                labels.add(ev.label)
            }
            is BrainEvent.Say -> said.add(ev.text)
            is BrainEvent.Error -> log.add("brain error ${ev.code}: ${ev.message}")
            is BrainEvent.Commands -> { queue.addAll(ev.cmds); runQueue() }
            is BrainEvent.ConfirmRequest -> {
                val approved = !stopped && (cfg.confirmer?.invoke(ev) ?: (cfg.confirm == ConfirmPolicy.Approve)) && !stopped
                log.add("confirm $approved: ${ev.summary}")
                send(Ev.CONFIRM_REPLY, linkedMapOf("confirm_id" to ev.confirmId, "approved" to approved))
            }
            is BrainEvent.AxQuery -> {
                val m = frames.peekLast()?.second
                val elements = if (m != null) ElementTable.build(b.ax.tree(m.frameW, m.frameH, m.region), m.frameW, m.frameH).elements else emptyList()
                val data = linkedMapOf<String, Any?>("query_id" to ev.queryId, "app" to null, "elements" to elements.map { it.toJson() })
                if (m != null) data["frame"] = listOf(m.frameW, m.frameH)
                send(Ev.AX_RESULT, data)
            }
            is BrainEvent.TaskUpdated, is BrainEvent.Other -> Unit
        }
    }

    private fun runQueue() {
        while (queue.isNotEmpty()) {
            val c = queue.peekFirst()!!
            if (pollUser() != Decision.Ignore) break
            val parsed = Lines.parseOrNull(c.line)
            if (parsed is Line.Wait && !stopped) {
                val now = System.nanoTime()
                val wake = wakeNs ?: (now + parsed.ms * 1_000_000).also { wakeNs = it }
                if (now < wake) break
                wakeNs = null
            }
            finished.add(execute(c))
            queue.removeFirst()
            // A command may have moved focus: tell the brain what is focused now, tagged with the command, before the result.
            if (!cfg.mode.postsNothing && c.line.isNotBlank()) { lastCmdId = c.cmdId; reportState() }
        }
        sendResults()
    }

    private fun sendResults() {
        if (finished.isEmpty()) return
        val batch = ArrayList(finished)
        finished.clear()
        results.addAll(batch)
        send(Ev.COMMAND_RESULTS, linkedMapOf("results" to batch.map { it.toJson() }))
    }

    private fun execute(c: WireCommand): CommandResult {
        return try {
            CommandResult(c.cmdId, true, now(), observed = run(c))
        } catch (e: LineError) {
            CommandResult(c.cmdId, false, now(), error = e.message)
        } catch (e: InputException) {
            CommandResult(c.cmdId, false, now(), error = e.message)
        } catch (e: ClientException) {
            CommandResult(c.cmdId, false, now(), error = e.message)
        }
    }

    private fun run(c: WireCommand): JObj {
        if (stopped) throw ClientException("bad_command: stopped by the user")
        val line = try { Lines.parse(c.line) } catch (e: LineError) { throw ClientException("bad_command: ${e.message}") }
        if (!line.postsInput()) return linkedMapOf("via" to "noop")
        Gate.checkMode(cfg.mode, c.mode, cfg.driveConsent, bound)?.let { throw ClientException(it) }
        if (line.isElement) return runElement(c, line)
        if (line is Line.Release && line.key == "all") {
            if (cfg.mode == Mode.DryRun) return linkedMapOf("via" to "dry-run", "planned" to listOf("release all"))
            return linkedMapOf("via" to "touch-events", "released" to releaseAll())
        }
        if (line is Line.Open) return open(line.target)
        val seqNo = c.frameSeq ?: c.seq ?: throw ClientException("no_frame_mapping")
        val mapping = frames.firstOrNull { it.first == seqNo }?.second ?: throw ClientException("no_frame_mapping")
        val acts = try { Plan.plan(line, mapping) } catch (e: LineError) { throw ClientException(e.message ?: "bad_command") }
        if (cfg.mode == Mode.DryRun) return linkedMapOf("via" to "dry-run", "planned" to acts.map { it.describe() })
        return try {
            linkedMapOf("via" to b.input.post(acts, cfg.mode))
        } catch (e: InputException) {
            val released = releaseInput()
            if (released.isNotEmpty()) log.add("released after a failed post: $released")
            throw e
        }
    }

    private fun open(name: String): JObj {
        if (cfg.mode == Mode.DryRun) return linkedMapOf("via" to "dry-run", "planned" to listOf("open"))
        val target = cfg.targetApp
        if (target != null && name.trim().lowercase() != target.trim().lowercase()) throw ClientException("off_target_app")
        return linkedMapOf("via" to b.device.openApp(name))
    }

    private fun runElement(c: WireCommand, line: Line): JObj {
        val r = c.element ?: throw ClientException("bad_command: element line without a table")
        val n = when (line) {
            is Line.PressElement -> line.n
            is Line.TypeElement -> line.n
            is Line.FocusElement -> line.n
            else -> error("not an element line")
        }
        if (n != r.n) throw ClientException("bad_command: element id differs from the table reference")
        val el = tables.firstOrNull { it.first == r.table }?.second?.firstOrNull { it.n == n } ?: throw ClientException("stale_target")
        val m = frames.peekLast()?.second ?: throw ClientException("no_frame_mapping")
        val now = ElementTable.build(b.ax.tree(m.frameW, m.frameH, m.region), m.frameW, m.frameH).elements
        fun sameLabels(e: AxElement) = e.role == el.role && e.title == el.title && e.label == el.label &&
            e.placeholder == el.placeholder && e.id == el.id
        fun near(e: AxElement, d: Int) = Math.abs(e.x - el.x) <= d && Math.abs(e.y - el.y) <= d && Math.abs(e.w - el.w) <= d && Math.abs(e.h - el.h) <= d
        val current = now.firstOrNull { sameLabels(it) && near(it, 2) }
            ?: now.filter { sameLabels(it) }.singleOrNull()
            ?: throw ClientException("stale_target")
        val action = when (line) {
            is Line.PressElement -> AxAction.Press
            is Line.FocusElement -> AxAction.Focus
            is Line.TypeElement -> AxAction.Insert(line.text)
            else -> error("not an element line")
        }
        if (current.enabled == false && action != AxAction.Focus) throw ClientException("element_disabled")
        val readBack = linkedMapOf<String, Any?>("role" to current.role, "title" to current.title, "label" to current.label)
        if (cfg.mode == Mode.DryRun) {
            val verb = when (action) { is AxAction.Press -> "press"; is AxAction.Focus -> "focus"; is AxAction.Insert -> "insert" }
            return linkedMapOf("via" to "dry-run", "planned" to listOf("ax $verb #$n"), "element" to readBack)
        }
        val via = try { b.ax.act(current, action) } catch (e: InputException) { throw ClientException(e.message ?: "ax_failed") }
        return linkedMapOf("via" to via, "element" to readBack)
    }

    fun releaseInput(): List<String> = release(true)

    private fun releaseAll(): List<String> = release(false)

    private fun release(back: Boolean): List<String> {
        if (cfg.mode.postsNothing) return emptyList()
        return try { if (back) b.input.letGo() else b.input.releaseAll() } catch (e: Exception) {
            log.add("release failed: ${e.message}"); emptyList()
        }
    }

    // ---- the user taking the phone back ----

    /** Thread-safe: the overlay, the accessibility service and the key handler post here. */
    fun postUserEvent(e: UserEvent) { userEvents.add(e) }

    /** The stop control (twice within a second kills everything; once interrupts a running turn). */
    fun stopPressed() = postUserEvent(UserEvent.Key(now(), stop = true))

    /** Applies what the user did since the last call (stop, touch); call it every loop turn, not only when commands run. */
    fun poll(): Decision = pollUser()

    private fun pollUser(): Decision {
        var strongest = Decision.Ignore
        while (true) {
            val e = userEvents.poll() ?: break
            when (onUserEvent(e)) {
                Decision.KillAll -> strongest = Decision.KillAll
                Decision.Interrupt -> if (strongest == Decision.Ignore) strongest = Decision.Interrupt
                Decision.Ignore -> Unit
            }
        }
        return strongest
    }

    fun onUserEvent(e: UserEvent): Decision {
        val interrupts = cfg.mode != Mode.Background && cfg.mode != Mode.Guide
        val busy = interrupts && (queue.isNotEmpty() || b.input.held().isNotEmpty())
        val d = arbiter.observe(e, busy)
        val scope = when (d) {
            Decision.Ignore -> return d
            Decision.Interrupt -> "user-input"
            Decision.KillAll -> { stopped = true; "escape" }
        }
        val released = releaseInput()
        wakeNs = null
        val ids = queue.map { it.cmdId }
        queue.clear()
        val at = now()
        ids.forEach { finished.add(CommandResult(it, false, at, error = "bad_command: interrupted by the user")) }
        send(Ev.INPUT_NACK, linkedMapOf("scope" to scope, "cmd_ids" to ids, "released" to released))
        sendResults()
        return d
    }

    /**
     * A new request replaces the running one. The brain refuses a second task while one runs ("busy, stop the active task
     * first"), so the running one is stopped first (same nack as the user touching the screen) and its queued commands dropped.
     */
    fun supersede() {
        val released = releaseInput()
        wakeNs = null
        val ids = queue.map { it.cmdId }
        queue.clear()
        val at = now()
        ids.forEach { finished.add(CommandResult(it, false, at, error = "bad_command: replaced by a newer request")) }
        send(Ev.INPUT_NACK, linkedMapOf("scope" to "user-input", "cmd_ids" to ids, "released" to released))
        sendResults()
    }

    /** Lets a stopped client work again (the user pressed Start after a stop). */
    fun resume() { stopped = false; arbiter.kill.reset() }

    /**
     * `client.state`: what is held and what is focused. The brain's gate asks the user before typing when the focused
     * element is unknown, so a client that can read focus must say what it is (role and name, never a value).
     */
    fun reportState() {
        val m = linkedMapOf<String, Any?>("held" to b.input.held())
        if (cfg.mode == Mode.Drive) m["drive_consent"] = cfg.driveConsent
        val f = try { b.ax.focus() } catch (_: Exception) { null }
        if (f != null) {
            val af = linkedMapOf<String, Any?>("role" to f.role, "title" to f.title)
            f.context?.let { af["context"] = it }
            lastCmdId?.let { af["after_cmd"] = it }
            m["ax_focus"] = af
        }
        send(Ev.CLIENT_STATE, m)
    }

    fun close() { releaseInput() }

    companion object {
        const val KEEP_FRAMES = 16
        const val KEEP_TABLES = 8
        const val NOT_OURS = "brain not verified: the program at the brain's address did not prove it is the brain this launch " +
            "started, so nothing was sent. Another app may hold the port; close Freefall and start it again"

        private fun closed(reason: String?) = if (reason != null) "brain closed the session: $reason" else "brain closed the session"
    }
}
