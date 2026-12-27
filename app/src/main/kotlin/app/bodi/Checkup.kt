package app.bodi

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import app.bodi.core.live.GeminiLine
import app.bodi.core.live.LiveEvent
import app.bodi.core.live.LiveSetup
import app.bodi.core.live.LiveTools
import app.bodi.core.llm.Provider
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/** Tries every part of Bodi on this phone, for real, and says which work. Call from the main thread. */
class Checkup(private val context: Context) {
    class Found(val part: String, val works: Boolean, val detail: String)

    private val settings = App.of(context).settings

    /** Calls [now] with what it is doing, and [found] with each result as it comes. */
    suspend fun run(now: (String) -> Unit, found: (Found) -> Unit) {
        fun tell(part: String, works: Boolean, detail: String) { Diary.note("check, $part: $works, $detail"); found(Found(part, works, detail)) }
        val service = BodiService.running
        service?.lendMicrophone(true)
        delay(400)
        val play = ArrayDeque<ByteArray>()
        try {
            now("Say something out loud")
            val (heard, loudest) = ears()
            tell("Hearing", heard && loudest > SPOKEN, when {
                !has(Manifest.permission.RECORD_AUDIO) -> "The microphone isn't allowed yet"
                !heard -> "Only silence. Another app may be using the microphone"
                loudest > SPOKEN -> "I heard you"
                else -> "The microphone works, but I heard no voice"
            })
            val buds = Earbuds(context)
            if (buds.there) {
                now("Now into your earbuds")
                val open = kotlinx.coroutines.suspendCancellableCoroutine { c -> buds.link(firmly = true) { if (c.isActive) c.resumeWith(Result.success(it)) } }
                val (there, loud) = try { if (open) ears() else false to 0f } finally { buds.unlink() }
                tell("Earbuds", open && there && loud > SPOKEN, if (!open) "Their microphone didn't open, so Bodi can't hear you with the phone in a bag" else if (loud > SPOKEN) "I heard you through them" else "Their microphone opened, but I heard no voice")
            }
            now("Looking at the screen")
            val seen = service?.let { withTimeoutOrNull(4_000) { it.seesHere() } }
            tell("Seeing the screen", (seen ?: 0) > 0, if (service == null) "Bodi's accessibility service is off" else if ((seen ?: 0) > 0) "I can see $seen things here" else "It's on, but shows me nothing. Turn it off and on again")
            val people = service?.contacts("")?.size ?: 0
            tell("Contacts", people > 0, if (!has(Manifest.permission.READ_CONTACTS)) "Not allowed yet" else if (people > 0) if (people == 1) "I can find 1 number" else "I can find $people numbers" else "No numbers found on this phone")
            val app = AndroidPhone.whatsApp(context.packageManager)
            tell("WhatsApp", app != null, if (app != null) "Installed" else "Not on this phone")
            now("Talking to your AI service")
            val (works, detail) = mind { play += it }
            tell(if (settings.line() != null) "Live conversation" else "Your AI service", works, detail)
            now("Searching the internet")
            val web = withTimeoutOrNull(ANSWERS_MS) { runCatching { settings.llm()?.lookUp("What is the capital of Ghana?") }.getOrNull() }?.takeIf { it.sources.isNotEmpty() }
            tell("Internet search", web != null, if (web != null) "The whole web" else "Only Wikipedia and world news. A full search needs a key whose plan includes it")
            val volume = context.getSystemService(AudioManager::class.java).getStreamVolume(AudioManager.STREAM_MUSIC)
            if (play.isNotEmpty()) {
                now("Listen")
                val voice = LiveVoice(context, {}, {}, {})
                try { play.forEach(voice::play); withTimeoutOrNull(12_000) { delay(300); while (voice.playing) delay(100) } } finally { voice.stop() }
            }
            tell("Talking", volume > 0, if (volume == 0) "Your media volume is off" else if (play.isNotEmpty()) "You should have heard me say hello" else "Your media volume is on")
        } finally { service?.lendMicrophone(false) }
    }

    private fun has(p: String) = context.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private suspend fun ears(): Pair<Boolean, Float> {
        var heard = false; var loudest = 0f
        val voice = LiveVoice(context, {}, { heard = true }, {})
        voice.start()
        try { withTimeoutOrNull(LISTENS_MS) { while (true) { delay(40); loudest = maxOf(loudest, voice.level); if (loudest > SPOKEN) { delay(600); break } } } } finally { voice.stop() }
        return heard to loudest
    }

    /** Has a tiny conversation, exactly as a real one is opened, and times it. */
    private suspend fun mind(voice: (ByteArray) -> Unit): Pair<Boolean, String> {
        val line = settings.line() ?: run {
            val llm = settings.llm() ?: return false to "No AI key yet"
            return Provider.check(llm).let { (it == null) to (it ?: if (settings.provider == Provider.GEMINI) "Works. Live conversation is off in settings" else "Works. Talking while Bodi works needs a Gemini key") }
        }
        var why = "No answer in time"
        for (model in GeminiLine.MODELS) {
            val events = Channel<LiveEvent>(Channel.UNLIMITED)
            val began = System.currentTimeMillis()
            val wire = line.open(LiveSetup(model, LiveTools.PROMPT, LiveTools.ALL, settings.liveVoice, null)) { events.trySend(it) }
            try {
                val took = withTimeoutOrNull(ANSWERS_MS) {
                    var first = 0L
                    for (e in events) when (e) {
                        LiveEvent.Ready -> wire.words("Say only: Hello, I'm Bodi, and I can hear you.")
                        is LiveEvent.Voice -> { if (first == 0L) first = System.currentTimeMillis() - began; voice(e.pcm) }
                        LiveEvent.TurnOver -> if (first > 0) return@withTimeoutOrNull first
                        is LiveEvent.Closed -> { why = if (e.code == 0) "I can't reach the internet" else "Google said: ${e.reason.ifEmpty { "error ${e.code}" }.take(160)}"; return@withTimeoutOrNull if (first > 0) first else null }
                        else -> Unit
                    }
                    null
                }
                if (took != null) return true to "Gemini answered out loud in ${"%.1f".format(took / 1000.0)} seconds"
            } finally { wire.close() }
        }
        return false to why
    }

    private companion object { const val SPOKEN = .02f; const val LISTENS_MS = 6_000L; const val ANSWERS_MS = 12_000L }
}
