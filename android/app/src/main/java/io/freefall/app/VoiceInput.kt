package io.freefall.app

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.util.Log
import io.freefall.core.Vad
import kotlin.concurrent.thread

/**
 * The microphone: cuts what the user says into utterances (core/Vad) and hands each one on as PCM16 mono 24 kHz,
 * which is what the brain's speech-to-text takes (Hindi, English, anything Whisper knows). While the phone itself is
 * talking the microphone is ignored, so it never answers its own voice.
 */
class VoiceInput(private val paused: () -> Boolean, private val onUtterance: (ByteArray) -> Unit) {
    @Volatile private var running = false
    @Volatile private var oneShot = false
    private var worker: Thread? = null

    val active: Boolean get() = running

    /** [once] stops after the first utterance (tap to talk); otherwise it keeps listening (hands-free). */
    @SuppressLint("MissingPermission")
    fun start(once: Boolean) {
        oneShot = once
        if (running) return
        running = true
        worker = thread(name = "freefall-mic", isDaemon = true) { loop() }
    }

    fun stop() { running = false }

    @SuppressLint("MissingPermission")
    private fun loop() {
        var rate = 24_000
        var rec = open(rate)
        if (rec == null) { rate = 16_000; rec = open(rate) }
        if (rec == null) { AgentState.log("microphone unavailable"); running = false; return }
        val effects = listOfNotNull(
            if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(rec.audioSessionId)?.also { it.enabled = true } else null,
            if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(rec.audioSessionId)?.also { it.enabled = true } else null,
        )
        val vad = Vad(sampleRate = 24_000)
        val inFrame = rate * 20 / 1000
        val buf = ShortArray(inFrame)
        try {
            rec.startRecording()
            AgentState.log("listening (${if (oneShot) "once" else "hands-free"})")
            while (running) {
                var got = 0
                while (got < inFrame && running) { val n = rec.read(buf, got, inFrame - got); if (n <= 0) break; got += n }
                if (got < inFrame) continue
                if (paused()) { vad.reset(); continue }
                val frame = if (rate == 24_000) buf.copyOf() else resample(buf, vad.frameSamples)
                val utt = vad.push(frame)
                AgentState.listening = vad.inSpeech
                if (utt != null) {
                    onUtterance(utt)
                    if (oneShot) running = false
                }
            }
        } catch (e: Exception) {
            Log.e("FreefallVoice", "mic loop", e)
            AgentState.log("microphone stopped: ${e.message}")
        } finally {
            AgentState.listening = false
            effects.forEach { try { it.release() } catch (_: Exception) {} }
            try { rec.stop() } catch (_: Exception) {}
            rec.release()
            running = false
        }
    }

    @SuppressLint("MissingPermission")
    private fun open(rate: Int): AudioRecord? {
        val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (min <= 0) return null
        return try {
            AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, rate / 2))
                .takeIf { it.state == AudioRecord.STATE_INITIALIZED }
        } catch (_: Exception) { null }
    }

    /** 16 kHz to 24 kHz by linear interpolation. */
    private fun resample(src: ShortArray, outLen: Int): ShortArray {
        val out = ShortArray(outLen)
        val ratio = (src.size - 1).toDouble() / (outLen - 1).coerceAtLeast(1)
        for (i in 0 until outLen) {
            val x = i * ratio; val a = x.toInt(); val b = minOf(a + 1, src.size - 1); val f = x - a
            out[i] = (src[a] * (1 - f) + src[b] * f).toInt().toShort()
        }
        return out
    }
}
