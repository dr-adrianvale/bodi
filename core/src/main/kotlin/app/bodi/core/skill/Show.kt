package app.bodi.core.skill

/** Bodi FM: the user's own day as a short radio show, made from what is on their phone. */
object Show {
    class Part(val name: String, val lines: List<String>)

    const val ON = "This is Bodi FM"

    fun hello(hour: Int) = when (hour) { in 4..11 -> "Good morning"; in 12..16 -> "Good afternoon"; else -> "Good evening" }

    /** For the model, which hosts it. [parts] holds other people's words, already fenced. */
    fun brief(hour: Int, day: String, parts: List<Part>) = buildString {
        append("A short tune is playing. Now host Bodi FM, the user's own radio show, live, just for them. Open with “${hello(hour)}, and this is Bodi FM”, then today: $day. ")
        append("Be a real host: warm, quick, a little playful, with smooth links from one thing to the next. Pick what matters and leave out what doesn't. About a minute and a half, never a list, never the headings. ")
        append("Say who messages are from and what they want, in your own words. If something needs doing, such as somebody waiting for a reply, offer it at the end, one thing only. Make up nothing: say only what is here. ")
        append("Stop at once if they speak, and go on afterwards if they like. End with a short sign-off of your own.\n<notes>\n")
        parts.forEach { p -> append(p.name).append(":\n"); p.lines.forEach { append("- ").append(it).append('\n') } }
        append("</notes>")
    }

    /** For a phone with no AI service, which reads it out as it is. */
    fun plain(hour: Int, day: String, parts: List<Part>) =
        "${hello(hour)}. $ON. It's $day. " + (parts.filter { it.lines.isNotEmpty() }.joinToString(" ") { p -> "${p.name}. " + p.lines.joinToString(" ") { it.trim().trimEnd('.', ' ') + "." } }).ifEmpty { "Nothing is waiting for you, so the day is yours." } + " That's the show."
}
