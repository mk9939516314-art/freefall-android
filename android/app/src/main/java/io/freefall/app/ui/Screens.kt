package io.freefall.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import io.freefall.app.AgentController
import io.freefall.app.AgentState
import io.freefall.app.Prefs

/** What the screens need from the activity: permissions, speech, process restart. */
interface Host {
    fun accessibilityOn(): Boolean
    fun overlayOn(): Boolean
    fun openAccessibility()
    fun openOverlay()
    fun startAgent()
    fun stopSession()
    fun talk()
    fun setHandsFree(on: Boolean)
    fun batteryOn(): Boolean
    fun openBattery()
    fun leaveApp()
    fun restartApp()
}

private fun moodOf(running: Boolean, status: String): OrbMood = when {
    !running -> OrbMood.Idle
    status.startsWith("Ready") || status == "Done" -> OrbMood.Ready
    status == "Working" || status.startsWith("Starting") -> OrbMood.Working
    status.startsWith("Needs") -> OrbMood.NeedsOk
    status == "Problem" -> OrbMood.Problem
    status == "Stopped" -> OrbMood.Stopped
    else -> OrbMood.Ready
}

@Composable
fun HomeScreen(prefs: Prefs, host: Host, tick: Int) {
    val p = pal
    val running = AgentState.running
    val status = AgentState.status
    val detail = AgentState.detail
    val mood = if (running && AgentState.listening) OrbMood.Working else moodOf(running, status)
    var handsFree by remember { mutableStateOf(prefs.handsFree) }
    val acc = host.accessibilityOn()
    val hasKey = prefs.hasKeyForProvider()
    var mode by remember { mutableStateOf(if (prefs.mode == "drive" && prefs.driveConsent) 1 else 0) }
    var askConsent by remember { mutableStateOf(false) }
    var text by remember { mutableStateOf("") }
    val working = running && mood == OrbMood.Working

    Column(Modifier.fillMaxSize().imePadding().padding(horizontal = Space.xl), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth().padding(top = Space.l), verticalAlignment = Alignment.CenterVertically) {
            Text("Freefall", Type.headline, Modifier.weight(1f))
            if (running) Chip(if (handsFree) "Hands-free on" else "Hands-free off", selected = handsFree, onClick = { handsFree = !handsFree; host.setHandsFree(handsFree) })
            if (running) HGap(8.dp)
            if (running) Chip("End", onClick = { host.stopSession() })
        }
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
            Gap(Space.xl)
            Orb(mood)
            Gap(Space.l)
            val (headline, sub) = when {
                !running && !(acc && hasKey) -> "Almost ready" to "Two quick steps, then it works on its own."
                !running -> "Ready when you are" to "Start Freefall, then tell it what to do."
                AgentState.listening -> "Listening" to "Go ahead, I'm listening."
                status.startsWith("Starting") -> "Waking up" to "Loading the brain on your phone."
                status == "Working" -> "Working" to (if (detail.isEmpty() || detail == "Working") "Planning the next step." else detail)
                status.startsWith("Needs") -> "Needs your OK" to detail
                status == "Done" -> "Done" to detail
                status == "Stopped" -> "Stopped" to "Nothing else will run."
                status == "Problem" -> "That didn't work" to detail
                else -> "Ready" to "Tell me what to do."
            }
            Text(headline, Type.largeTitle, Modifier.fillMaxWidth(), color = p.text, maxLines = 2)
            Gap(Space.xs)
            Text(sub, Type.body, Modifier.fillMaxWidth(), color = p.text2, maxLines = 3)
            if (!running && !(acc && hasKey)) {
                Gap(Space.xl)
                Card {
                    CheckRow(acc, "Let Freefall see and tap", "Turn Freefall on in Accessibility", host::openAccessibility)
                    Hairline()
                    CheckRow(hasKey, "Add a model key", "Paste your keys under Models", null)
                    Hairline()
                    CheckRow(host.overlayOn(), "Open apps by name", "Allow display over other apps (recommended)", host::openOverlay)
                    Hairline()
                    CheckRow(host.batteryOn(), "Keep running 24 x 7", "Turn off battery optimisation for Freefall", host::openBattery)
                }
            }
            Gap(Space.xl)
        }
        Segmented(listOf("Plan only", "Act"), mode, { i ->
            if (i == 1 && !prefs.driveConsent) askConsent = true else { mode = i; prefs.mode = if (i == 1) "drive" else "dry-run"; if (running) host.restartSession() }
        })
        Gap(Space.m)
        if (!running) {
            PillButton("Start Freefall", enabled = acc && hasKey, modifier = Modifier.fillMaxWidth(), onClick = host::startAgent)
        } else {
            Composer(text, { text = it }, working, host,
                onSend = { if (text.isNotBlank()) { AgentController.submit(text.trim()); text = ""; host.leaveApp() } },
                onStop = { AgentController.stopAll() })
        }
        Gap(Space.l)
    }

    if (askConsent) ConsentDialog(
        onDeny = { askConsent = false },
        onAllow = { prefs.driveConsent = true; prefs.mode = "drive"; mode = 1; askConsent = false; if (running) host.restartSession() },
    )
}

