package io.freefall.core

/** Event names of protocol v1 (protocol/freefall-protocol.v1.json). */
object Ev {
    const val SESSION_CREATE = "session.create"
    const val INPUT_TEXT_APPEND = "input.text.append"
    const val INPUT_AUDIO_END = "input.audio.end"
    const val COMMAND_RESULTS = "computer.command.results"
    const val INPUT_NACK = "computer.input.nack"
    const val TASK_ACTIVATE = "task.activate"
    const val TASK_DISMISS = "task.dismiss"
    const val TASK_FINISH = "task.finish"
    const val CONFIRM_REPLY = "confirm.reply"
    const val CLIENT_STATE = "client.state"
    const val FRAME_META = "media.frame.meta"
    const val LIVE_START = "live.start"
    const val LIVE_STOP = "live.stop"
    const val AX_RESULT = "ax.result"
    const val AX_ELEMENTS = "ax.elements"

    const val SESSION_CREATED = "session.created"
    const val LABEL_UPDATED = "computer.label.updated"
    const val COMMANDS = "computer.commands"
    const val SAFETY_STARTED = "computer.safety.started"
    const val SAFETY_FINISHED = "computer.safety.finished"
    const val CONFIRM_REQUEST = "confirm.request"
    const val INK_DRAW = "ink.draw"
    const val SAY = "say"
    const val TASK_UPDATED = "task.updated"
    const val ERROR = "error"
    const val LIVE_STATE = "live.state"
    const val LIVE_TRANSCRIPT = "live.transcript"
    const val AX_QUERY = "ax.query"
}

object Wire {
    const val SESSION_PATH = "/v1/session"
    const val DEFAULT_BRAIN_URL = "ws://127.0.0.1:8765/v1/session"
    const val CAP_AX_QUERY = "ax.query"
    const val CAP_AX_ELEMENTS = "ax.elements"
}

data class DisplayInfo(val id: Int, val widthPt: Double, val heightPt: Double, val scale: Double, val origin: List<Double> = listOf(0.0, 0.0)) {
    fun toJson(): JObj = linkedMapOf("id" to id, "width_pt" to widthPt, "height_pt" to heightPt, "scale" to scale, "origin" to origin)
}

/** One numbered entry of the element table the brain can press, type into or focus. */
data class AxElement(
    val n: Int? = null,
    val role: String,
    val title: String? = null,
    val label: String? = null,
    val placeholder: String? = null,
    val id: String? = null,
    val value: String? = null,
    val enabled: Boolean? = null,
    val dialog: String? = null,
    val x: Int, val y: Int, val w: Int, val h: Int,
) {
    fun toJson(): JObj {
        val m = LinkedHashMap<String, Any?>()
        n?.let { m["n"] = it }
        m["role"] = role
        title?.let { m["title"] = it }
        label?.let { m["label"] = it }
        placeholder?.let { m["placeholder"] = it }
        id?.let { m["id"] = it }
        value?.let { m["value"] = it }
        enabled?.let { m["enabled"] = it }
        dialog?.let { m["dialog"] = it }
        m["x"] = x; m["y"] = y; m["w"] = w; m["h"] = h
        return m
    }

    companion object {
        fun from(o: JObj) = AxElement(
            o.int("n"), o.str("role") ?: "", o.str("title"), o.str("label"), o.str("placeholder"), o.str("id"),
            o.str("value"), o.bool("enabled"), o.str("dialog"),
            o.int("x") ?: 0, o.int("y") ?: 0, o.int("w") ?: 0, o.int("h") ?: 0,
        )
    }
}

/** What the focused element is, for the brain's safety gate: its role and name, never its value. */
data class AxFocus(val role: String, val title: String, val context: String? = null)

data class ElementRef(val table: String, val n: Int)

data class WireCommand(
    val cmdId: String,
    val line: String,
    val seq: Long? = null,
    val frameSeq: Long? = null,
    val mode: Mode? = null,
    val element: ElementRef? = null,
)

data class CommandResult(val cmdId: String, val ok: Boolean, val at: Double, val error: String? = null, val observed: JObj? = null) {
    fun toJson(): JObj {
        val m = LinkedHashMap<String, Any?>()
        m["cmd_id"] = cmdId; m["ok"] = ok; m["at"] = at
        error?.let { m["error"] = it }
        observed?.let { m["observed"] = it }
        return m
    }
}

