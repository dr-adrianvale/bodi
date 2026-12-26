package app.bodi.core.claims

import app.bodi.core.agent.Tools.str
import app.bodi.core.agent.schema
import app.bodi.core.llm.Part
import app.bodi.core.llm.Source
import app.bodi.core.llm.ToolSpec
import app.bodi.core.safety.Untrusted
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/** [text] is empty when only the headline is known. */
data class Found(val url: String, val title: String, val text: String = "")

/** Looks things up without an AI service, so facts can be checked whichever one the user has. */
interface Lookup {
    /** [patient] when nobody is waiting for the answer, so slow sources get their time. */
    suspend fun search(words: String, patient: Boolean): List<Found>
    suspend fun read(url: String): String?
    /** When the website's name was registered, or null if that isn't known. */
    suspend fun registered(site: String): Instant?
}

/** Free public services that need no key: Wikipedia, GDELT's index of world news, and the domain registries. */
class WebLookup(
    private val wiki: String = "https://en.wikipedia.org/w/api.php",
    private val news: String = "https://api.gdeltproject.org/api/v2/doc/doc",
    private val registry: String = "https://rdap.org/domain/",
    private val client: OkHttpClient = OkHttpClient.Builder().connectTimeout(6, TimeUnit.SECONDS).callTimeout(12, TimeUnit.SECONDS).build(),
    /** The news index allows one question every five seconds, and often takes twenty to answer. */
    private val newsGapMs: Long = 5500,
) : Lookup {

    private val slowClient = client.newBuilder().readTimeout(40, TimeUnit.SECONDS).callTimeout(45, TimeUnit.SECONDS).build()
    private val newsTurn = Mutex()
    private var lastNews = 0L

    override suspend fun search(words: String, patient: Boolean): List<Found> = coroutineScope {
        val known = async { wikipedia(words) }
        val recent = async { withTimeoutOrNull(if (patient) 60_000 else 5_000) { headlines(words) }.orEmpty() }
        known.await() + recent.await()
    }

    private suspend fun wikipedia(words: String): List<Found> {
        val url = wiki.toHttpUrl().newBuilder().apply {
            mapOf(
                "action" to "query", "format" to "json", "formatversion" to "2", "generator" to "search", "gsrsearch" to words, "gsrlimit" to "4",
                "prop" to "extracts|info", "inprop" to "url", "exintro" to "1", "explaintext" to "1", "exchars" to "900", "exlimit" to "4",
            ).forEach { (k, v) -> addQueryParameter(k, v) }
        }.build().toString()
        val pages = (json(url)?.get("query") as? JsonObject)?.get("pages") as? JsonArray ?: return emptyList()
        return pages.filterIsInstance<JsonObject>().mapNotNull { p -> Found(p.str("fullurl") ?: return@mapNotNull null, p.str("title").orEmpty(), p.str("extract").orEmpty()) }
    }

    private suspend fun headlines(words: String): List<Found> = newsTurn.withLock {
        delay(lastNews + newsGapMs - System.currentTimeMillis())
        try { askNews(words) } finally { lastNews = System.currentTimeMillis() }
    }

    private suspend fun askNews(words: String): List<Found> {
        val url = news.toHttpUrl().newBuilder().addQueryParameter("query", words.filter { it.isLetterOrDigit() || it == ' ' }).addQueryParameter("mode", "artlist")
            .addQueryParameter("format", "json").addQueryParameter("maxrecords", "8").addQueryParameter("sort", "hybridrel").build().toString()
        return (json(url, slowClient)?.get("articles") as? JsonArray).orEmpty().filterIsInstance<JsonObject>().mapNotNull { a -> Found(a.str("url") ?: return@mapNotNull null, a.str("title").orEmpty()) }
    }

    override suspend fun read(url: String): String? = get(url)?.let(::words)?.takeIf { it.length > 200 }

    override suspend fun registered(site: String): Instant? = runCatching {
        (json(registry + site)?.get("events") as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
            .firstOrNull { it.str("eventAction") == "registration" }?.str("eventDate")?.let(Instant::parse)
    }.getOrNull()

    private suspend fun json(url: String, with: OkHttpClient = client) = get(url, with)?.let { runCatching { Json.parseToJsonElement(it).jsonObject }.getOrNull() }

    private suspend fun get(url: String, with: OkHttpClient = client): String? {
        val at = url.toHttpUrlOrNull() ?: return null
        val call = with.newCall(Request.Builder().url(at).header("User-Agent", "Mozilla/5.0 (Android) FactCheck/1.0").build())
        return suspendCancellableCoroutine { waiting ->
            // Hangs up at once when the user says stop, or when a slow source has had its time.
            waiting.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = waiting.resume(null)
                override fun onResponse(call: Call, response: Response) = waiting.resume(
                    // Enough for any article, and a page that never ends can't fill the phone.
                    response.use { r -> runCatching { if (r.isSuccessful) r.peekBody(1_500_000).string() else null }.getOrNull() },
                )
            })
        }
    }

    companion object {
        private val HIDDEN = Regex("(?is)<(script|style|noscript|svg|nav|header|footer|form|aside)\\b.*?</\\1\\s*>|<!--.*?-->")
        private val TAG = Regex("<[^>]*>")
        private val SPACE = Regex("\\s+")
        private val ENTITIES = mapOf("&nbsp;" to " ", "&quot;" to "\"", "&#39;" to "'", "&rsquo;" to "'", "&lt;" to "<", "&gt;" to ">", "&amp;" to "&")

        /** The readable part of a web page. */
        internal fun words(html: String): String {
            var t = TAG.replace(HIDDEN.replace(html, " "), " ")
            ENTITIES.forEach { (k, v) -> t = t.replace(k, v) }
            return SPACE.replace(t, " ").trim().take(6000)
        }
    }
}

