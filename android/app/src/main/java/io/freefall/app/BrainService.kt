package io.freefall.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.util.Log
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import kotlin.concurrent.thread

/** Runs the upstream Python brain on-device: ws://127.0.0.1:8765/v1/session. */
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
            thread(name = "freefall-brain", isDaemon = true) {
                try {
                    if (!Python.isStarted()) Python.start(AndroidPlatform(this))
                    Python.getInstance().getModule("android_entry")
                        .callAttr("serve", filesDir.absolutePath, PORT)
                } catch (t: Throwable) {
                    Log.e(TAG, "brain stopped", t)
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
    }
}
