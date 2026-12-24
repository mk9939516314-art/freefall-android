package io.freefall.app

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Settings
import android.view.KeyEvent
import io.freefall.core.AppRef
import io.freefall.core.FastAction
import io.freefall.core.FastEnv
import io.freefall.core.FastResult
import java.net.URLEncoder
import java.util.Calendar

/**
 * Does what the fast lane understood, with Android's own APIs and intents: no model, no screen reading, so it is
 * immediate and does not depend on how an app's screen looks. The actions follow the RedshotAI Executor.
 */
class FastExecutor(private val ctx: Context, private val setHandsFree: (Boolean) -> Unit, private val stopTask: () -> Unit) {
    private val pm = ctx.packageManager
    private val audio = ctx.getSystemService(AudioManager::class.java)
    private var torchOn = false

    fun env(): FastEnv {
        val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(main, 0).map { AppRef(it.loadLabel(pm).toString(), it.activityInfo.packageName) }.distinctBy { it.pkg }
        val now = Calendar.getInstance()
        val bat = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = bat?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = bat?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val status = bat?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        return FastEnv(
            apps, { name -> contactNumber(name) != null }, now.get(Calendar.HOUR_OF_DAY), now.get(Calendar.MINUTE),
            if (level >= 0) level * 100 / scale else null, status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL,
        )
    }

    private fun launch(i: Intent) {
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        (AgentAccessibilityService.instance ?: ctx).startActivity(i)
    }

    /** Runs the actions. Returns a follow-up request for the brain when the fast lane only got part of the way (a song search). */
    fun run(r: FastResult): String? {
        var followUp: String? = null
        for (a in r.actions) when (a) {
            is FastAction.OpenApp -> launch(pm.getLaunchIntentForPackage(a.app.pkg) ?: return null)
            is FastAction.Timer -> launch(Intent(AlarmClock.ACTION_SET_TIMER).putExtra(AlarmClock.EXTRA_LENGTH, a.seconds).putExtra(AlarmClock.EXTRA_MESSAGE, "Freefall").putExtra(AlarmClock.EXTRA_SKIP_UI, true))
            is FastAction.Call -> call(a.number)
            is FastAction.CallContact -> contactNumber(a.name)?.let(::call)
            is FastAction.Torch -> torch(a.on)
            is FastAction.Volume -> repeat(2) { audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, if (a.up) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER, if (it == 1) AudioManager.FLAG_SHOW_UI else 0) }
            is FastAction.Media -> media(a.name)
            is FastAction.Global -> global(a.name)
            is FastAction.Scroll -> scroll(a.up)
            is FastAction.Settings -> launch(Intent(when (a.page) { "wifi" -> Settings.ACTION_WIFI_SETTINGS; "bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS; else -> "android.settings.TETHER_SETTINGS" }))
            is FastAction.Play -> followUp = play(a)
            is FastAction.HandsFree -> setHandsFree(a.on)
            FastAction.StopTask -> stopTask()
        }
        return followUp
    }

    private fun call(number: String) {
        val granted = ctx.checkSelfPermission(Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
        launch(Intent(if (granted) Intent.ACTION_CALL else Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(number))))
    }

    /** The phone number of the best contact whose name contains [name]. */
    fun contactNumber(name: String): String? {
        if (ctx.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return null
        val q = name.trim()
        if (q.isEmpty()) return null
        return try {
            ctx.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI, arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER, ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME),
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?", arrayOf("%$q%"), "${ContactsContract.CommonDataKinds.Phone.TIMES_CONTACTED} DESC",
            )?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        } catch (_: Exception) { null }
    }

    private fun torch(on: Boolean?) {
        val cm = ctx.getSystemService(CameraManager::class.java)
        val id = cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true } ?: return
        torchOn = on ?: !torchOn
        cm.setTorchMode(id, torchOn)
    }

    private fun media(name: String) {
        val code = when (name) { "pause" -> KeyEvent.KEYCODE_MEDIA_PAUSE; "play" -> KeyEvent.KEYCODE_MEDIA_PLAY; "next" -> KeyEvent.KEYCODE_MEDIA_NEXT; else -> KeyEvent.KEYCODE_MEDIA_PREVIOUS }
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code)); audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
    }

    private fun global(name: String) {
        val svc = AgentAccessibilityService.instance ?: return
        svc.global(when (name) {
            "home" -> AccessibilityService.GLOBAL_ACTION_HOME; "back" -> AccessibilityService.GLOBAL_ACTION_BACK
            "recents" -> AccessibilityService.GLOBAL_ACTION_RECENTS; "notifications" -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
            "lock" -> AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN; else -> AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT
        })
    }

    private fun scroll(up: Boolean) {
        val svc = AgentAccessibilityService.instance ?: return
        val (w, h) = svc.screenSize()
        val from = if (up) h * 0.30f else h * 0.70f
        val to = if (up) h * 0.70f else h * 0.30f
        svc.swipe(w / 2f, from, w / 2f, to, 350)
    }

    /** Opens the search results in the right app; the brain taps the first result (a screen job). */
    private fun play(a: FastAction.Play): String? {
        val q = a.query.ifBlank { return null }
        fun has(pkg: String) = try { pm.getPackageInfo(pkg, 0); true } catch (_: Exception) { false }
        val spotify = "com.spotify.music"; val yt = "com.google.android.youtube"
        val useSpotify = a.app == "Spotify" || (a.app.isEmpty() && has(spotify))
        if (useSpotify && has(spotify)) {
            launch(Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).setPackage(spotify).putExtra(SearchManager.QUERY, q).putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*"))
            return null
        }
        val url = "https://www.youtube.com/results?search_query=" + URLEncoder.encode(q, "UTF-8")
        launch(Intent(Intent.ACTION_VIEW, Uri.parse(url)).also { if (has(yt)) it.setPackage(yt) })
        return "The screen shows search results for \"$q\". Tap the first result so it plays."
    }
}
