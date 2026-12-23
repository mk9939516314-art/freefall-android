package io.freefall.core

/**
 * Cuts a microphone stream into utterances: energy-based voice activity detection with an adaptive noise floor,
 * a short pre-roll (so the first syllable is not lost), a hangover (so a pause between words does not end it)
 * and a hard length cap (so a fan or a TV cannot keep it "speaking" forever). Frames are 16-bit mono PCM.
 */
class Vad(
    val sampleRate: Int = 24_000,
    private val frameMs: Int = 20,
    private val prerollMs: Int = 320,
    private val hangoverMs: Int = 800,
    private val minSpeechMs: Int = 240,
    private val maxUtteranceMs: Int = 20_000,
    private val minOn: Double = 900.0,
    private val minOff: Double = 500.0,
) {
    val frameSamples: Int = sampleRate * frameMs / 1000
    private val preroll = ArrayDeque<ShortArray>()
    private val utterance = ArrayList<ShortArray>()
    private var floor = 300.0
    private var loud = 0
    private var silent = 0
    private var voiced = 0
    var inSpeech = false
        private set

    fun reset() { preroll.clear(); utterance.clear(); loud = 0; silent = 0; voiced = 0; inSpeech = false }

    private fun rms(f: ShortArray): Double {
        var s = 0.0
        for (v in f) s += v.toDouble() * v
        return Math.sqrt(s / f.size)
    }

    /** Feeds one frame. Returns the PCM of a finished utterance (little endian bytes), or null. */
    fun push(frame: ShortArray): ByteArray? {
        val e = rms(frame)
        val on = maxOf(minOn, floor * 3.5)
        val off = maxOf(minOff, floor * 2.0)
        if (!inSpeech) {
            floor = 0.97 * floor + 0.03 * minOf(e, 4000.0)
            preroll.addLast(frame); while (preroll.size * frameMs > prerollMs) preroll.removeFirst()
            loud = if (e > on) loud + 1 else 0
            if (loud >= 3) {
                inSpeech = true; silent = 0; voiced = loud
                utterance.clear(); utterance.addAll(preroll); preroll.clear()
            }
            return null
        }
        utterance.add(frame)
        if (e > off) { silent = 0; voiced++ } else silent++
        val tooLong = utterance.size * frameMs >= maxUtteranceMs
        if (silent * frameMs >= hangoverMs || tooLong) {
            val ok = voiced * frameMs >= minSpeechMs
            // keep a little of the trailing silence, drop the rest of the hangover
            val keep = utterance.size - maxOf(0, silent - 10)
            val frames = utterance.take(maxOf(1, keep))
            val out = if (ok) toBytes(frames) else null
            val wasLong = tooLong
            reset()
            if (wasLong) floor = maxOf(floor, e * 0.8)   // a steady loud sound is the new background
            return out
        }
        return null
    }

    private fun toBytes(frames: List<ShortArray>): ByteArray {
        val b = ByteArray(frames.sumOf { it.size } * 2)
        var i = 0
        for (f in frames) for (v in f) { b[i++] = (v.toInt() and 0xFF).toByte(); b[i++] = ((v.toInt() shr 8) and 0xFF).toByte() }
        return b
    }
}
