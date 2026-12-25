package app.bodi.core.llm

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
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
) : Llm {
    private val url = baseUrl.trimEnd('/') + "/chat/completions"
    private val sse = Sse(client)
    override val canSearchWeb = false

    override suspend fun ask(request: Request, onText: (String) -> Unit): Reply {
        val reader = Reader(onText)
        val headers = if (apiKey.isBlank()) emptyMap() else mapOf("Authorization" to "Bearer $apiKey")
        sse.post(url, headers, body(request).toString(), reader::accept)
        return reader.reply()
    }

    internal fun body(r: Request): JsonObject = buildJsonObject {
        put("model", if (r.tier == Tier.FAST) fastModel else deepModel)
        put("stream", true)
        putJsonArray("messages") {
            addJsonObject { put("role", "system"); put("content", r.system) }
            r.messages.forEach { m ->
                if (m.role == Role.ASSISTANT) addJsonObject {
                    put("role", "assistant")
                    val text = m.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }
                    if (text.isEmpty()) put("content", JsonNull) else put("content", text)
                    val calls = m.parts.filterIsInstance<Part.ToolCall>()
                    if (calls.isNotEmpty()) putJsonArray("tool_calls") {
                        calls.forEach { c ->
                            addJsonObject {
                                put("id", c.id); put("type", "function")
                                putJsonObject("function") { put("name", c.name); put("arguments", c.input.toString()) }
                            }
                        }
                    }
                } else {
                    // Tool answers must come straight after the call; pictures can only ride in a user turn.
                    m.parts.filterIsInstance<Part.ToolResult>().forEach { t ->
                        addJsonObject { put("role", "tool"); put("tool_call_id", t.callId); put("content", t.text) }
                    }
                    val pictures = m.parts.mapNotNull { (it as? Part.Image)?.picture ?: (it as? Part.ToolResult)?.picture }
                    val text = m.parts.filterIsInstance<Part.Text>().joinToString("\n") { it.text }
                    if (text.isNotEmpty() || pictures.isNotEmpty()) addJsonObject {
                        put("role", "user")
                        putJsonArray("content") {
                            if (text.isNotEmpty()) addJsonObject { put("type", "text"); put("text", text) }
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
                    putJsonObject("function") { put("name", t.name); put("description", t.description); put("parameters", t.schema) }
                }
            }
        }
    }

    internal class Reader(private val onText: (String) -> Unit) {
        private class Call { var id = ""; var name = ""; val args = StringBuilder() }

        private val text = StringBuilder()
        private val calls = sortedMapOf<Int, Call>()
        private var finish: String? = null
        private var ended = false
        private var input = 0; private var output = 0

        fun accept(data: String) {
            if (data == "[DONE]") { ended = true; return }
            val e = runCatching { Json.parseToJsonElement(data).jsonObject }.getOrNull() ?: return
            if (e["error"] is JsonObject) throw LlmException("The AI service is having trouble. Try again in a moment.", retryable = true)
            (e["usage"] as? JsonObject)?.let { u -> input = u.int("prompt_tokens") ?: input; output = u.int("completion_tokens") ?: output }
            val choice = (e["choices"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return
            choice.str("finish_reason")?.let { finish = it }
            val d = choice["delta"] as? JsonObject ?: return
            d.str("content")?.takeIf { it.isNotEmpty() }?.let { text.append(it); onText(it) }
            (d["tool_calls"] as? JsonArray)?.forEachIndexed { i, t ->
                val o = t as? JsonObject ?: return@forEachIndexed
                val c = calls.getOrPut(o.int("index") ?: i) { Call() }
                o.str("id")?.let { c.id = it }
                (o["function"] as? JsonObject)?.let { f -> f.str("name")?.let { c.name = it }; f.str("arguments")?.let { c.args.append(it) } }
            }
        }

        fun reply(): Reply {
            if (!ended && finish == null) throw LlmException("The connection dropped before I got an answer.", retryable = true)
            val parts = ArrayList<Part>()
            if (text.isNotEmpty()) parts += Part.Text(text.toString())
            calls.forEach { (i, c) ->
                val args = if (c.args.isBlank()) JsonObject(emptyMap()) else runCatching { Json.parseToJsonElement(c.args.toString()).jsonObject }.getOrNull()
                parts += Part.ToolCall(c.id.ifEmpty { "call_$i" }, c.name, args ?: buildJsonObject { put(ClaudeLlm.INVALID, c.args.toString()) })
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

        private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
        private fun JsonObject.int(k: String) = (this[k] as? JsonPrimitive)?.intOrNull
    }
}
