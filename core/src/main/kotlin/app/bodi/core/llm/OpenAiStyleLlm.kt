package app.bodi.core.llm

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.OkHttpClient

/**
 * Any service that speaks the widely copied "chat completions" format: OpenAI, Gemini's
 * compatible endpoint, OpenRouter, Groq, or a model running on the user's own computer.
 *
 * There is no standard for web search in this format, so research says when it had no live sources.
 */
class OpenAiStyleLlm(
    private val apiKey: String,
    baseUrl: String,
    private val fastModel: String,
    private val deepModel: String = fastModel,
    client: OkHttpClient = Sse.defaultClient,
    private val dialect: Dialect = Dialect.PLAIN,
) : Llm {
    private val url = baseUrl.trimEnd('/') + "/chat/completions"
    private val sse = Sse(client)
    override val canSearchWeb = false
    override val contextLimit = 24_000
    override suspend fun warm() = sse.warm(url)

    override suspend fun ask(request: Request, onText: (String) -> Unit): Reply {
        val reader = Reader(onText)
        val headers = if (apiKey.isBlank()) emptyMap() else mapOf("Authorization" to "Bearer $apiKey")
        sse.post(url, headers, body(request).toString(), onData = reader::accept)
        return reader.reply()
    }

    /** Only Gemini offers this on a free key, at another address, and not for every model or without end. */
    private val google = if (dialect == Dialect.GEMINI) GoogleSearch(apiKey, baseUrl.trimEnd('/').removeSuffix("/openai"), fastModel, sse) else null
    override suspend fun lookUp(question: String) = google?.ask(question)

    internal fun body(r: Request): JsonObject = buildJsonObject {
        val model = if (r.tier == Tier.FAST) fastModel else deepModel
        put("model", model)
        put("stream", true)
        when (dialect) {
            // OpenAI accepts tools in this format only with reasoning off.
            Dialect.OPENAI -> put("reasoning_effort", if (r.tools.isNotEmpty()) "none" else "low")
            Dialect.GEMINI -> put("reasoning_effort", if (r.tier == Tier.FAST) "minimal" else "medium")
            else -> {}
        }
        putJsonArray("messages") {
            addJsonObject { put("role", "system"); put("content", r.system) }
            r.messages.forEach { m ->
                if (m.role == Role.ASSISTANT) addJsonObject {
                    put("role", "assistant")
                    val text = m.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }
                    if (text.isEmpty()) put("content", JsonNull) else put("content", text)
                    // A router may pick another model next time, and one model's reasoning means nothing to another.
                    if (dialect == Dialect.OPENROUTER && !model.startsWith("openrouter/")) m.parts.firstNotNullOfOrNull { it as? Part.Opaque }?.let { put("reasoning_details", it.json) }
                    val calls = m.parts.filterIsInstance<Part.ToolCall>()
                    if (calls.isNotEmpty()) putJsonArray("tool_calls") {
                        calls.forEach { c ->
                            addJsonObject {
                                put("id", c.id); put("type", "function")
                                putJsonObject("function") { put("name", c.name); put("arguments", c.input.toString()) }
                                c.extra?.let { put("extra_content", it) }
                            }
                        }
                    }
                } else {
                    // Tool answers must come straight after the call; pictures can only ride in a user turn.
                    m.parts.filterIsInstance<Part.ToolResult>().forEach { t ->
                        addJsonObject { put("role", "tool"); put("tool_call_id", t.callId); put("content", t.text) }
                    }
                    val pictures = m.parts.mapNotNull { (it as? Part.Image)?.picture ?: (it as? Part.ToolResult)?.picture }
                    val sounds = m.parts.filterIsInstance<Part.Sound>()
                    val text = (m.parts.filterIsInstance<Part.Text>().map { it.text } + if (sounds.isNotEmpty() && dialect != Dialect.GEMINI) listOf(UNHEARD) else emptyList()).joinToString("\n")
                    if (text.isNotEmpty() || pictures.isNotEmpty()) addJsonObject {
                        put("role", "user")
                        putJsonArray("content") {
                            if (text.isNotEmpty()) addJsonObject { put("type", "text"); put("text", text) }
                            if (dialect == Dialect.GEMINI) sounds.forEach { s -> addJsonObject { put("type", "input_audio"); putJsonObject("input_audio") { put("data", s.wav); put("format", "wav") } } }
                            pictures.forEach { p ->
                                addJsonObject {
                                    put("type", "image_url")
                                    putJsonObject("image_url") { put("url", "data:image/jpeg;base64,${p.jpegBase64}") }
                                }
                            }
                        }
                    }
                }
            }
        }
        if (r.tools.isNotEmpty()) putJsonArray("tools") {
            r.tools.forEach { t ->
                addJsonObject {
                    put("type", "function")
                    putJsonObject("function") { put("name", t.name); put("description", t.description); put("parameters", if (dialect == Dialect.GEMINI) plain(t.schema) else t.schema) }
                }
            }
        }
    }

    /** Gemini knows a smaller set of schema words. Bodi checks every argument itself, so nothing is lost. */
    private fun plain(e: JsonElement): JsonElement = when (e) {
        is JsonObject -> JsonObject(e.filterKeys { it != "additionalProperties" }.mapValues { plain(it.value) })
        is JsonArray -> JsonArray(e.map(::plain))
        else -> e
    }

    internal class Reader(private val onText: (String) -> Unit) {
        private class Call { var id = ""; var name = ""; var extra: JsonElement? = null; val args = StringBuilder() }

        private val text = StringBuilder()
        private val calls = ArrayList<Call>()
        private val current = HashMap<Int, Call>()
        private val reasoning = ArrayList<JsonObject>()
        private var finish: String? = null
        private var ended = false
        private var input = 0; private var output = 0

        fun accept(data: String) {
            if (data == "[DONE]") { ended = true; return }
            val whole = runCatching { Json.parseToJsonElement(data) }.getOrNull()
            // Gemini wraps an error in a list.
            val e = (whole as? JsonArray)?.firstOrNull() as? JsonObject ?: whole as? JsonObject ?: return
            if (e["error"] is JsonObject) throw LlmException("The AI service is having trouble. Try again in a moment.", retryable = true)
            (e["usage"] as? JsonObject)?.let { u -> input = u.int("prompt_tokens") ?: input; output = u.int("completion_tokens") ?: output }
            val choice = (e["choices"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return
            choice.str("finish_reason")?.let { finish = it }
            val d = choice["delta"] as? JsonObject ?: return
            d.str("content")?.takeIf { it.isNotEmpty() }?.let { text.append(it); onText(it) }
            (d["reasoning_details"] as? JsonArray)?.forEach { (it as? JsonObject)?.let(::reason) }
            (d["tool_calls"] as? JsonArray)?.forEachIndexed { i, t ->
                val o = t as? JsonObject ?: return@forEachIndexed
                val index = o.int("index") ?: i
                val id = o.str("id").orEmpty()
                // Some servers give every call the same number, so a new id also starts a new call.
                val c = current[index]?.takeIf { id.isEmpty() || it.id.isEmpty() || it.id == id } ?: Call().also { calls += it; current[index] = it }
                if (id.isNotEmpty()) c.id = id
                o["extra_content"]?.takeIf { it is JsonObject }?.let { c.extra = it }
                (o["function"] as? JsonObject)?.let { f -> f.str("name")?.let { c.name = it }; f.str("arguments")?.let { c.args.append(it) } }
            }
        }

        /** Reasoning arrives in pieces and has to be sent back whole. */
        private fun reason(o: JsonObject) {
            val last = reasoning.lastOrNull()
            if (last == null || o["type"] != last["type"] || o["index"] != last["index"]) { reasoning += o; return }
            reasoning[reasoning.lastIndex] = JsonObject(
                last + o.filterValues { it !is JsonNull }.mapValues { (k, v) -> if (k in PIECES) JsonPrimitive(last.str(k).orEmpty() + o.str(k).orEmpty()) else v },
            )
        }

        fun reply(): Reply {
            if (!ended && finish == null) throw LlmException("The connection dropped before I got an answer.", retryable = true)
            val parts = ArrayList<Part>()
            if (reasoning.isNotEmpty()) parts += Part.Opaque(JsonArray(reasoning))
            if (text.isNotEmpty()) parts += Part.Text(text.toString())
            calls.forEachIndexed { i, c ->
                val args = if (c.args.isBlank()) JsonObject(emptyMap()) else runCatching { Json.parseToJsonElement(c.args.toString()).jsonObject }.getOrNull()
                parts += Part.ToolCall(c.id.ifEmpty { "call_$i" }, c.name, args ?: buildJsonObject { put(ClaudeLlm.INVALID, c.args.toString()) }, c.extra)
            }
            return Reply(
                Message(Role.ASSISTANT, parts),
                when (finish) {
                    "length" -> Stop.TRUNCATED
                    "content_filter" -> Stop.REFUSED
                    // Some servers say "stop" even when they return tool calls.
                    else -> if (calls.isNotEmpty()) Stop.TOOLS else Stop.DONE
                },
                inputTokens = input, outputTokens = output,
            )
        }

        private companion object { val PIECES = setOf("text", "summary", "data") }

        private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
        private fun JsonObject.int(k: String) = (this[k] as? JsonPrimitive)?.intOrNull
    }
}
