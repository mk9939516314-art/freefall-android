package io.freefall.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Starts the agent after a reboot (when hands-free is on), so it is there 24 x 7 without opening the app. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        if (i.action != Intent.ACTION_BOOT_COMPLETED && i.action != "android.intent.action.QUICKBOOT_POWERON") return
        if (!Prefs(ctx).handsFree) return
        try { ctx.startForegroundService(Intent(ctx, AgentService::class.java).setAction(AgentService.ACTION_BOOT)) } catch (_: Exception) {}
    }
}
