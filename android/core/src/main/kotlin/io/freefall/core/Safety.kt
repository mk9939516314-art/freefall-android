package io.freefall.core

/** Modes on the wire: dry-run plans and posts nothing, guide only points, background acts through
 *  accessibility in one app, drive acts anywhere (needs consent). */
enum class Mode(val wire: String) {
    DryRun("dry-run"), Background("background"), Drive("drive"), Guide("guide");

    val postsNothing: Boolean get() = this == DryRun || this == Guide

    companion object { fun parse(s: String?): Mode? = entries.firstOrNull { it.wire == s } }
}

enum class ConfirmPolicy { Deny, Approve }

/** The user stops everything: Android has no Esc key, so the stop button, a volume-key chord or
 *  two quick taps on the overlay call [onEscape] (the same "twice within a second" rule). */
class KillSwitch(private val windowS: Double = 1.0) {
    private var lastEscape: Double? = null
    var reason: String? = null
        private set

    val stopped: Boolean get() = reason != null

    fun onEscape(t: Double): Boolean {
        val last = lastEscape
        if (last != null && t - last >= 0.0 && t - last <= windowS) {
            trigger("Stop pressed twice")
            lastEscape = null
            return true
        }
        lastEscape = t
        return false
    }

    fun trigger(why: String) { if (reason == null) reason = why }
    fun reset() { reason = null; lastEscape = null }
}

/** What the user did on the phone while the agent works. */
sealed class UserEvent(open val t: Double, open val agent: Boolean) {
    /** A key (volume, back, power) or the overlay stop control. [stop] marks the escape equivalent. */
    data class Key(override val t: Double, val stop: Boolean, override val agent: Boolean = false) : UserEvent(t, agent)
    data class Touch(override val t: Double, override val agent: Boolean = false) : UserEvent(t, agent)
    data class Move(override val t: Double, override val agent: Boolean = false) : UserEvent(t, agent)
    data class Scroll(override val t: Double, override val agent: Boolean = false) : UserEvent(t, agent)
}

enum class Decision { Ignore, Interrupt, KillAll }

/** Tells the user from the agent. Events the agent posted itself ([UserEvent.agent]) never
 *  interrupt. A real touch, key or scroll while the agent is busy hands the phone back. */
class InputArbiter {
    val kill = KillSwitch()
    private val moves = ArrayList<Double>()

    fun observe(e: UserEvent, agentBusy: Boolean): Decision {
        if (e.agent) return Decision.Ignore
        if (e is UserEvent.Key && e.stop) {
            if (kill.onEscape(e.t)) return Decision.KillAll
            return if (agentBusy) Decision.Interrupt else Decision.Ignore
        }
        if (!agentBusy) return Decision.Ignore
        return when (e) {
            is UserEvent.Key, is UserEvent.Touch, is UserEvent.Scroll -> Decision.Interrupt
            is UserEvent.Move -> {
                moves.removeAll { e.t - it > 0.25 }
                moves.add(e.t)
                if (moves.size >= 3) Decision.Interrupt else Decision.Ignore
            }
        }
    }
}

object Gate {
    /** The mode a command line may run in, given the session's. Same rules as the desktop clients. */
    fun checkMode(session: Mode, cmd: Mode?, driveConsent: Boolean, bound: Boolean): String? {
        if (cmd != null && cmd != session) return "bad_command: mode ${cmd.wire} in a ${session.wire} session"
        return when (session) {
            Mode.DryRun -> null
            Mode.Guide -> "bad_command: guide mode never acts"
            Mode.Background -> if (!bound) "no_target_app" else null
            Mode.Drive -> if (!driveConsent) "bad_command: drive needs consent" else null
        }
    }
}
