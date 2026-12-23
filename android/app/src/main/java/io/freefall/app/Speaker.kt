package io.freefall.app

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/** Reads the agent's `say` lines aloud on the loudspeaker, in Hindi or English by what is written. */
object Speaker {
    private var tts: TextToSpeech? = null
    private var audio: AudioManager? = null
    @Volatile private var ready = false
    @Volatile var speaking = false
        private set
    private var boosted = false

    fun init(ctx: Context) {
        if (tts != null) return
        val app = ctx.applicationContext
        audio = app.getSystemService(AudioManager::class.java)
        tts = TextToSpeech(app) { status ->
            ready = status == TextToSpeech.SUCCESS
            tts?.setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build(),
            )
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) { speaking = true }
                override fun onDone(utteranceId: String?) { speaking = false }
                @Deprecated("Deprecated in Java") override fun onError(utteranceId: String?) { speaking = false }
            })
        }
    }

    private fun isDevanagari(s: String) = s.any { it.code in 0x0900..0x097F }

    fun speak(text: String) {
        if (!ready || text.isBlank()) return
        val t = tts ?: return
        val hi = isDevanagari(text)
        val locale = if (hi) Locale("hi", "IN") else Locale("en", "IN")
        val r = t.setLanguage(locale)
        if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) t.setLanguage(Locale.getDefault())
        // A quiet media volume is the usual reason the phone seems mute: lift it once to a clearly audible level.
        val am = audio
        if (am != null && !boosted) {
            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            if (am.getStreamVolume(AudioManager.STREAM_MUSIC) < max * 0.5) am.setStreamVolume(AudioManager.STREAM_MUSIC, (max * 0.7).toInt(), 0)
            boosted = true
        }
        speaking = true
        val params = android.os.Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1f) }
        t.speak(text, TextToSpeech.QUEUE_ADD, params, "freefall-${System.nanoTime()}")
    }

    fun stop() { tts?.stop(); speaking = false }
}
