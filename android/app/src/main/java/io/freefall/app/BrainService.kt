package io.freefall.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.system.Os
import android.util.Log
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import io.freefall.core.Owner
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.concurrent.thread

/** Runs the upstream Python brain on-device at ws://127.0.0.1:8765/v1/session, owner-token protected. */
class BrainService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Freefall", NotificationManager.IMPORTANCE_LOW))
        val note = Notification.Builder(this, CHANNEL)
            .setContentTitle("Freefall brain running")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .build()
        startForeground(1, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        if (!started) {
            started = true
            val token = Owner.newToken()
            ownerToken = token
            // Only the app's own process can read this; the brain checks it before serving anyone.
            Os.setenv("FREEFALL_OWNER_TOKEN", token, true)
            if ((applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
                // Debug builds only: lets the CI harness (run-as) act as the app against the brain.
                File(filesDir, "owner_token").writeText(token)
            }
            val prefs = Prefs(this)
            val provider = prefs.provider
            thread(name = "freefall-brain", isDaemon = true) {
                try {
                    if (!Python.isStarted()) Python.start(AndroidPlatform(this))
                    val mod = Python.getInstance().getModule("android_entry")
                    prefs.brainEnv().forEach { (k, v) -> mod.callAttr("set_env", k, v) }
                    mod.callAttr("serve", filesDir.absolutePath, PORT, provider)
                } catch (t: Throwable) {
                    Log.e(TAG, "brain stopped", t)
                    AgentState.log("brain stopped: ${t.message}")
                    started = false
                }
            }
        }
        return START_STICKY
    }

    companion object {
        const val TAG = "FreefallBrain"
        const val CHANNEL = "freefall"
        const val PORT = 8765
        @Volatile var started = false
        @Volatile var ownerToken: String? = null

        fun ensureStarted(ctx: Context) {
            if (!started) ctx.startForegroundService(Intent(ctx, BrainService::class.java))
        }

        /** Waits until the brain accepts connections (the first start loads Python and takes a few seconds). */
        fun waitUntilListening(timeoutMs: Long): Boolean {
            val end = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < end) {
                try { Socket().use { it.connect(InetSocketAddress("127.0.0.1", PORT), 300); return true } } catch (_: Exception) { Thread.sleep(300) }
            }
            return false
        }

        fun push(key: String, value: String) {
            if (!Python.isStarted()) return
            Python.getInstance().getModule("android_entry").callAttr("set_env", key, value)
        }
    }
}