/** Lets a model that can't search use [Lookup], and remembers what was really found. */
internal class Library(private val lookup: Lookup, private val patient: Boolean, private val now: () -> Instant = Instant::now) {
    private val offered = HashMap<String, String>()
    /** Only pages whose words the model was given. A headline alone is not evidence. */
    val seen = LinkedHashMap<String, Source>()
    /** Something came back, so the answer does not rest on the model's memory alone. */
    var useful = false; private set

    suspend fun answer(call: Part.ToolCall): Part.ToolResult {
        val said = when (call.name) {
            SEARCH.name -> search(call.input.str("words").orEmpty())
            READ.name -> read(call.input.str("url").orEmpty())
            else -> age(call.input.str("site").orEmpty())
        }
        return Part.ToolResult(call.id, Untrusted.fence(said))
    }

    private suspend fun search(words: String): String {
        if (words.isBlank()) return "Give the words to search for."
        val found = lookup.search(words.take(200), patient)
        if (found.isEmpty()) return "Nothing found. Try fewer or plainer words."
        useful = true
        return found.joinToString("\n\n") { f ->
            offered[f.url] = f.title
            if (f.text.isNotBlank()) seen[f.url] = Source(f.url, f.title)
            "${f.title}\n${f.url}\n" + f.text.ifBlank { "(headline only: use read_page before relying on it)" }
        }
    }

    private suspend fun read(url: String): String {
        // Only pages a search returned, so words on the user's screen can't send Bodi to an address of a stranger's choosing.
        val title = offered[url] ?: return "You can only read a page that search returned."
        val text = lookup.read(url) ?: return "That page couldn't be read. Try another."
        seen[url] = Source(url, title)
        return text
    }

    private suspend fun age(site: String): String {
        val name = ClaimChecker.site(if ("://" in site) site else "https://$site") ?: return "That isn't a website's name."
        return lookup.registered(name)?.let { useful = true; "$name was registered ${ago(it, now())}." } ?: "It isn't known when $name was registered."
    }

    companion object {
        val SEARCH = ToolSpec("search", "Search Wikipedia and world news. Short, plain words work best. Search several times with different words, including for complaints and warnings.",
            schema("""{"type":"object","additionalProperties":false,"required":["words"],"properties":{"words":{"type":"string"}}}"""))
        val READ = ToolSpec("read_page", "Read a page that search returned. You may only use a page as a source after reading it. Wikipedia results are already read.",
            schema("""{"type":"object","additionalProperties":false,"required":["url"],"properties":{"url":{"type":"string"}}}"""))
        val AGE = ToolSpec("site_age", "Find out when a website was registered. A very new site that takes money is a warning sign, not proof.",
            schema("""{"type":"object","additionalProperties":false,"required":["site"],"properties":{"site":{"type":"string","description":"For example: example.com"}}}"""))
        val ALL = listOf(SEARCH, READ, AGE)

        fun ago(then: Instant, now: Instant): String {
            val days = ChronoUnit.DAYS.between(then, now).coerceAtLeast(0)
            return when { days == 0L -> "today"; days == 1L -> "yesterday"; days < 60 -> "$days days ago"; days < 730 -> "${days / 30} months ago"; else -> "${days / 365} years ago" }
        }
    }
}
