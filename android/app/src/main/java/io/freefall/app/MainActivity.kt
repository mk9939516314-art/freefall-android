package io.freefall.app

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Process
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.platform.LocalLifecycleOwner
import io.freefall.app.ui.ActivityScreen
import io.freefall.app.ui.BottomBar
import io.freefall.app.ui.FreefallTheme
import io.freefall.app.ui.HomeScreen
import io.freefall.app.ui.Host
import io.freefall.app.ui.ModelsScreen
import io.freefall.app.ui.pal

/** The app. All screens live in ui/; this class owns what needs an Activity: permissions, speech, restart. */
class MainActivity : ComponentActivity(), Host {
    private var recognizer: SpeechRecognizer? = null
    private lateinit var prefs: Prefs

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        Speaker.init(this)
        val host = this
        setContent {
            FreefallTheme(dark = isSystemInDarkTheme()) {
                var tick by remember { mutableIntStateOf(0) }
                var tab by remember { mutableIntStateOf(0) }
                val owner = LocalLifecycleOwner.current
                DisposableEffect(owner) {
                    val change: () -> Unit = { tick++ }
                    AgentState.listeners.add(change)
                    val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) tick++ else Unit }
                    owner.lifecycle.addObserver(obs)
                    onDispose { AgentState.listeners.remove(change); owner.lifecycle.removeObserver(obs) }
                }
                Column(Modifier.fillMaxSize().background(pal.bg).windowInsetsPadding(WindowInsets.systemBars)) {
                    Box(Modifier.weight(1f)) {
                        when (tab) {
                            0 -> HomeScreen(prefs, host, tick)
                            1 -> ModelsScreen(prefs, host, tick)
                            else -> ActivityScreen(tick)
                        }
                    }
                    BottomBar(tab) { tab = it }
                }
            }
        }
    }

    override fun onStart() { super.onStart(); AgentState.appVisible = true; AgentState.update() }
    override fun onStop() { AgentState.appVisible = false; AgentState.update(); super.onStop() }

    override fun onDestroy() { recognizer?.destroy(); super.onDestroy() }

    override fun accessibilityOn(): Boolean {
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        val me = ComponentName(this, AgentAccessibilityService::class.java).flattenToString()
        return enabled.split(':').any { it.equals(me, true) }
    }

    override fun overlayOn(): Boolean = Settings.canDrawOverlays(this)
    override fun openAccessibility() { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
    override fun openOverlay() { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))) }

    override fun startAgent() {
        if (!accessibilityOn()) { toast("Turn Freefall on in Accessibility first"); return }
        if (!prefs.hasKeyForProvider()) { toast("Add a model key under Models"); return }
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        AgentController.start(this)
    }

    override fun stopSession() { AgentController.shutdown(this) }

    override fun listen(onText: (String) -> Unit) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) { requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 2); return }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) { toast("No speech recognition on this phone"); return }
        val r = recognizer ?: SpeechRecognizer.createSpeechRecognizer(this).also { recognizer = it }
        r.setRecognitionListener(object : RecognitionListener {
            override fun onResults(results: Bundle?) {
                results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let(onText)
            }
            override fun onError(error: Int) { toast("Didn't catch that") }
            override fun onReadyForSpeech(p: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        r.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM))
    }

    /** Hands the screen to whatever the task is about. */
    override fun leaveApp() { startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }

    /** The brain reads its main model once at start, so a change there needs a fresh process. */
    override fun restartApp() {
        val launch = packageManager.getLaunchIntentForPackage(packageName) ?: return
        startActivity(Intent.makeRestartActivityTask(launch.component))
        Process.killProcess(Process.myPid())
    }

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_SHORT).show()
}
