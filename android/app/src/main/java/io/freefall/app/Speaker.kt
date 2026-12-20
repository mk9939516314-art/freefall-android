package io.freefall.app

import android.content.Context
import android.speech.tts.TextToSpeech
import java.util.Locale

/** Reads the agent's `say` lines aloud (the phone's own text-to-speech; nothing leaves the device). */
object Speaker {
    private var tts: TextToSpeech? = null
    @Volatile private var ready = false

    fun init(ctx: Context) {
        if (tts != null) return
        tts = TextToSpeech(ctx.applicationContext) { status ->
            ready = status == TextToSpeech.SUCCESS
            if (ready) tts?.language = Locale.getDefault()
        }
    }

    fun speak(text: String) { if (ready && text.isNotBlank()) tts?.speak(text, TextToSpeech.QUEUE_ADD, null, "freefall") }
    fun stop() { tts?.stop() }
}
