package app.bodi.core.life

import app.bodi.core.action.Picture
import app.bodi.core.agent.Route
import app.bodi.core.agent.Unfinished
import app.bodi.core.claims.ClaimVerdict
import app.bodi.core.claims.Moment
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.time.ZoneId
import java.util.Base64

@Serializable
data class Saved(
    val id: Long, val at: Long, val title: String, val moment: Moment,
    val verdict: ClaimVerdict? = null, val attempts: Int = 0, val problem: String = "",
) {
    val needsResearch get() = verdict == null && attempts < 3
}

@Serializable
data class Reminder(val id: Long, val at: Long, val about: String, val savedId: Long? = null, /** 0 for once only. */ val everyDays: Int = 0, /** [about] is something for Bodi to do then, and not to be reminded of. */ val task: Boolean = false, /** What they really said when they set it. */ val said: String = "") {
    /**
     * The next time a repeating one is due, at the same time of day even when the clocks change.
     * Days missed while the phone was off are skipped, not all announced together.
     */
    fun next(now: Long, zone: ZoneId): Reminder? {
        if (everyDays <= 0) return null
        var t = Instant.ofEpochMilli(at).atZone(zone)
        do t = t.plusDays(everyDays.toLong()) while (t.toInstant().toEpochMilli() <= now)
        return copy(at = t.toInstant().toEpochMilli())
    }
}
@Serializable data class Friend(val name: String, val everyDays: Int, val lastContact: Long)

/** Something the user taught Bodi to do whenever they say its [name]. */
@Serializable
data class Skill(val id: Long, val name: String, val how: String) {
    companion object {
        private const val MOST = 40
        private fun plain(s: String) = s.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
        fun find(all: List<Skill>, said: String) = all.firstOrNull { plain(it.name) == plain(said) }
        fun add(all: List<Skill>, new: Skill) = (listOf(new) + all.filterNot { plain(it.name) == plain(new.name) }).take(MOST)
    }
}

@Serializable
data class Life(
    val saved: List<Saved> = emptyList(),
    val reminders: List<Reminder> = emptyList(),
    val friends: List<Friend> = emptyList(),
    val routes: List<Route> = emptyList(),
    val timings: List<Timing> = emptyList(),
    val facts: List<Fact> = emptyList(),
    val history: List<Event> = emptyList(),
    val keepHistory: Boolean = true,
    /** What Bodi has worked out about using the apps on this phone. */
    val lessons: List<Lesson> = emptyList(),
    /** Skills the user has taught Bodi. */
    val skills: List<Skill> = emptyList(),
    /** What is to be done whenever something happens, and what has been done about it. */
    val orders: List<Order> = emptyList(),
    val handled: List<Handled> = emptyList(),
    /** A long task that was stopped part-way. */
    val unfinished: Unfinished? = null,
) {
    fun dueFriends(now: Long) = friends.filter { now - it.lastContact >= it.everyDays * DAY }.sortedBy { it.lastContact + it.everyDays * DAY }

    /** Oldest first, and gives up after three failures so one bad item can't use up someone's credit. */
    fun toResearch() = saved.filter { it.needsResearch }.sortedBy { it.at }

    companion object { const val DAY = 86_400_000L }
}

/** Everything Bodi remembers, in one small private file on the phone. */
class LifeStore(private val file: File) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val listeners = ArrayList<(Life) -> Unit>()

    @Volatile var life: Life = load()
        private set

    @Synchronized
    fun update(change: (Life) -> Life): Life {
        val next = change(life)
        if (next == life) return life
        file.parentFile?.mkdirs()
        // Written beside, then swapped in, so a dead battery can't leave half a file.
        val tmp = File(file.path + ".tmp")
        tmp.writeText(json.encodeToString(Life.serializer(), next))
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        (life.saved - next.saved.toSet()).filter { old -> next.saved.none { it.id == old.id && it.needsResearch } }.forEach { forgetPictures(it.id) }
        life = next
        listeners.toList().forEach { it(next) }
        return next
    }

    // ---- Pictures of a saved video, kept only until it has been researched

    private val pictures = File(file.absoluteFile.parentFile, "pictures")

    @Synchronized
    fun addPicture(savedId: Long, p: Picture) {
        if (life.saved.none { it.id == savedId && it.needsResearch }) return
        pictures.mkdirs()
        val n = pictureFiles(savedId).size
        File(pictures, "$savedId-$n.jpg").writeBytes(Base64.getDecoder().decode(p.jpegBase64))
    }

    /** Sizes are not kept, as nothing needs them once a picture is stored. */
    fun pictures(savedId: Long): List<Picture> = pictureFiles(savedId).map { Picture(Base64.getEncoder().encodeToString(it.readBytes()), 0, 0) }

    private fun forgetPictures(savedId: Long) = pictureFiles(savedId).forEach { it.delete() }
    private fun pictureFiles(savedId: Long) = pictures.listFiles { f -> f.name.startsWith("$savedId-") }.orEmpty().sortedBy { it.name }

    @Synchronized fun onChange(listener: (Life) -> Unit): () -> Unit { listeners += listener; return { synchronized(this) { listeners -= listener } } }

    /** Unique even when two things are saved in the same millisecond. */
    @Synchronized
    fun newId(now: Long) = maxOf(now, (life.saved.map { it.id } + life.reminders.map { it.id } + life.facts.map { it.id } + life.history.map { it.id } + life.lessons.map { it.id } + life.skills.map { it.id } + life.orders.map { it.id } + life.handled.map { it.id } + listOfNotNull(life.unfinished?.id)).maxOrNull()?.plus(1) ?: 0)

    private fun load(): Life {
        if (!file.exists()) return Life()
        return runCatching { json.decodeFromString(Life.serializer(), file.readText()) }.getOrElse {
            // Keep the unreadable file: it may be all someone's reminders.
            runCatching { file.copyTo(File(file.path + ".damaged"), overwrite = true) }
            Life()
        }
    }
}
