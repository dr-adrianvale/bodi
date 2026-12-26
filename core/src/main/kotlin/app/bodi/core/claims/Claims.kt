package app.bodi.core.claims

import app.bodi.core.agent.Prompts
import app.bodi.core.agent.Tools.str
import app.bodi.core.agent.schema
import app.bodi.core.llm.Llm
import app.bodi.core.llm.LlmException
import app.bodi.core.llm.Message
import app.bodi.core.llm.Part
import app.bodi.core.llm.Request
import app.bodi.core.llm.Role
import app.bodi.core.llm.Source
import app.bodi.core.llm.Stop
import app.bodi.core.llm.Tier
import app.bodi.core.llm.ToolSpec
import app.bodi.core.action.Picture
import app.bodi.core.safety.Redactor
import app.bodi.core.safety.Untrusted
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.net.URI

@Serializable
enum class Ruling(val spoken: String) {
    LEGIT("Legit"), WORKS_WITH_A_CATCH("Works, with a catch"), MISLEADING("Misleading"), SCAM("Scam"), UNPROVEN("Unproven")
}

@Serializable data class SourceLink(val url: String, val title: String)

@Serializable
data class ClaimVerdict(
    val claim: String,
    val ruling: Ruling,
    val summary: String,
    val catch: String = "",
    val sources: List<SourceLink> = emptyList(),
    /** False when the model had no way to look anything up. The user is always told. */
    val checkedLive: Boolean = true,
)

/** What was on screen and what was said when the user asked. */
@Serializable
data class Moment(val app: String, val screenText: String, val heard: String = "", val link: String = "")

/** With a [lookup], facts can be checked by a model that has no search of its own. */
class ClaimChecker(private val llm: Llm, private val lookup: Lookup? = null) {

    /** An immediate, clearly unsourced reaction, while the real check runs. */
    suspend fun quickTake(moment: Moment, claim: String?, picture: Picture?, onText: (String) -> Unit): String =
        llm.ask(Request(Prompts.QUICK_TAKE, listOf(question(moment, claim, listOfNotNull(picture))), maxTokens = 1024), onText).text

    /** Looks it up. [thorough] uses the stronger model and takes longer. */
    suspend fun research(moment: Moment, claim: String?, pictures: List<Picture> = emptyList(), thorough: Boolean = true): ClaimVerdict {
        var messages = listOf(question(moment, claim, pictures))
        val found = LinkedHashMap<String, Source>()
        val library = lookup?.takeUnless { llm.canSearchWeb }?.let { Library(it, patient = thorough) }
        var nudged = false
        repeat(if (library == null) 8 else 12) { round ->
            val reply = llm.ask(
                Request(
                    Prompts.RESEARCH, messages, if (library == null) listOf(REPORT) else Library.ALL + REPORT, if (thorough) Tier.DEEP else Tier.FAST,
                    webSearch = llm.canSearchWeb, maxTokens = if (thorough) 16_000 else 6_000,
                ),
            )
            reply.sources.forEach { found[it.url] = it }
            when (reply.stop) {
                Stop.REFUSED -> throw LlmException("I couldn't research that one.", false)
                Stop.TRUNCATED -> throw LlmException("That research ran too long. I'll try again later.", true)
                Stop.PAUSED -> messages = messages + reply.message
                else -> {
                    val call = reply.toolCalls.firstOrNull { it.name == REPORT.name }
                    library?.let { found += it.seen }
                    val verdict = call?.let { parse(it.input, found.values.toList(), llm.canSearchWeb || library?.useful == true) }
                    if (verdict != null) return verdict
                    if (library != null && call == null && reply.toolCalls.isNotEmpty()) {
                        val answers = reply.toolCalls.map { library.answer(it) }
                        val hurry = if (round >= 8) listOf(Part.Text("That is enough searching. Now call report_verdict.")) else emptyList()
                        messages = messages + reply.message + Message(Role.USER, answers + hurry)
                        return@repeat
                    }
                    if (nudged) throw LlmException("I couldn't reach a clear answer on that.", true)
                    nudged = true
                    // Every call needs its own answer, even when one reply holds several.
                    val nudges: List<Part> = reply.toolCalls.map { Part.ToolResult(it.id, "The report was incomplete. Call report_verdict again with every field.", isError = true) }
                        .ifEmpty { listOf(Part.Text("Now call report_verdict with your conclusion.")) }
                    messages = messages + reply.message + Message(Role.USER, nudges)
                }
            }
        }
        throw LlmException("I couldn't reach a clear answer on that.", true)
    }