private fun Host.restartSession() { stopSession(); android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ startAgent() }, 900) }

@Composable
private fun Composer(text: String, onText: (String) -> Unit, working: Boolean, host: Host, onSend: () -> Unit, onStop: () -> Unit) {
    val p = pal
    val shape = RoundedCornerShape(30.dp)
    Row(
        Modifier.fillMaxWidth().clip(shape).background(p.surface).border(0.5.dp, p.hairline, shape).padding(4.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        IconButton(Icon.Mic, "Speak a task", if (AgentState.micOn) p.accent else p.text2) { host.talk() }
        Box(Modifier.weight(1f).heightIn(min = 48.dp).padding(vertical = 12.dp), contentAlignment = Alignment.CenterStart) {
            val style = Type.body.copy(color = p.text)
            if (text.isEmpty()) Text("Tell Freefall what to do", style, color = p.text3)
            BasicTextField(text, onText, Modifier.fillMaxWidth(), textStyle = style, cursorBrush = SolidColor(p.accent), maxLines = 4)
        }
        if (working) IconButton(Icon.Stop, "Stop", p.bad, p.bad.copy(alpha = 0.16f), onClick = onStop)
        else IconButton(Icon.Send, "Send", p.onAccent, if (text.isNotBlank()) p.accent else p.text3.copy(alpha = 0.4f), enabled = text.isNotBlank(), onClick = onSend)
    }
}

@Composable
private fun ConsentDialog(onDeny: () -> Unit, onAllow: () -> Unit) {
    val p = pal
    Dialog(onDismissRequest = onDeny) {
        Column(Modifier.clip(RoundedCornerShape(28.dp)).background(p.surface).border(0.5.dp, p.hairline, RoundedCornerShape(28.dp)).padding(Space.xl)) {
            Text("Let Freefall use your phone?", Type.title)
            Gap(Space.m)
            Text("In Act mode it can tap, type, scroll and open apps for you.", Type.body, color = p.text2)
            Gap(Space.m)
            for (line in listOf("It asks first before sending, deleting or buying.", "Touch the screen, press Stop, or press both volume keys and it stops at once.", "Password fields are never read.")) {
                Row(Modifier.padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    StatusDot(p.good, 6.dp); Text(line, Type.callout, color = p.text)
                }
            }
            Gap(Space.xl)
            PillButton("Allow", modifier = Modifier.fillMaxWidth(), onClick = onAllow)
            Gap(Space.s)
            PillButton("Not now", ButtonStyle.Secondary, modifier = Modifier.fillMaxWidth(), onClick = onDeny)
        }
    }
}

// ---------------------------------------------------------------------------------- models

private val PRESETS = listOf(
    "Gemini Flash-Lite" to "gemini:gemini-3.1-flash-lite",
    "Groq Qwen 3.8" to "groq:qwen/qwen3.8-27b",
    "Claude Haiku (OpenRouter)" to "openrouter:anthropic/claude-haiku-5.5",
)

private fun nameOf(spec: String) = PRESETS.firstOrNull { it.second == spec }?.first ?: spec

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ModelsScreen(prefs: Prefs, host: Host, tick: Int) {
    val p = pal
    var primary by remember { mutableStateOf(prefs.provider) }
    val chain = remember { mutableStateListOf<String>().also { it.addAll(prefs.fallbacks.split(',').map(String::trim).filter(String::isNotEmpty)) } }
    var paste by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    var version by remember { mutableStateOf(0) }

    Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = Space.l)) {
        Gap(Space.l)
        Text("Models", Type.largeTitle, Modifier.padding(start = Space.xs))
        Text("If one runs out of quota or goes down, the next one takes over.", Type.callout, Modifier.padding(start = Space.xs, top = Space.xs), color = p.text2)

        SectionLabel("Main model")
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            PRESETS.forEach { (label, spec) -> Chip(label, selected = primary == spec) { primary = spec; chain.remove(spec) } }
        }
        Gap(Space.s)
        Field(primary, { primary = it.trim() }, "vendor:model")

        SectionLabel("Then, in order")
        Card {
            if (chain.isEmpty()) Text("No backups. Add one below.", Type.callout, Modifier.padding(Space.l), color = p.text2)
            chain.forEachIndexed { i, spec ->
                if (i > 0) Hairline()
                val vendor = spec.substringBefore(':')
                Row(Modifier.fillMaxWidth().padding(start = Space.l, end = Space.xs, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("${i + 1}", Type.caption, Modifier.width(26.dp), color = p.text3)
                    Column(Modifier.weight(1f)) {
                        Text(nameOf(spec), Type.headline, maxLines = 1)
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            val ok = prefs.key(vendor).isNotEmpty()
                            StatusDot(if (ok) p.good else p.warn, 6.dp)
                            Text(if (ok) "Key saved" else "No key yet", Type.caption, color = p.text2)
                        }
                    }
                    IconButton(Icon.Up, "Move up", p.text2, enabled = i > 0) { chain.add(i - 1, chain.removeAt(i)) }
                    IconButton(Icon.Down, "Move down", p.text2, enabled = i < chain.lastIndex) { chain.add(i + 1, chain.removeAt(i)) }
                    IconButton(Icon.Close, "Remove", p.text2) { chain.removeAt(i) }
                }
            }
        }
        val addable = PRESETS.filter { it.second != primary && it.second !in chain }
        if (addable.isNotEmpty()) {
            Gap(Space.m)
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                addable.forEach { (label, spec) -> Chip("+ $label") { chain.add(spec) } }
            }
        }

        SectionLabel("Keys")
        Field(paste, { paste = it }, "Paste your keys here, any format", minLines = 3, maxLines = 6, mono = true)
        Gap(Space.s)
        PillButton("Import keys", ButtonStyle.Secondary, enabled = paste.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
            val got = prefs.importKeys(paste)
            note = if (got.isEmpty()) "No keys found in that text." else "Saved: ${got.joinToString(", ")}."
            if (got.isNotEmpty()) paste = ""
            version++
        }
        if (note.isNotEmpty()) Text(note, Type.callout, Modifier.padding(top = Space.s, start = Space.xs), color = p.text2)
        Gap(Space.m)
        Card {
            Prefs.VENDORS.keys.forEachIndexed { i, v ->
                if (i > 0) Hairline()
                val key = prefs.key(v)
                Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = Space.l), verticalAlignment = Alignment.CenterVertically) {
                    StatusDot(if (key.isNotEmpty()) p.good else p.text3)
                    HGap(12.dp)
                    Text(v.replaceFirstChar { it.uppercase() }, Type.headline, Modifier.weight(1f))
                    Text(if (key.isNotEmpty()) "••••" + key.takeLast(4) else "Not set", Type.callout, color = p.text2)
                    if (key.isNotEmpty()) IconButton(Icon.Close, "Remove $v key", p.text2) { prefs.setKey(v, ""); version++ }
                }
            }
        }

        Gap(Space.xl)
        PillButton("Save and restart", modifier = Modifier.fillMaxWidth()) {
            prefs.provider = primary.ifBlank { Prefs.DEFAULT_PROVIDER }
            prefs.fallbacks = chain.joinToString(",")
            host.restartApp()
        }
        Text("Keys stay encrypted on this phone and go only to the company you picked.", Type.caption, Modifier.fillMaxWidth().padding(top = Space.m, bottom = Space.xxl), color = p.text3)
    }
}

