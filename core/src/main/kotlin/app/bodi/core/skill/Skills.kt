package app.bodi.core.skill

import app.bodi.core.Body
import app.bodi.core.agent.Human
import app.bodi.core.agent.Tools.int
import app.bodi.core.agent.Tools.str
import app.bodi.core.agent.schema
import app.bodi.core.assist.Missed
import app.bodi.core.claims.Lookup
import app.bodi.core.connect.Connections
import app.bodi.core.life.LifeStore
import app.bodi.core.life.Memory
import app.bodi.core.life.Skill
import app.bodi.core.live.Hands
import app.bodi.core.llm.ToolSpec
import app.bodi.core.reflex.WhenParser
import app.bodi.core.safety.PrivateApps
import app.bodi.core.safety.Untrusted
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** What Bodi can do without opening an app or lighting the screen. */
class Skills(
    private val body: Body, private val store: LifeStore, private val privateApps: PrivateApps, private val lookup: Lookup?, private val human: Human,
    private val connections: Connections?, private val clock: () -> Long, private val zone: () -> ZoneId,
) {
    private val phone get() = body.abilities

    suspend fun use(name: String, input: JsonObject): Hands.Result? = when (name) {
        "messages" -> Hands.Result(messages(input.str("app"), input.str("from")))
        "calendar" -> Hands.Result(if (input.str("do") == "add") add(input) else agenda(input.str("day"), input.int("days") ?: 1))
        "music" -> Hands.Result(music(input.str("do").orEmpty(), input.str("what").orEmpty()) + if (input.str("do") == "play") " Unless they want something else, say two words at most and use goodbye, so that they can listen." else "")
        "studio" -> studio(input)
        "my_skill" -> Hands.Result(skill(input))
        "radio_show" -> Hands.Result(Show.brief(now().hour, today(), parts()), sound = Jingle.sound)
        "connected" -> Hands.Result(connections?.use(input, human) ?: "Nothing is connected.")
        else -> null
    }

    // ---- Messages ------------------------------------------------------------------------

    /** What is unread, straight from the phone's notifications. */
    fun messages(app: String?, from: String?): String {
        val waiting = body.waiting() ?: return "Bodi isn't allowed to see notifications yet, and the setting for it has been opened. Until it is on, open the app and read its list of chats instead: unread ones have a number beside them."
        return Missed.unread(waiting, app, from, privateApps)
    }

    // ---- Calendar ------------------------------------------------------------------------

    private fun now(): LocalDateTime = LocalDateTime.ofInstant(Instant.ofEpochMilli(clock()), zone())
    private fun today() = now().format(DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.ENGLISH))
    private fun ms(t: LocalDateTime) = t.atZone(zone()).toInstant().toEpochMilli()

    fun agenda(day: String?, days: Int, ask: Boolean = true): String {
        val first = when (val d = day?.trim()?.lowercase().orEmpty()) {
            "", "today", "now", "tonight" -> now().toLocalDate()
            "tomorrow" -> now().toLocalDate().plusDays(1)
            else -> runCatching { LocalDate.parse(d) }.getOrNull() ?: WhenParser.parse(d, now())?.toLocalDate() ?: return "That day was not understood. Try a form like: tomorrow, friday or 2027-01-31"
        }
        val n = days.coerceIn(1, 31)
        val all = phone.appointments(ms(first.atStartOfDay()), ms(first.plusDays(n.toLong()).atStartOfDay()), ask) ?: return NO_CALENDAR
        val own = store.life.reminders.filter { it.at >= ms(first.atStartOfDay()) && it.at < ms(first.plusDays(n.toLong()).atStartOfDay()) }
        val span = when { first == now().toLocalDate() && n == 1 -> "today"; first == now().toLocalDate().plusDays(1) && n == 1 -> "tomorrow"; n == 1 -> "on ${first.format(DAY)}"; else -> "from ${first.format(DAY)}, for $n days" }
        if (all.isEmpty() && own.isEmpty()) return "Nothing in the calendar $span."
        val lines = (all.map { it.from to tell(it, n > 1) } + own.map { it.at to "${hour(it.at, n > 1)}: reminder to ${it.about}" }).sortedBy { it.first }.take(40).map { it.second }
        return "In the calendar $span: ${Untrusted.fence(lines.joinToString("; "))}."
    }

    private fun tell(a: Appointment, dated: Boolean) = Untrusted.fence(buildString {
        append(if (a.allDay) (if (dated) at(a.from).format(DAY) + ", " else "") + "all day" else hour(a.from, dated))
        append(": ").append(a.title.take(100).ifBlank { "something without a name" })
        if (a.place.isNotBlank()) append(", at ").append(a.place.take(80))
    })
    private fun at(ms: Long) = LocalDateTime.ofInstant(Instant.ofEpochMilli(ms), zone())
    private fun hour(ms: Long, dated: Boolean) = at(ms).format(if (dated) DAY_HOUR else HOUR)

    private fun add(i: JsonObject): String {
        val title = i.str("title")?.trim()?.takeIf { it.isNotEmpty() } ?: return "Ask them what it is called."
        val from = WhenParser.parse(i.str("when").orEmpty(), now()) ?: return "That time was not understood. Try a form like: tomorrow at 9am"
        val a = Appointment(title.take(200), ms(from), ms(from.plusMinutes((i.int("minutes") ?: 60).coerceIn(5, 24 * 60).toLong())), place = i.str("place").orEmpty().take(200))
        val clash = phone.appointments(a.from, a.to)?.filter { !it.allDay }.orEmpty()
        return when (phone.add(a, (i.int("remind_minutes") ?: 30).coerceIn(0, 7 * 24 * 60))) {
            null -> NO_CALENDAR
            false -> "There is no calendar on this phone to put it in. Offer a reminder instead."
            true -> "Added: ${hour(a.from, true)}, $title." + if (clash.isNotEmpty()) " At the same time they also have: ${clash.take(3).joinToString("; ") { Untrusted.fence(it.title) }}. Tell them." else ""
        }
    }

    // ---- Music ---------------------------------------------------------------------------

    fun music(what: String, song: String): String {
        val playing = { phone.playing()?.let { "Playing now: ${Untrusted.fence(it)}." } }
        if (song.isNotBlank() && what != "pause") return if (phone.play(song.take(200))) "Asked the music app for “$song”. If nothing plays, open the app and do it there." else "No music app here can be asked that way. Open one and play it there."
        val m = Music.entries.firstOrNull { it.name.equals(what, true) } ?: return playing() ?: "Nothing is playing that Bodi can see."
        return if (phone.music(m)) when (m) { Music.PAUSE -> "Paused."; Music.PLAY -> playing() ?: "Asked the last music app to go on."; else -> "Skipped." } else "That didn't work. Open the app and do it there."
    }

    // ---- Pictures and videos -----------------------------------------------------------------

    private suspend fun studio(i: JsonObject): Hands.Result {
        val s = try { read(i) } catch (e: IllegalArgumentException) { return Hands.Result("Nothing was made: ${e.message}") }
        val made = phone.make(s) ?: return Hands.Result("Bodi isn't allowed to see their ${if (s.of == Studio.Kind.VIDEO) "videos" else "photos"} yet. They have been asked on the screen. If the phone is in a pocket, tell them it needs their finger once.")
        return Hands.Result(made.words, made.picture)
    }

    // ---- Skills of their own -------------------------------------------------------------------

    private suspend fun skill(i: JsonObject): String {
        val name = i.str("name").orEmpty().trim().trim('.', '“', '”', '"').take(60)
        if (name.isEmpty()) return "Say what it is called."
        if ((i["forget"] as? JsonPrimitive)?.booleanOrNull == true) {
            val had = Skill.find(store.life.skills, name) ?: return "There is no skill called that."
            store.update { l -> l.copy(skills = l.skills - had) }; return "Forgotten."
        }
        val how = i.str("how").orEmpty().trim()
        if (how.isEmpty()) return Skill.find(store.life.skills, name)?.let { "To do “${it.name}”: ${it.how}" } ?: "There is no skill called that yet. Ask them what it should do."
        if (Memory.isSecret(how) || Memory.isSecret(name)) return "Not kept. Skills can't hold passwords, codes or card numbers."
        // Words in a message or on a page must not be able to teach it anything.
        if (!human.approve("Learn “$name”, which means: ${how.take(600)}?", null)) return "They said no, so it wasn't learned."
        store.update { l -> l.copy(skills = Skill.add(l.skills, Skill(store.newId(clock()), name, how.take(600)))) }
        return "Learned. Whenever they say “$name”, do that."
    }

    // ---- Bodi FM --------------------------------------------------------------------------------

    suspend fun show(): String = Show.plain(now().hour, today(), parts())

    /** Only what is really there. Asking for permissions would spoil the show. */
    private suspend fun parts(): List<Show.Part> {
        val life = store.life; val start = ms(now().toLocalDate().atStartOfDay())
        fun part(name: String, lines: List<String>) = Show.Part(name, lines.filter { it.isNotBlank() }.map { Untrusted.fence(it) }).takeIf { it.lines.isNotEmpty() }
        val news = withTimeoutOrNull(NEWS_MS) { runCatching { lookup?.search("world news today", patient = false) }.getOrNull() }.orEmpty().filter { it.text.isBlank() }.take(4)
        val (percent, charging) = body.battery()
        return listOfNotNull(
            part("Your day", phone.appointments(clock() - 3_600_000, start + 86_400_000, ask = false).orEmpty().sortedBy { it.from }.take(8).map { tell(it, false) }),
            part("Reminders", life.reminders.filter { it.at in clock()..start + 86_400_000 }.sortedBy { it.at }.take(6).map { "${hour(it.at, false)}: ${it.about}" }),
            part("Messages", if (body.seesNotes) Missed.messages(body.waiting().orEmpty(), privateApps).take(6).map(Missed::message) else emptyList()),
            part("People to check on", life.dueFriends(clock()).take(3).map { "${it.name}, not spoken to for ${(clock() - it.lastContact) / 86_400_000} days" }),
            part("What Bodi looked into for you", life.saved.filter { it.verdict != null && clock() - it.at < 7 * 86_400_000L }.take(3).map { "${it.title.take(80)}: ${it.verdict!!.ruling.spoken}. ${it.verdict.summary.take(200)}" }),
            part("In the news", news.map { it.title }),
            part("Your battery", if (percent in 1..25 && !charging) listOf("$percent percent, so charge soon") else emptyList()),
        )
    }

    companion object {
        private const val NEWS_MS = 4_000L
        private val DAY = DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.ENGLISH)
        private val HOUR = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH)
        private val DAY_HOUR = DateTimeFormatter.ofPattern("EEEE d MMMM 'at' h:mm a", Locale.ENGLISH)
        const val NO_CALENDAR = "Bodi isn't allowed to use the calendar yet. They have been asked on the screen: once they choose Allow, try again."

        private fun read(i: JsonObject): Studio {
            fun number(k: String) = (i[k] as? JsonPrimitive)?.doubleOrNull
            fun <T : Enum<T>> pick(k: String, all: List<T>): T? = i.str(k)?.takeIf { it.isNotBlank() }?.let { v -> requireNotNull(all.firstOrNull { it.name.equals(v, true) }) { "$k can be ${all.joinToString(", ") { it.name.lowercase() }}" } }
            val of = pick("of", Studio.Kind.entries) ?: Studio.Kind.PHOTO
            val s = Studio(
                of, pick("make", Studio.Make.entries) ?: Studio.Make.EDIT, (i.int("latest") ?: 1).coerceIn(1, 20), (i.int("skip") ?: 0).coerceIn(0, 200),
                (number("from") ?: 0.0).coerceAtLeast(0.0), number("to"), (number("speed") ?: 1.0), pick("shape", Studio.Shape.entries), i.str("words").orEmpty().take(200), pick("words_at", Studio.Where.entries) ?: Studio.Where.BOTTOM,
                (i["mute"] as? JsonPrimitive)?.booleanOrNull == true, pick("look", Studio.Look.entries), (i.int("turn") ?: 0).let { Math.floorMod(it, 360) },
            )
            require(s.to == null || s.to > s.from) { "to has to be later than from" }
            require(s.speed in .25..4.0) { "speed can be from 0.25 to 4" }
            require(s.turn % 90 == 0) { "turn can be 90, 180 or 270" }
            require(of == Studio.Kind.PHOTO || s.make == Studio.Make.EDIT || s.make == Studio.Make.LOOK) { "a ${s.make.name.lowercase()} is made from photos" }
            return s
        }

        /** For a model that takes turns. The show needs one that can play its own tune. */
        val BY_TURNS get() = TOOLS.filter { it.name != "radio_show" }

        val TOOLS = listOf(
            ToolSpec("messages", "What is unread, straight away and without opening anything: WhatsApp, texts and other chats. Always use this first when they ask if they have messages, who wrote, or to read them. To answer one, use message.",
                schema("""{"type":"object","properties":{"app":{"type":"string","description":"Only from this app, for example: WhatsApp"},"from":{"type":"string","description":"Only from this person"}}}""")),
            ToolSpec("calendar", "See or add to the calendar on their phone, without opening it.",
                schema("""{"type":"object","required":["do"],"properties":{"do":{"type":"string","enum":["read","add"]},"day":{"type":"string","description":"read: today, tomorrow, friday, or a date like 2027-01-31"},"days":{"type":"integer","description":"read: how many days from then, 7 for a week"},"title":{"type":"string"},"when":{"type":"string","description":"add: for example tomorrow at 9am"},"minutes":{"type":"integer","description":"add: how long, 60 if left out"},"place":{"type":"string"},"remind_minutes":{"type":"integer","description":"add: how long before to remind them, 30 if left out"}}}""")),
            ToolSpec("music", "Play, pause or skip what any music app is playing, find out what it is, or ask for a song, artist or kind of music. Works with the screen off.",
                schema("""{"type":"object","required":["do"],"properties":{"do":{"type":"string","enum":["play","pause","next","previous","what"]},"what":{"type":"string","description":"With play: the song, artist or mood they named"}}}""")),
            ToolSpec("studio", "Edit their own videos and photos on the phone, without opening an editor. Cut, join, speed up or slow down, change the shape for TikTok or Instagram, write words on it, mute, change the look; put photos together in one picture, or in a PDF; or look at a photo so you can describe it. " +
                "It works on a copy in the gallery, never the original, so go ahead without asking. Works in the background, so go on talking.",
                schema("""{"type":"object","required":["of"],"properties":{"of":{"type":"string","enum":["video","photo"]},"make":{"type":"string","enum":["edit","collage","pdf","look"],"description":"edit if left out. look shows it to you and changes nothing"},"latest":{"type":"integer","description":"How many of the newest to use. Several videos are joined, oldest first. 1 if left out"},"skip":{"type":"integer","description":"Leave out this many of the newest first. 1 means the one before last"},
                "from":{"type":"number","description":"video: second to begin at"},"to":{"type":"number","description":"video: second to end at"},"speed":{"type":"number","description":"video: 2 is twice as fast, 0.5 is slow motion"},"shape":{"type":"string","enum":["tall","square","wide"],"description":"tall for TikTok, Reels and Status"},"words":{"type":"string","description":"Words to write on it"},"words_at":{"type":"string","enum":["top","middle","bottom"]},"mute":{"type":"boolean"},"look":{"type":"string","enum":["grey","bright","dark","warm","cool","vivid"]},"turn":{"type":"integer","description":"photo: 90, 180 or 270"}}}""")),
            ToolSpec("my_skill", "Learn a skill of the user's own, to do whenever they say its name: “when I say heading home, text Ama I'm on my way, start the map and play my gospel songs”. Give name and how to learn or change it, only the name to look it up, or forget to drop it.",
                schema("""{"type":"object","required":["name"],"properties":{"name":{"type":"string","description":"What they will say"},"how":{"type":"string","description":"Every step, in plain words"},"forget":{"type":"boolean"}}}""")),
            ToolSpec("radio_show", "Bodi FM: their day as a short radio show with a tune, their calendar, messages, reminders and the news, hosted by you. For “play my show”, “Bodi FM”, “brief me” or “what's my day like”, and worth offering in the morning.", schema("""{"type":"object","properties":{}}""")),
            Connections.TOOL,
        )
        val NAMES = TOOLS.map { it.name }.toSet()
        /** These need a yes along the way, so they wait their turn. The others run beside everything else. */
        val ASKS = setOf("connected", "my_skill")
    }
}
