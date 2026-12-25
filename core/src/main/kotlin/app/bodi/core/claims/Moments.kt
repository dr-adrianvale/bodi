package app.bodi.core.claims

/**
 * The last couple of minutes of captions and speech, so "is that true?" works about something that
 * was said a few seconds ago. Held in memory only and never written to disk.
 */
class Moments(private val keepMs: Long = 120_000, private val maxChars: Int = 12_000) {
    private class Line(val at: Long, val app: String, val text: String)

    private val captions = ArrayDeque<Line>()
    private val speech = ArrayDeque<Line>()

    /** Captions arrive as growing or repeated fragments; only what is new is kept. */
    @Synchronized fun caption(app: String, text: String, now: Long) = add(captions, app, text, now)
    @Synchronized fun heard(app: String, text: String, now: Long) = add(speech, app, text, now)

    private fun add(to: ArrayDeque<Line>, app: String, text: String, now: Long) {
        val t = text.trim()
        if (t.length >= 2) {
            val last = to.lastOrNull()
            when {
                last != null && t.startsWith(last.text) -> { to.removeLast(); to.addLast(Line(now, app, t)) }
                to.takeLast(12).any { it.text == t || t in it.text } -> Unit
                else -> to.addLast(Line(now, app, t))
            }
        }
        trim(now)
    }

    @Synchronized fun recentCaptions(now: Long): String { trim(now); return captions.joinToString("\n") { it.text } }
    @Synchronized fun recentSpeech(now: Long): String { trim(now); return speech.joinToString(" ") { it.text } }
    @Synchronized fun clear() { captions.clear(); speech.clear() }

    private fun trim(now: Long) {
        for (q in listOf(captions, speech)) {
            while (q.isNotEmpty() && now - q.first().at > keepMs) q.removeFirst()
            while (q.sumOf { it.text.length } > maxChars) q.removeFirst()
        }
    }
}
