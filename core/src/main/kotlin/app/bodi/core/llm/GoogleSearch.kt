package app.bodi.core.llm

import app.bodi.core.agent.Tools.str
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** Gemini answering with Google Search, on the user's own key. */
internal class GoogleSearch(private val key: String, private val base: String, model: String, private val sse: Sse, private val clock: () -> Long = System::currentTimeMillis) {
    /** Which models may search for free differs, and changes. The one that worked goes first. */
    private val models = ArrayList(listOf(model, "gemini-2.5-flash-lite", "gemini-2.5-flash").distinct())
    private var restUntil = 0L

    suspend fun ask(question: String): Reply? {
        if (key.isBlank() || clock() < restUntil) return null
        var problem: LlmException? = null
        for (m in models.toList()) try {
            val r = once(m, question)
            // An answer from memory is not what was asked for.
            if (r.sources.isEmpty() || r.text.isEmpty()) continue
            models.remove(m); models.add(0, m)
            return r
        } catch (e: LlmException) { problem = e }
        // Used up for now, or not part of this key's plan. Asking every time would only keep the user waiting.
        if (problem != null) restUntil = clock() + REST_MS
        return null
    }

    private suspend fun once(model: String, question: String): Reply {
        val text = StringBuilder()
        val sources = LinkedHashMap<String, Source>()
        val body = buildJsonObject {
            putJsonObject("systemInstruction") { putJsonArray("parts") { addJsonObject { put("text", LOOK_UP) } } }
            putJsonArray("contents") { addJsonObject { put("role", "user"); putJsonArray("parts") { addJsonObject { put("text", question) } } } }
            putJsonArray("tools") { addJsonObject { putJsonObject("googleSearch") {} } }
        }
        sse.post("$base/models/$model:streamGenerateContent?alt=sse", mapOf("x-goog-api-key" to key), body.toString(), tries = 1) { data ->
            val c = (runCatching { Json.parseToJsonElement(data).jsonObject }.getOrNull()?.get("candidates") as? JsonArray)?.firstOrNull() as? JsonObject ?: return@post
            ((c["content"] as? JsonObject)?.get("parts") as? JsonArray)?.forEach { p -> (p as? JsonObject)?.takeIf { it["thought"]?.toString() != "true" }?.str("text")?.let(text::append) }
            ((c["groundingMetadata"] as? JsonObject)?.get("groundingChunks") as? JsonArray)?.forEach { g ->
                val w = (g as? JsonObject)?.get("web") as? JsonObject ?: return@forEach
                w.str("uri")?.let { sources[it] = Source(it, w.str("title").orEmpty()) }
            }
        }
        return Reply(Message(Role.ASSISTANT, text.toString().trim()), Stop.DONE, sources.values.toList())
    }

    private companion object { const val REST_MS = 10 * 60_000L }
}