sealed class BrainEvent {
    data class SessionCreated(val session: String, val brain: String, val provider: String?, val ownerProof: String?) : BrainEvent()
    data class Commands(val cmds: List<WireCommand>, val turn: String?, val frameSeq: Long?) : BrainEvent()
    data class Label(val label: String, val detail: String?) : BrainEvent()
    data class Say(val text: String) : BrainEvent()
    data class Error(val code: String, val message: String, val speechFallback: Boolean = false) : BrainEvent()
    data class ConfirmRequest(val confirmId: String, val cmdId: String?, val summary: String, val countdownS: Double) : BrainEvent()
    data class AxQuery(val queryId: String) : BrainEvent()
    data class TaskUpdated(val taskId: String, val state: String, val title: String) : BrainEvent()
    data class Other(val type: String, val data: JObj) : BrainEvent()
}

object Protocol {
    fun encode(kind: String, session: String?, ts: Double, id: Long, data: Any?): String {
        val env = LinkedHashMap<String, Any?>()
        env["type"] = kind
        env["id"] = "evt_%016x".format(id)
        if (session != null) env["session"] = session
        env["ts"] = ts
        env["data"] = data
        return Json.stringify(env)
    }

    fun parseEvent(text: String): BrainEvent {
        val env = Json.parse(text).obj() ?: throw JsonException("event is not an object")
        val type = env.str("type") ?: throw JsonException("event without type")
        val d = env["data"].obj() ?: emptyMap()
        return when (type) {
            Ev.SESSION_CREATED -> BrainEvent.SessionCreated(
                d.str("session") ?: throw JsonException("session.created without session"),
                d.str("brain") ?: "", d.str("provider"), d.str("owner_proof"),
            )
            Ev.COMMANDS -> BrainEvent.Commands(
                (d["cmds"].list() ?: emptyList()).mapNotNull { it.obj()?.let(::command) },
                d.str("turn"), d.long("frame_seq"),
            )
            Ev.LABEL_UPDATED -> BrainEvent.Label(d.str("label") ?: "", d.str("detail"))
            Ev.SAY -> BrainEvent.Say(d.str("text") ?: "")
            Ev.ERROR -> BrainEvent.Error(d.str("code") ?: "error", d.str("message") ?: "", d.bool("speech_fallback") == true)
            Ev.CONFIRM_REQUEST -> BrainEvent.ConfirmRequest(
                d.str("confirm_id") ?: "", d.str("cmd_id"), d.str("summary") ?: "", d.dbl("countdown_s") ?: 0.0,
            )
            Ev.AX_QUERY -> BrainEvent.AxQuery(d.str("query_id") ?: "")
            Ev.TASK_UPDATED -> BrainEvent.TaskUpdated(d["task_id"]?.toString() ?: "", d.str("state") ?: "", d.str("title") ?: "")
            else -> BrainEvent.Other(type, d)
        }
    }

    private fun command(o: JObj): WireCommand? {
        val id = o.str("cmd_id") ?: return null
        val line = o.str("line") ?: return null
        val el = o["element"].obj()
        return WireCommand(
            id, line, o.long("seq"), o.long("frame_seq"), Mode.parse(o.str("mode")),
            el?.let { e -> e.str("table")?.let { t -> e.int("n")?.let { n -> ElementRef(t, n) } } },
        )
    }

    fun sessionCreate(
        client: String, displays: List<DisplayInfo>, modes: List<Mode>, mode: Mode, inputBackend: String,
        capabilities: List<String>, driveConsent: Boolean?, platform: String?, ownerNonce: String?, ownerProof: String?,
    ): JObj {
        val m = LinkedHashMap<String, Any?>()
        m["client"] = client
        m["displays"] = displays.map { it.toJson() }
        m["modes"] = modes.map { it.wire }
        m["mode"] = mode.wire
        m["input_backend"] = inputBackend
        m["capabilities"] = capabilities
        driveConsent?.let { m["drive_consent"] = it }
        platform?.let { m["platform"] = it }
        ownerNonce?.let { m["owner_nonce"] = it }
        ownerProof?.let { m["owner_proof"] = it }
        return m
    }
}
