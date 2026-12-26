package app.bodi

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * What Bodi did in the last while, for finding out why something failed. It says that a step was taken,
 * never what was said, read or written, and it is gone when Bodi restarts. Only the user can share it.
 */
object Diary {
    private const val LINES = 150
    private val lines = ArrayDeque<String>()
    private val quoted = Regex("“[^”]*”|\"[^\"]*\"|<screen>.*", RegexOption.DOT_MATCHES_ALL)

    @Synchronized fun note(what: String) {
        lines += SimpleDateFormat("HH:mm:ss", Locale.ENGLISH).format(Date()) + "  " + quoted.replace(what, "“…”").lineSequence().first().take(160)
        while (lines.size > LINES) lines.removeFirst()
    }

    @Synchronized fun read(): List<String> = lines.toList()
}
