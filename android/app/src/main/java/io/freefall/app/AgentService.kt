package io.freefall.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.IBinder
import android.os.PowerManager

/**
 * The always-on part: a foreground service that keeps the agent (and, when allowed, the microphone) alive in the
 * background. Sticky, restarted after a reboot, and shown as a media-style notification with Talk and Stop, which is
 * what a phone's status capsule picks up (a music player is shown there the same way).
 */
class AgentService : Service() {
    private var runner: AgentRunner? = null
    private var session: MediaSession? = null
    private var wake: PowerManager.WakeLock? = null
    private val onState: () -> Unit = { refresh() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Freefall", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
        if (session == null) session = MediaSession(this, "Freefall").apply { isActive = true }
        // After a reboot the system does not let a service open the microphone until the user does something: Talk fixes that.
        val mic = checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED && intent?.action != ACTION_BOOT
        val type = if (mic) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        try { startForeground(2, build(), type) } catch (_: Exception) { startForeground(2, build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) }
        if (runner == null) {
            Speaker.init(this)
            runner = AgentRunner(applicationContext, Prefs(this)).also { AgentController.attach(it); it.start() }
            AgentState.listeners.add(onState)
            wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "freefall:agent").apply { setReferenceCounted(false); acquire() }
        }
        when (intent?.action) {
            ACTION_TALK -> runner?.listenOnce()
            ACTION_STOP -> AgentController.stopAll()
            ACTION_QUIT -> { stopSelf(); return START_NOT_STICKY }
        }
        return START_STICKY
    }

    private fun action(label: String, action: String, code: Int): Notification.Action {
        val pi = PendingIntent.getForegroundService(this, code, Intent(this, AgentService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(this, android.R.drawable.ic_btn_speak_now), label, pi).build()
    }

    private fun build(): Notification {
        val st = AgentState.status
        val line = if (AgentState.detail.isNotEmpty() && AgentState.detail != st) "$st: ${AgentState.detail}" else st
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        session?.apply {
            setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, "Freefall").putString(MediaMetadata.METADATA_KEY_ARTIST, line).build())
            setPlaybackState(PlaybackState.Builder().setState(if (AgentState.running && st == "Working") PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED, 0, 1f).setActions(0).build())
        }
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Freefall")
            .setContentText(line)
            .setContentIntent(open)
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .addAction(action("Talk", ACTION_TALK, 1))
            .addAction(action("Stop", ACTION_STOP, 2))
            .setStyle(Notification.MediaStyle().setMediaSession(session?.sessionToken).setShowActionsInCompactView(0, 1))
            .build()
    }

    private fun refresh() { getSystemService(NotificationManager::class.java).notify(2, build()) }

    override fun onTaskRemoved(rootIntent: Intent?) { /* swiping the app away does not end the agent */ }

    override fun onDestroy() {
        AgentState.listeners.remove(onState)
        runner?.shutdown(); runner = null; AgentController.detach()
        session?.release(); session = null
        wake?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    companion object {
        const val CHANNEL = "freefall-agent"
        const val ACTION_TALK = "io.freefall.TALK"
        const val ACTION_STOP = "io.freefall.STOP"
        const val ACTION_QUIT = "io.freefall.QUIT"
        const val ACTION_BOOT = "io.freefall.BOOT"
    }
}