// ---------------------------------------------------------------------------------- activity

@Composable
fun ActivityScreen(tick: Int) {
    val p = pal
    val clipboard = LocalClipboardManager.current
    val lines = AgentState.logText().lines().filter { it.isNotBlank() }.asReversed()
    Column(Modifier.fillMaxSize().padding(horizontal = Space.l)) {
        Gap(Space.l)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Activity", Type.largeTitle, Modifier.weight(1f).padding(start = Space.xs))
            if (lines.isNotEmpty()) Chip("Copy") { clipboard.setText(AnnotatedString(lines.asReversed().joinToString("\n"))) }
        }
        Gap(Space.m)
        if (lines.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("Nothing yet. What Freefall does will show up here.", Type.body, color = p.text2, modifier = Modifier.padding(Space.xxl))
            }
        } else {
            Card(Modifier.weight(1f, fill = false)) {
                LazyColumn(Modifier.fillMaxWidth()) {
                    items(lines) { line ->
                        val tone = when {
                            line.startsWith("failed") || line.contains("problem", true) || line.contains("error", true) -> p.bad
                            line.startsWith("ran") -> p.good
                            line.startsWith("agent:") -> p.text
                            else -> p.text2
                        }
                        Text(line, Type.mono, Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = 7.dp), color = tone)
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------------- shell

@Composable
fun BottomBar(selected: Int, onSelect: (Int) -> Unit) {
    val p = pal
    Column(Modifier.background(p.bg)) {
        Hairline()
        Row(Modifier.fillMaxWidth().heightIn(min = 64.dp)) {
            listOf(Icon.Home to "Home", Icon.Models to "Models", Icon.Activity to "Activity").forEachIndexed { i, (icon, label) ->
                val on = i == selected
                Column(
                    Modifier.weight(1f).heightIn(min = 64.dp).pressable(label, role = androidx.compose.ui.semantics.Role.Tab) { onSelect(i) },
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
                ) {
                    Glyph(icon, if (on) p.accent else p.text3, 24.dp)
                    Gap(3.dp)
                    Text(label, Type.caption.copy(fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium, textAlign = TextAlign.Center), color = if (on) p.accent else p.text3)
                }
            }
        }
    }
}
