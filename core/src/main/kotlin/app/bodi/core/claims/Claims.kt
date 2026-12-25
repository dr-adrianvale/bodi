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

class ClaimChecker(private val llm: Llm) {

    /** An immediate, clearly unsourced reaction, while the real check runs. */
    suspend fun quickTake(moment: Moment, claim: String?, picture: Picture?, onText: (String) -> Unit): String =
        llm.ask(Request(Prompts.QUICK_TAKE, listOf(question(moment, claim, picture)), maxTokens = 1024), onText).text

    /** Looks it up. [thorough] uses the stronger model and takes longer. */
    suspend fun research(moment: Moment, claim: String?, picture: Picture? = null, thorough: Boolean = true): ClaimVerdict {
        var messages = listOf(question(moment, claim, picture))
        val found = LinkedHashMap<String, Source>()
        var nudged = false
        repeat(8) {
            val reply = llm.ask(
                Request(
                    Prompts.RESEARCH, messages, listOf(REPORT), if (thorough) Tier.DEEP else Tier.FAST,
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
                    val verdict = call?.let { parse(it.input, found.values.toList(), llm.canSearchWeb) }
                    if (verdict != null) return verdict
                    if (nudged) throw LlmException("I couldn't reach a clear answer on that.", true)
                    nudged = true
                    val nudge: Part = if (call != null) Part.ToolResult(call.id, "The report was incomplete. Call report_verdict again with every field.", isError = true)
                    else Part.Text("Now call report_verdict with your conclusion.")
                    messages = messages + reply.message + Message(Role.USER, listOf(nudge))
                }
            }
        }
        throw LlmException("I couldn't reach a clear answer on that.", true)
    }

    private fun question(m: Moment, claim: String?, picture: Picture?) = Message(
        Role.USER,
        buildList {
            picture?.let { add(Part.Image(it)) }
            add(Part.Text(buildString {
                append("App: ").append(m.app).append('\n')
                if (m.link.isNotBlank()) append("Link: ").append(m.link).append('\n')
                append("<captured_screen>\n").append(m.screenText.take(6000)).append("\n</captured_screen>\n")
                if (m.heard.isNotBlank()) append("<heard>\n").append(m.heard.takeLast(6000)).append("\n</heard>\n")
                append(if (claim.isNullOrBlank()) "The user asks: is this true?" else "The user asks whether this is true: $claim")
            }))
        },
    )

    companion object {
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
