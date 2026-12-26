package app.bodi.core.assist

import java.util.Locale

/** A voice as the phone's speech engine describes it. */
data class VoiceInfo(val id: String, val locale: Locale, val quality: Int, val online: Boolean, val installed: Boolean)

data class VoiceChoice(val id: String, val title: String)

/** Turns an engine's long list of coded names into a short list a person can choose from. */
object Voices {
    const val MOST = 16

    /** Voices that work offline, as one that waits for the internet would slow every answer. */
    fun choices(all: List<VoiceInfo>, home: Locale): List<VoiceChoice> = all
        .filter { it.installed && !it.online && it.locale.language == home.language }
        // The engine lists its default a second time under this name.
        .filterNot { it.id.endsWith("-language") }
        .sortedWith(compareBy<VoiceInfo> { it.locale.country != home.country }.thenByDescending { it.quality }.thenBy { it.locale.country }.thenBy { it.id })
        .take(MOST)
        .mapIndexed { i, v -> VoiceChoice(v.id, "Voice ${i + 1}" + v.locale.getDisplayCountry(home).let { if (it.isEmpty()) "" else ", $it" }) }

    fun next(choices: List<VoiceChoice>, now: String): VoiceChoice? =
        if (choices.size < 2) null else choices[(choices.indexOfFirst { it.id == now } + 1) % choices.size]
}
