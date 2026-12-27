package app.bodi.core.skill

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sin

/** The tune that opens Bodi's show. Made here rather than kept as a file: plucked notes going up over a soft chord. */
object Jingle {
    private const val RATE = 24_000
    private class Note(val at: Double, val hertz: Double, val loud: Double, val rings: Double)

    private val TUNE = listOf(
        Note(.00, 392.00, .30, .9), Note(.14, 493.88, .30, .9), Note(.28, 587.33, .32, 1.0), Note(.56, 783.99, .36, 1.6), Note(.84, 739.99, .26, 1.0), Note(1.12, 987.77, .36, 2.2),
        Note(.00, 98.00, .30, 2.2), Note(.56, 146.83, .24, 2.0), Note(1.12, 196.00, .30, 2.4),
    )
    private val CHORD = listOf(196.0, 246.94, 293.66, 369.99)
    private const val SECONDS = 3.0

    /** 16-bit, 24,000 samples a second, like the voice that follows it. */
    val sound: ByteArray by lazy {
        val n = (RATE * SECONDS).toInt(); val mix = DoubleArray(n)
        for (note in TUNE) for (i in (note.at * RATE).toInt() until n) {
            val t = i.toDouble() / RATE - note.at
            // The higher parts of a plucked string die away first.
            val wave = sin(2 * PI * note.hertz * t) + .45 * exp(-t * 5) * sin(4 * PI * note.hertz * t) + .2 * exp(-t * 9) * sin(6 * PI * note.hertz * t)
            mix[i] += note.loud * wave * min(1.0, t / .004) * exp(-t * 3 / note.rings)
        }
        for (i in 0 until n) { val t = i.toDouble() / RATE; mix[i] += CHORD.sumOf { sin(2 * PI * it * t) + .5 * sin(2 * PI * it * 1.003 * t) } * .035 * min(1.0, t / .6) }
        val most = mix.maxOf { kotlin.math.abs(it) }
        val out = ByteBuffer.allocate(n * 2).order(ByteOrder.LITTLE_ENDIAN)
        // Fades under the first words instead of stopping.
        for (i in 0 until n) out.putShort((mix[i] / most * .55 * min(1.0, (n - i) / (RATE * .8)) * Short.MAX_VALUE).toInt().toShort())
        out.array()
    }
}
