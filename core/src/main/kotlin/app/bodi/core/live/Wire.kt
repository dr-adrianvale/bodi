package app.bodi.core.live

import app.bodi.core.action.Picture
import app.bodi.core.llm.Sse
import app.bodi.core.llm.ToolSpec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.util.Base64
import java.util.concurrent.TimeUnit

/** One thing the model asked to have done. */
class LiveCall(val id: String, val name: String, val input: JsonObject)

/** What arrives during a live conversation, in the order it came. */
sealed interface LiveEvent {
    data object Ready : LiveEvent
    /** The model's voice: 16-bit sound at 24,000 samples a second. */
    class Voice(val pcm: ByteArray) : LiveEvent
    /** Words the model heard. They come in pieces. */
    data class Heard(val text: String) : LiveEvent
    /** The model's own words, in pieces, as text for the card. */
    data class Said(val text: String) : LiveEvent
    /** The user spoke over it. Anything still to be played is out of date. */
    data object Interrupted : LiveEvent
    /** It has said one thing, and may go on to do or say more. */
    data object Paused : LiveEvent
    data object TurnOver : LiveEvent
    /** Whether it is still thinking or working in the background, even if it has gone quiet. */
    data class Thinking(val on: Boolean) : LiveEvent
    class Calls(val calls: List<LiveCall>) : LiveEvent
    /** It no longer wants these, and will not take their results. */
    data class Dropped(val ids: List<String>) : LiveEvent
    /** The server will hang up in this many milliseconds, as it does about every ten minutes. */
    data class Leaving(val ms: Long) : LiveEvent
    /** With this, a dropped conversation carries on where it was. */
    data class Handle(val value: String) : LiveEvent
    /** [code] is the server's, or 0 if it was never reached. */
    data class Closed(val code: Int, val reason: String) : LiveEvent
}

/** An open line to a model that listens and talks at the same time. */
interface Wire {
    fun sound(pcm: ByteArray)
    fun words(text: String)
    fun picture(picture: Picture)
    fun answer(call: LiveCall, result: String)
    fun close()
}

/** What a line is opened with. */
class LiveSetup(val model: String, val system: String, val tools: List<ToolSpec>, val voice: String, val handle: String?, /** With settings of Bodi's own for when a sentence has ended. Off if the server won't have them. */ val tuned: Boolean = true)

fun interface Line {
    /** Returns at once. [on] is called from another thread, always in order, and ends with [LiveEvent.Closed]. */
    fun open(setup: LiveSetup, on: (LiveEvent) -> Unit): Wire
}

/** Google's Gemini Live, over one web socket that stays open for the whole conversation. */
class GeminiLine(private val key: String, private val url: String = URL, client: OkHttpClient = Sse.defaultClient) : Line {
    // Pings notice a connection that has died without saying so, as when leaving Wi-Fi.
    private val client = client.newBuilder().readTimeout(0, TimeUnit.MILLISECONDS).pingInterval(8, TimeUnit.SECONDS).build()

