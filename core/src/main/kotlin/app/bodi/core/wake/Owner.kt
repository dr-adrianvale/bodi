package app.bodi.core.wake

import kotlin.math.sqrt

/** Numbers that describe how a voice sounds. Speech can't be turned back out of them. */
object VoicePrint {
    const val SAMPLES = 5

    /**
     * Measured on 536 real people saying one short word: 1.5% of owners were refused, and 1% of
     * strangers let in. Good enough to decide who Bodi answers, and never enough to approve anything.
     */
    const val SAME = 0.37f
    /** Samples recorded one after another should agree more than that. */
    private const val STEADY = 0.45f

    fun likeness(a: FloatArray, b: FloatArray): Float {
        if (a.size != b.size || a.isEmpty()) return 0f
        var dot = 0f; var aa = 0f; var bb = 0f
        for (i in a.indices) { dot += a[i] * b[i]; aa += a[i] * a[i]; bb += b[i] * b[i] }
        return if (aa == 0f || bb == 0f) 0f else dot / sqrt(aa * bb)
    }

    /** Every sample counts the same, however loud it was. */
    fun blend(samples: List<FloatArray>): FloatArray {
        val out = FloatArray(samples.first().size)
        for (s in samples) { val length = sqrt(s.fold(0f) { t, v -> t + v * v }).coerceAtLeast(1e-9f); for (i in out.indices) out[i] += s[i] / length }
        return out
    }

    fun fits(samples: List<FloatArray>, next: FloatArray) = samples.isEmpty() || likeness(blend(samples), next) >= STEADY
}

/** Decides whether to answer the voice that said "Hey Bodi". */
class Doorman(private val clock: () -> Long = System::currentTimeMillis) {
    enum class Answer { YES, NO, /** It may be the owner with a cold, or in a loud room. */ PROVE_IT }

    private val refused = ArrayDeque<Long>()
    private var asked = Long.MIN_VALUE / 2

    fun judge(owner: FloatArray, voice: FloatArray): Answer {
        if (VoicePrint.likeness(owner, voice) >= VoicePrint.SAME) { refused.clear(); return Answer.YES }
        val now = clock()
        refused.addLast(now)
        while (now - refused.first() > SOON) refused.removeFirst()
        if (refused.size < TRIES || now - asked < PATIENCE) return Answer.NO
        asked = now; refused.clear()
        return Answer.PROVE_IT
    }

    private companion object {
        const val TRIES = 3
        const val SOON = 30_000L
        /** A television must not be able to bring the question up again and again. */
        const val PATIENCE = 5 * 60_000L
    }
}
