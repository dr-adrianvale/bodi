package app.bodi.core.llm

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.OkHttpClient

/**
 * Claude over the Messages API.
 *
 * Plain HTTP rather than the Java SDK: Bodi supports several providers behind one small interface,
 * and this keeps a reflection-heavy JSON library out of the phone app.
 */
class ClaudeLlm(
    private val apiKey: String,
    private val fastModel: String = FAST_MODEL,
    private val deepModel: String = DEEP_MODEL,
    private val baseUrl: String = "https://api.anthropic.com",
    client: OkHttpClient = Sse.defaultClient,
) : Llm {
    private val sse = Sse(client)
    override val canSearchWeb = true
    override suspend fun warm() = sse.warm(baseUrl)

    override suspend fun ask(request: Request, onText: (String) -> Unit): Reply {
        val reader = Reader(onText)
        val headers = buildMap {
            put("x-api-key", apiKey)
            put("anthropic-version", "2026-10-21")
            if (request.tier == Tier.DEEP) put("anthropic-beta", "server-side-fallback-2026-07-01")
        }
        sse.post("$baseUrl/v1/messages", headers, body(request).toString(), onData = reader::accept)
        return reader.reply()
    }

    override suspend fun lookUp(question: String): Reply? {
        var messages = listOf(Message(Role.USER, question))
        val sources = ArrayList<Source>()
        repeat(3) {
            val r = ask(Request(LOOK_UP, messages, webSearch = true, maxTokens = 1500))
            sources += r.sources
            // A long search pauses, and goes on when it is sent back.
            if (r.stop != Stop.PAUSED) return Reply(r.message, r.stop, sources)
            messages = messages + r.message
        }
        return null
    }

    internal fun body(r: Request): JsonObject = buildJsonObject {
        put("model", if (r.tier == Tier.FAST) fastModel else deepModel)
        put("max_tokens", r.maxTokens)
        put("stream", true)
        putJsonObject("output_config") { put("effort", if (r.tier == Tier.FAST) "low" else "medium") }
        // If a safety classifier declines research about a scam, a fallback model finishes the job.
        if (r.tier == Tier.DEEP) put("fallbacks", "default")
        // Caches everything up to the newest message, so step 10 costs about the same time as step 1.
        putJsonObject("cache_control") { put("type", "ephemeral") }
        putJsonArray("system") {
            addJsonObject {
                put("type", "text"); put("text", r.system)
                putJsonObject("cache_control") { put("type", "ephemeral") }
            }
        }
        if (r.tools.isNotEmpty() || r.webSearch) putJsonArray("tools") {
            r.tools.forEach { t ->
                addJsonObject {
                    put("name", t.name); put("description", t.description); put("input_schema", t.schema)
                    put("eager_input_streaming", true)
                }
            }
            if (r.webSearch) addJsonObject {
                put("type", "web_search_20260318"); put("name", "web_search"); put("max_uses", 6)
                // Called directly, not from generated code: quicker, and every result page is visible to us.
                putJsonArray("allowed_callers") { add("direct") }
            }
        }
        putJsonArray("messages") {
            r.messages.forEach { m ->
                addJsonObject {
                    put("role", m.role.name.lowercase())
                    put("content", buildJsonArray { m.parts.forEach { add(part(it)) } })
                }
            }
        }
    }

    private fun part(p: Part): JsonElement = when (p) {
        is Part.Text -> p.raw ?: buildJsonObject { put("type", "text"); put("text", p.text) }
        is Part.Image -> image(p.picture.jpegBase64)
        is Part.Sound -> buildJsonObject { put("type", "text"); put("text", UNHEARD) }
        is Part.ToolCall -> buildJsonObject { put("type", "tool_use"); put("id", p.id); put("name", p.name); put("input", p.input) }
        is Part.ToolResult -> buildJsonObject {
            put("type", "tool_result"); put("tool_use_id", p.callId)
            if (p.isError) put("is_error", true)
            putJsonArray("content") {
                addJsonObject { put("type", "text"); put("text", p.text) }
                p.picture?.let { add(image(it.jpegBase64)) }
            }
        }
        is Part.Opaque -> p.json
    }

    private fun image(b64: String) = buildJsonObject {
        put("type", "image")
        putJsonObject("source") { put("type", "base64"); put("media_type", "image/jpeg"); put("data", b64) }
    }

    /** Rebuilds the reply from the event stream. */
    internal class Reader(private val onText: (String) -> Unit) {
        private class Block(val start: JsonObject) {
            val text = StringBuilder(); val json = StringBuilder(); val thinking = StringBuilder(); val signature = StringBuilder()
            val citations = ArrayList<JsonElement>()
        }

        private val blocks = sortedMapOf<Int, Block>()
        private var stop: String? = null
        private var ended = false
        private var input = 0; private var cached = 0; private var output = 0

        fun accept(data: String) {
            val e = runCatching { Json.parseToJsonElement(data).jsonObject }.getOrNull() ?: return
            when (e.str("type")) {
                "message_start" -> usage(e["message"]?.jsonObject?.get("usage"))
                "content_block_start" -> blocks[e.int("index")] = Block(e["content_block"]!!.jsonObject)
                "content_block_delta" -> {
                    val b = blocks[e.int("index")] ?: return
                    val d = e["delta"]!!.jsonObject
                    when (d.str("type")) {
                        "text_delta" -> d.str("text").orEmpty().let { b.text.append(it); onText(it) }
                        "input_json_delta" -> b.json.append(d.str("partial_json").orEmpty())
                        "thinking_delta" -> b.thinking.append(d.str("thinking").orEmpty())
                        "signature_delta" -> b.signature.append(d.str("signature").orEmpty())
                        "citations_delta" -> d["citation"]?.let { b.citations += it }
                    }
                }
                "message_delta" -> { stop = e["delta"]?.jsonObject?.str("stop_reason") ?: stop; usage(e["usage"]) }
                "message_stop" -> ended = true
                "error" -> throw LlmException("The AI service is having trouble. Try again in a moment.", retryable = true)
            }
        }

        fun reply(): Reply {
            if (!ended && stop == null) throw LlmException("The connection dropped before I got an answer.", retryable = true)
            val sources = ArrayList<Source>()
            val parts = blocks.values.map { b ->
                when (val type = b.start.str("type")) {
                    "text" -> {
                        val words = b.start.str("text").orEmpty() + b.text
                        Part.Text(words, if (b.citations.isEmpty()) null else rebuild(b.start) {
                            put("text", words); put("citations", JsonArray(b.citations))
                        })
                    }
                    "tool_use" -> {
                        val args = if (b.json.isBlank()) b.start["input"] as? JsonObject ?: JsonObject(emptyMap())
                        else runCatching { Json.parseToJsonElement(b.json.toString()).jsonObject }.getOrNull()
                        // Broken arguments are never run; the agent reports them back as an error.
                        Part.ToolCall(b.start.str("id")!!, b.start.str("name")!!, args ?: buildJsonObject { put(INVALID, b.json.toString()) })
                    }
                    "thinking" -> Part.Opaque(rebuild(b.start) {
                        put("thinking", b.start.str("thinking").orEmpty() + b.thinking)
                        put("signature", b.start.str("signature").orEmpty() + b.signature)
                    })
                    else -> {
                        if (type == "web_search_tool_result") (b.start["content"] as? JsonArray)?.forEach { r ->
                            val o = r as? JsonObject ?: return@forEach
                            val url = o.str("url") ?: return@forEach
                            sources += Source(url, o.str("title").orEmpty())
                        }
                        Part.Opaque(if (b.json.isBlank()) b.start else rebuild(b.start) {
                            put("input", runCatching { Json.parseToJsonElement(b.json.toString()) }.getOrDefault(JsonObject(emptyMap())))
                        })
                    }
                }
            }.filterNot { it is Part.Text && it.text.isEmpty() }
            return Reply(
                Message(Role.ASSISTANT, parts),
                when (stop) {
                    "tool_use" -> Stop.TOOLS
                    "max_tokens", "model_context_window_exceeded", "schema_enforcement_failed" -> Stop.TRUNCATED
                    "refusal" -> Stop.REFUSED
                    "pause_turn" -> Stop.PAUSED
                    else -> Stop.DONE
                },
                sources.distinctBy { it.url }, input, cached, output,
            )
        }

        private fun rebuild(o: JsonObject, change: JsonObjectBuilder.() -> Unit) = buildJsonObject { o.forEach { (k, v) -> put(k, v) }; change() }

        private fun usage(e: JsonElement?) {
            val u = e as? JsonObject ?: return
            u.intOrNull("cache_read_input_tokens")?.let { cached = it }
            u.intOrNull("input_tokens")?.let { input = it + (u.intOrNull("cache_creation_input_tokens") ?: 0) + (u.intOrNull("cache_read_input_tokens") ?: 0) }
            u.intOrNull("output_tokens")?.let { output = it }
        }

        private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
        private fun JsonObject.intOrNull(k: String) = (this[k] as? JsonPrimitive)?.intOrNull
        private fun JsonObject.int(k: String) = intOrNull(k) ?: 0
    }

    companion object {
        const val FAST_MODEL = "claude-haiku-5-5"
        const val DEEP_MODEL = "claude-opus-5-6"
        const val INVALID = "INVALID_JSON"
    }
}
