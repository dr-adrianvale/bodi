package app.bodi.core.llm

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import okhttp3.OkHttpClient

/** The AI services Bodi knows how to set up. [fast] and [deep] are used until the user names other models. */
enum class Provider(
    val title: String, val baseUrl: String, val fast: String, val deep: String,
    /** Where to get a key. */
    val keyPage: String,
    /** What the user should know before choosing it. */
    val note: String,
    private val dialect: Dialect = Dialect.PLAIN,
) {
    CLAUDE(
        "Claude", "https://api.anthropic.com", ClaudeLlm.FAST_MODEL, ClaudeLlm.DEEP_MODEL, "https://platform.claude.com/settings/keys",
        "Paid. Searches the whole web to check facts, so it finds the most.",
    ),
    GEMINI(
        "Gemini", "https://generativelanguage.googleapis.com/v1beta/openai", "gemini-flash-lite-latest", "gemini-flash-latest", "https://aistudio.google.com/apikey",
        "Has a free plan with daily limits. On the free plan, Google may use what Bodi sends, including words on your screen, to improve its products. Looks things up with Google when your plan allows it, and otherwise in Wikipedia and world news.", Dialect.GEMINI,
    ),
    OPENAI(
        "OpenAI", "https://api.openai.com/v1", "gpt-6-luna", "gpt-6.2-sol", "https://platform.openai.com/api-keys",
        "Paid. A ChatGPT subscription does not include a key. $NO_SEARCH", Dialect.OPENAI,
    ),
    OPENROUTER(
        "OpenRouter", "https://openrouter.ai/api/v1", "openrouter/free", "openrouter/free", "https://openrouter.ai/settings/keys",
        "One key for many models. Starts with free ones, which vary in quality and may keep what Bodi sends. $NO_SEARCH", Dialect.OPENROUTER,
    ),
    OTHER("Other", "", "", "", "", "Any service with an OpenAI-style address, or a model on your own computer. $NO_SEARCH");

    /** Null until there is enough to connect with. */
    fun connect(key: String, url: String = "", fastModel: String = "", deepModel: String = "", client: OkHttpClient = Sse.defaultClient): Llm? {
        val quick = fastModel.trim().ifEmpty { fast }
        val thorough = deepModel.trim().ifEmpty { deep }.ifEmpty { quick }
        // An address typed for another service must never be used here, or it would be sent this key.
        val address = if (this == OTHER) url.trim() else baseUrl
        if (address.isEmpty() || quick.isEmpty() || (key.isBlank() && this != OTHER)) return null
        return if (this == CLAUDE) ClaudeLlm(key.trim(), quick, thorough, address, client)
        else OpenAiStyleLlm(key.trim(), address, quick, thorough, client, dialect)
    }

    companion object {
        /** Makes sure the key and both models answer. Null means they do; otherwise, what to tell the user. */
        suspend fun check(llm: Llm): String? = try {
            coroutineScope {
                Tier.entries.map { tier ->
                    // With a tool, because Bodi always sends some, and a model without them is no use to it.
                    async { llm.ask(Request("Reply with the word ready.", listOf(Message(Role.USER, "Are you ready?")), listOf(app.bodi.core.agent.Tools.LOOK), tier, maxTokens = 1024)) }
                }.awaitAll()
            }
            null
        } catch (e: LlmException) {
            e.spoken
        }
    }
}

private const val NO_SEARCH = "To check facts, Bodi looks them up itself in Wikipedia and world news, which finds less than a full web search."

/** Where services that share the "chat completions" format differ in ways that break tasks. */
enum class Dialect { PLAIN, GEMINI, OPENAI, OPENROUTER }