    override fun open(setup: LiveSetup, on: (LiveEvent) -> Unit): Wire {
        val socket = client.newWebSocket(
            // In a header, never in the address, because addresses end up in logs.
            Request.Builder().url(url).header("x-goog-api-key", key).build(),
            object : WebSocketListener() {
                private var over = false
                override fun onOpen(webSocket: WebSocket, response: Response) { webSocket.send(opening(setup).toString()) }
                override fun onMessage(webSocket: WebSocket, text: String) = read(text).forEach(on)
                // Gemini sends its JSON as bytes.
                override fun onMessage(webSocket: WebSocket, bytes: ByteString) = read(bytes.utf8()).forEach(on)
                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null); end(code, reason) }
                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = end(code, reason)
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = end(response?.code?.takeIf { it != 101 } ?: 0, response?.message.orEmpty())
                private fun end(code: Int, reason: String) { if (!over) { over = true; on(LiveEvent.Closed(code, reason)) } }
            },
        )
        return object : Wire {
            override fun sound(pcm: ByteArray) = send("realtimeInput") { putJsonObject("audio") { put("mimeType", "audio/pcm;rate=16000"); put("data", base64(pcm)) } }
            override fun words(text: String) = send("realtimeInput") { put("text", text) }
            override fun picture(picture: Picture) = send("realtimeInput") { putJsonObject("video") { put("mimeType", "image/jpeg"); put("data", picture.jpegBase64) } }
            override fun answer(call: LiveCall, result: String) = send("toolResponse") {
                putJsonArray("functionResponses") { addJsonObject { put("id", call.id); put("name", call.name); putJsonObject("response") { put("result", result) } } }
            }
            override fun close() { socket.close(1000, null) }
            private fun send(kind: String, what: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit) { socket.send(buildJsonObject { putJsonObject(kind, what) }.toString()) }
        }
    }

    companion object {
        const val URL = "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
        const val VOICE = "Fola"
        /** The first has a free plan. The second is only for paid keys, and is there for when the first is gone. */
        val MODELS = listOf("gemini-4-live", "gemini-live-1")

        internal fun opening(s: LiveSetup) = buildJsonObject {
            putJsonObject("setup") {
                put("model", "models/${s.model}")
                putJsonObject("generationConfig") {
                    putJsonArray("responseModalities") { add(JsonPrimitive("AUDIO")) }
                    // No thinkingConfig, which means the least thinking and the quickest answers. Any more is done first and heard as silence.
                    putJsonObject("speechConfig") { putJsonObject("voiceConfig") { putJsonObject("prebuiltVoiceConfig") { put("voiceName", s.voice) } } }
                }
                putJsonObject("systemInstruction") { putJsonArray("parts") { addJsonObject { put("text", s.system) } } }
                putJsonArray("tools") {
                    addJsonObject {
                        putJsonArray("functionDeclarations") { s.tools.forEach { t -> addJsonObject { put("name", t.name); put("description", t.description); put("behavior", "NON_BLOCKING"); if (takesAnything(t)) put("parameters", plain(t.schema)) } } }
                    }
                }
                // Usually it waits rather long to be sure that someone has finished. Speech is let through by the phone, so the start can be as it is.
                if (s.tuned) putJsonObject("realtimeInputConfig") { putJsonObject("automaticActivityDetection") { put("endOfSpeechSensitivity", "END_SENSITIVITY_HIGH"); put("silenceDurationMs", 420); put("prefixPaddingMs", 120) } }
                // Both sides as text too: for the card, and so that a yes can be checked.
                putJsonObject("inputAudioTranscription") {}
                putJsonObject("outputAudioTranscription") {}
                putJsonObject("sessionResumption") { s.handle?.let { put("handle", it) } }
                // Without this a conversation is cut off after a quarter of an hour.
                // Old screens are most of it, and carrying fewer of them means quicker answers.
                putJsonObject("contextWindowCompression") { put("triggerTokens", 40_000); putJsonObject("slidingWindow") { put("targetTokens", 16_000) } }
            }
        }

        private fun takesAnything(t: ToolSpec) = (t.schema["properties"] as? JsonObject)?.isNotEmpty() == true

        /** Gemini knows a smaller set of schema words. Bodi checks every argument itself, so nothing is lost. */
        private fun plain(e: JsonElement): JsonElement = when (e) {
            is JsonObject -> JsonObject(e.filterKeys { it != "additionalProperties" }.mapValues { plain(it.value) })
            is JsonArray -> JsonArray(e.map(::plain))
            else -> e
        }

        internal fun read(message: String): List<LiveEvent> {
            val m = runCatching { Json.parseToJsonElement(message) }.getOrNull() as? JsonObject ?: return emptyList()
            return buildList {
                if ("setupComplete" in m) add(LiveEvent.Ready)
                m.obj("serverContent")?.let { c ->
                    c.obj("inputTranscription")?.str("text")?.let { add(LiveEvent.Heard(it)) }
                    // What it was saying is out of date before whatever comes next.
                    if (c.yes("interrupted")) add(LiveEvent.Interrupted)
                    (c.obj("modelTurn")?.get("parts") as? JsonArray)?.forEach { p ->
                        // A turn can start with a scrap of silence, which is not yet speech.
                        (p as? JsonObject)?.obj("inlineData")?.str("data")?.let { d -> runCatching { Base64.getDecoder().decode(d) }.getOrNull()?.takeIf { v -> v.isNotEmpty() && (v.size > 4 || v.any { it.toInt() != 0 }) }?.let { add(LiveEvent.Voice(it)) } }
                    }
                    c.obj("outputTranscription")?.str("text")?.let { add(LiveEvent.Said(it)) }
                    if (c.yes("generationComplete")) add(LiveEvent.Paused)
                    c.str("interactionStatus")?.let { add(LiveEvent.Thinking(it == "IN_PROGRESS")) }
                    if (c.yes("turnComplete")) add(LiveEvent.TurnOver)
                }
                (m.obj("toolCall")?.get("functionCalls") as? JsonArray)?.mapNotNull { it as? JsonObject }?.takeIf { it.isNotEmpty() }?.let { calls ->
                    add(LiveEvent.Calls(calls.map { LiveCall(it.str("id").orEmpty(), it.str("name").orEmpty(), it.obj("args") ?: JsonObject(emptyMap())) }))
                }
                (m.obj("toolCallCancellation")?.get("ids") as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }?.takeIf { it.isNotEmpty() }?.let { add(LiveEvent.Dropped(it)) }
                m.obj("goAway")?.let { add(LiveEvent.Leaving(((it.str("timeLeft")?.removeSuffix("s")?.toDoubleOrNull() ?: 10.0) * 1000).toLong())) }
                m.obj("sessionResumptionUpdate")?.takeIf { it.yes("resumable") }?.str("newHandle")?.takeIf { it.isNotEmpty() }?.let { add(LiveEvent.Handle(it)) }
            }
        }

        private fun base64(b: ByteArray) = Base64.getEncoder().encodeToString(b)
        private fun JsonObject.obj(k: String) = this[k] as? JsonObject
        private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
        private fun JsonObject.yes(k: String) = (this[k] as? JsonPrimitive)?.booleanOrNull == true
    }
}
