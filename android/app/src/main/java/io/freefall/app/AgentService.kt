package io.freefall.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder

/** Foreground service that keeps the agent session alive while the app is in the background. */
class AgentService : Service() {
    private var runner: AgentRunner? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("freefall-agent", "Freefall agent", NotificationManager.IMPORTANCE_LOW))
        val note = Notification.Builder(this, "freefall-agent")
            .setContentTitle("Freefall is ready")
            .setContentText("Open the app to give it a task. Volume up and down together stop it.")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .build()
        startForeground(2, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        if (runner == null) {
            Speaker.init(this)
            runner = AgentRunner(applicationContext, Prefs(this)).also { AgentController.attach(it); it.start() }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        runner?.shutdown(); runner = null; AgentController.detach()
        super.onDestroy()
    }
}
