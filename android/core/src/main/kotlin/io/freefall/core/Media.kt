package io.freefall.core

import java.nio.ByteBuffer

/** Binary media frames: [1 byte kind][8 bytes float64 ts][4 bytes uint32 seq][payload], big endian. */
enum class MediaKind(val byte: Int) {
    ScreenFrame(1), AudioIn(2), VoiceOut(3);

    companion object { fun of(b: Int): MediaKind? = entries.firstOrNull { it.byte == b } }
}

class MediaFrame(val kind: MediaKind, val ts: Double, val seq: Long, val payload: ByteArray)

object Media {
    const val HEADER_BYTES = 13

    fun encode(kind: MediaKind, ts: Double, seq: Long, payload: ByteArray): ByteArray {
        val b = ByteBuffer.allocate(HEADER_BYTES + payload.size)
        b.put(kind.byte.toByte()).putDouble(ts).putInt(seq.toInt()).put(payload)
        return b.array()
    }

    fun decode(frame: ByteArray): MediaFrame {
        if (frame.size < HEADER_BYTES) throw IllegalArgumentException("short media frame")
        val b = ByteBuffer.wrap(frame)
        val kind = MediaKind.of(b.get().toInt() and 0xFF) ?: throw IllegalArgumentException("unknown media kind")
        val ts = b.getDouble()
        val seq = b.getInt().toLong() and 0xFFFFFFFFL
        return MediaFrame(kind, ts, seq, frame.copyOfRange(HEADER_BYTES, frame.size))
    }
}
