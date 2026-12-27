package app.bodi.core.skill

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Turns sound of any rate and any number of channels into what speech needs and no more: one channel, 16,000 samples a second. */
class Wave(private val from: Int, private val channels: Int) {
    /** How far into the next new sample this is, and what has been added up for it. */
    private var at = 0; private var sum = 0L; private var n = 0

    /** [pcm] is 16-bit, little-endian, and may be any piece of a longer sound that ends at a whole frame. */
    fun lower(pcm: ByteArray): ByteArray {
        val s = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val frames = s.remaining() / channels
        val out = ByteBuffer.allocate(((frames.toLong() * RATE / from + 2) * 2).toInt()).order(ByteOrder.LITTLE_ENDIAN)
        for (f in 0 until frames) {
            var v = 0; for (c in 0 until channels) v += s.get(f * channels + c)
            sum += v / channels; n++; at += RATE
            while (at >= from) { at -= from; out.putShort((if (n == 0) 0 else sum / n).toInt().toShort()); if (at < from) { sum = 0; n = 0 } }
        }
        return out.array().copyOf(out.position())
    }

    companion object {
        const val RATE = 16_000
        fun file(pcm: ByteArray): ByteArray = ByteBuffer.allocate(44 + pcm.size).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(36 + pcm.size); put("WAVEfmt ".toByteArray()); putInt(16); putShort(1); putShort(1)
            putInt(RATE); putInt(RATE * 2); putShort(2); putShort(16); put("data".toByteArray()); putInt(pcm.size); put(pcm)
        }.array()
    }
}
