package io.freefall.app

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Process
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/** Debug-only test bench: the plain-View screen the end-to-end harness taps, types into and scrolls. */
class BenchActivity : Activity() {
    private lateinit var prefs: Prefs
    private lateinit var statusView: TextView
    private lateinit var setupView: TextView
    private lateinit var logView: TextView
    private lateinit var startButton: Button
    internal lateinit var taskBox: EditText
    internal lateinit var scroller: ScrollView
    private var recognizer: SpeechRecognizer? = null
    private val refresh: () -> Unit = { render() }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        Speaker.init(this)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(40), dp(18), dp(24)) }
        fun label(t: String, size: Float = 14f, color: Int = Color.DKGRAY) = TextView(this).apply { text = t; textSize = size; setTextColor(color); setPadding(0, dp(10), 0, dp(4)) }
        fun button(t: String, click: () -> Unit) = Button(this).apply { text = t; isAllCaps = false; setOnClickListener { click() } }

        col.addView(label("Freefall", 26f, Color.BLACK))
        statusView = label("", 16f, Color.BLACK).also { col.addView(it) }
        setupView = label("", 13f).also { col.addView(it) }

        col.addView(button("1. Turn Freefall on in Accessibility") { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) })
        col.addView(button("2. Allow display over other apps (helps opening apps)") {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        })

        col.addView(label("Model", 15f, Color.BLACK))
        val provider = EditText(this).apply { setText(prefs.provider); hint = "vendor:model, e.g. openrouter:anthropic/claude-haiku-5.5"; setSingleLine() }
        col.addView(provider)
        val keys = Prefs.VENDORS.keys.associateWith { v ->
            EditText(this).apply {
                setText(prefs.key(v)); hint = "$v API key"; setSingleLine()
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            }.also { col.addView(it) }
        }
        col.addView(label("What it may do", 15f, Color.BLACK))
        val group = RadioGroup(this)
        val plan = RadioButton(this).apply { text = "Plan only: shows what it would do, taps nothing"; id = View.generateViewId() }
        val act = RadioButton(this).apply { text = "Act on my phone (taps, types, opens apps)"; id = View.generateViewId() }
        group.addView(plan); group.addView(act); col.addView(group)
        if (prefs.mode == "drive") act.isChecked = true else plan.isChecked = true
        val consent = CheckBox(this).apply { text = "I allow Freefall to operate my phone. It asks before sends, deletes and purchases."; isChecked = prefs.driveConsent }
        col.addView(consent)
        val speak = CheckBox(this).apply { text = "Read its replies aloud"; isChecked = prefs.speak }
        col.addView(speak)
        col.addView(button("Save (restarts Freefall)") {
            prefs.provider = provider.text.toString().ifBlank { Prefs.DEFAULT_PROVIDER }
            keys.forEach { (v, box) -> prefs.setKey(v, box.text.toString()) }
            prefs.mode = if (act.isChecked) "drive" else "dry-run"
            prefs.driveConsent = consent.isChecked
            prefs.speak = speak.isChecked
            restartApp()
        })

        startButton = button("Start") {
            if (AgentController.isRunning) AgentController.shutdown(this) else startAgent()
        }
        col.addView(startButton)

        taskBox = EditText(this).apply { hint = "What should I do?"; minLines = 2; gravity = Gravity.TOP }
        col.addView(taskBox)
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(button("Send") { sendTask() }, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(button("Speak") { listen() }, LinearLayout.LayoutParams(0, -2, 1f))
        col.addView(row)
        logView = label("", 12f, Color.GRAY).also { it.setTextIsSelectable(true); col.addView(it) }

        scroller = ScrollView(this).apply { addView(col) }
        setContentView(scroller)
        AgentState.listeners.add(refresh)
        instance = this
    }

    override fun onResume() { super.onResume(); render() }
    override fun onDestroy() { if (instance === this) instance = null; AgentState.listeners.remove(refresh); recognizer?.destroy(); super.onDestroy() }

    private fun accessibilityOn(): Boolean {
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        val me = ComponentName(this, AgentAccessibilityService::class.java).flattenToString()
        return enabled.split(':').any { it.equals(me, true) }
    }

    private fun render() {
        statusView.text = "${AgentState.status}${if (AgentState.detail.isNotEmpty()) ": " + AgentState.detail else ""}"
        val acc = accessibilityOn()
        val over = Settings.canDrawOverlays(this)
        val key = prefs.hasKeyForProvider()
        setupView.text = "Accessibility: ${if (acc) "on" else "OFF (needed)"}   ·   Over other apps: ${if (over) "on" else "off"}   ·   Key for ${prefs.providerVendor()}: ${if (key) "set" else "MISSING"}"
        startButton.text = if (AgentController.isRunning) "Stop Freefall" else "Start"
        logView.text = AgentState.logText()
    }

    private fun startAgent() {
        if (!accessibilityOn()) { Toast.makeText(this, "Turn Freefall on in Accessibility first", Toast.LENGTH_LONG).show(); return }
        if (!prefs.hasKeyForProvider()) { Toast.makeText(this, "Add the API key for ${prefs.providerVendor()}", Toast.LENGTH_LONG).show(); return }
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        AgentController.start(this)
    }

    private fun sendTask() {
        val text = taskBox.text.toString().trim()
        if (text.isEmpty()) return
        if (!AgentController.isRunning) { Toast.makeText(this, "Press Start first", Toast.LENGTH_SHORT).show(); return }
        AgentController.submit(text)
        taskBox.setText("")
        // Leave the app so the agent can see and work in the screen the task is about.
        startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun listen() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 2); return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) { Toast.makeText(this, "No speech recognition on this phone", Toast.LENGTH_LONG).show(); return }
        val r = recognizer ?: SpeechRecognizer.createSpeechRecognizer(this).also { recognizer = it }
        r.setRecognitionListener(object : RecognitionListener {
            override fun onResults(results: Bundle?) {
                val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull() ?: return
                taskBox.setText(text); sendTask()
            }
            override fun onError(error: Int) { Toast.makeText(this@BenchActivity, "Did not catch that", Toast.LENGTH_SHORT).show() }
            override fun onReadyForSpeech(p: Bundle?) { Toast.makeText(this@BenchActivity, "Listening…", Toast.LENGTH_SHORT).show() }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        r.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM))
    }

    companion object { @Volatile internal var instance: BenchActivity? = null }

    /** The brain reads its model and keys once at start, so a change needs a fresh process. */
    private fun restartApp() {
        val launch = packageManager.getLaunchIntentForPackage(packageName) ?: return
        startActivity(Intent.makeRestartActivityTask(launch.component))
        Process.killProcess(Process.myPid())
    }
}