    private fun question(m: Moment, claim: String?, pictures: List<Picture>) = Message(
        Role.USER,
        buildList {
            pictures.forEach { add(Part.Image(it)) }
            add(Part.Text(buildString {
                if (pictures.size > 1) append("The pictures were taken a moment apart while the video played.\n")
                append("App: ").append(outside(m.app)).append('\n')
                if (m.link.isNotBlank()) append("Link: ").append(cleanLink(m.link)).append('\n')
                append("<captured_screen>\n").append(outside(m.screenText.take(6000))).append("\n</captured_screen>\n")
                if (m.heard.isNotBlank()) append("<heard>\n").append(outside(m.heard.takeLast(6000))).append("\n</heard>\n")
                append(if (claim.isNullOrBlank()) "The user asks: is this true?" else "The user asks whether this is true: $claim")
            }))
        },
    )

    /** Strangers' words, made safe to send: no secrets in them, and no way to pose as the user. */
    private fun outside(text: String) = Untrusted.fence(Redactor.redact(text))

    companion object {
        /** Keeps what identifies a page and drops anything that could be someone's login. */
        internal fun cleanLink(url: String): String {
            val query = url.substringAfter('?', "").substringBefore('#')
            val kept = query.split('&').filter { it.isNotEmpty() && !PERSONAL.containsMatchIn(it.substringBefore('=')) && it.length < 60 }
            return url.substringBefore('?').substringBefore('#') + if (kept.isEmpty()) "" else kept.joinToString("&", "?")
        }
        private val PERSONAL = Regex("token|key|auth|code|sess|sig|pass|mail|otp|user|uid|secret|phone", RegexOption.IGNORE_CASE)

        internal val REPORT = ToolSpec(
            "report_verdict", "Give the final conclusion. Call exactly once, after searching.",
            schema(
                """{"type":"object","additionalProperties":false,"required":["claim","ruling","summary","catch","source_urls"],"properties":{
                "claim":{"type":"string","description":"The main claim in one plain sentence"},
                "ruling":{"type":"string","enum":["legit","works_with_a_catch","misleading","scam","unproven"]},
                "summary":{"type":"string"},
                "catch":{"type":"string","description":"What was left out, or empty"},
                "source_urls":{"type":"array","items":{"type":"string"},"description":"Addresses of the search results you relied on"}}}""",
            ),
        )

        /**
         * Accepts a verdict only as far as its evidence goes.
         *
         * Links must be pages the search really returned, so an invented source cannot appear. A firm
         * "legit" or "scam" needs two independent sites; calling an honest person a scammer, or a scam
         * safe, are the two worst things this feature could do.
         */
        internal fun parse(o: JsonObject, found: List<Source>, live: Boolean): ClaimVerdict? {
            val ruling = o.str("ruling")?.let { r -> Ruling.entries.firstOrNull { it.name.equals(r, true) } } ?: return null
            val summary = o.str("summary")?.takeIf { it.isNotBlank() } ?: return null
            val claim = o.str("claim")?.takeIf { it.isNotBlank() } ?: return null
            val byUrl = found.associateBy { key(it.url) }
            val cited = (o["source_urls"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                .mapNotNull { byUrl[key(it)] }.distinctBy { it.url }
            val sites = cited.mapNotNull { site(it.url) }.distinct().size
            val needed = when (ruling) { Ruling.LEGIT, Ruling.SCAM -> 2; Ruling.UNPROVEN -> 0; else -> 1 }
            val enough = sites >= needed
            return ClaimVerdict(
                claim, if (enough) ruling else Ruling.UNPROVEN,
                if (enough) summary else "I couldn't find enough independent evidence to be sure. What I did find leans towards: ${ruling.spoken.lowercase()}. $summary",
                o.str("catch").orEmpty(), cited.map { SourceLink(it.url, it.title) }, live,
            )
        }

        private fun key(url: String) = url.trim().substringBefore('#').trimEnd('/').removePrefix("https://").removePrefix("http://").removePrefix("www.")

        /** `news.bbc.co.uk` and `www.bbc.co.uk` are one source, not two. */
        internal fun site(url: String): String? {
            val host = runCatching { URI(url).host }.getOrNull()?.lowercase()?.removePrefix("www.") ?: return null
            val p = host.split('.')
            val secondLevel = p.size >= 3 && p.last().length == 2 && p[p.size - 2] in setOf("co", "com", "org", "gov", "ac", "net", "edu")
            return p.takeLast(if (secondLevel) 3 else 2).joinToString(".")
        }
    }
}
