package io.freefall.app

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import io.freefall.core.Json
import io.freefall.core.obj
import io.freefall.core.str
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

/**
 * Speech to text on the phone's side (Whisper on Groq: Hindi, English and Hinglish, language detected per sentence),
 * so a simple command can be done by the fast lane without a round trip through the brain.
 */
object GroqStt {
    private val http = OkHttpClient.Builder().callTimeout(20, TimeUnit.SECONDS).build()
    /** What Whisper invents when it is given silence or a click. */
    private val ghosts = setOf("you", "thank you", "thank you.", "thanks for watching", "thanks for watching!", "bye", "bye.", "धन्यवाद", "धन्यवाद।", "शुक्रिया")

    fun wav(pcm: ByteArray, rate: Int = 24_000): ByteArray {
        val out = ByteArrayOutputStream()
        fun le(v: Int, n: Int) { for (i in 0 until n) out.write((v shr (8 * i)) and 0xFF) }
        out.write("RIFF".toByteArray()); le(36 + pcm.size, 4); out.write("WAVEfmt ".toByteArray()); le(16, 4); le(1, 2); le(1, 2)
        le(rate, 4); le(rate * 2, 4); le(2, 2); le(16, 2); out.write("data".toByteArray()); le(pcm.size, 4); out.write(pcm)
        return out.toByteArray()
    }

    /** The text, an empty string for noise, or null when the request itself failed (so the caller can fall back). */
    fun transcribe(key: String, pcm: ByteArray): String? {
        return try {
            val body = MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart("file", "speech.wav", wav(pcm).toRequestBody("audio/wav".toMediaType()))
                .addFormDataPart("model", "whisper-large-v3-turbo")
                .addFormDataPart("response_format", "json")
                .addFormDataPart("temperature", "0")
                .addFormDataPart("prompt", "Freefall, YouTube, WhatsApp, Instagram, Chrome, Spotify, Hindi, Hinglish, English.")
                .build()
            http.newCall(Request.Builder().url("https://api.groq.com/openai/v1/audio/transcriptions").header("Authorization", "Bearer $key").post(body).build()).execute().use { r ->
                if (!r.isSuccessful) return null
                val text = Json.parse(r.body?.string() ?: return null).obj()?.str("text")?.trim() ?: return null
                if (text.lowercase() in ghosts || text.length < 2) "" else text
            }
        } catch (_: Exception) { null }
    }
}
