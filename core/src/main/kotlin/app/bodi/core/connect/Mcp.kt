package app.bodi.core.connect

import app.bodi.core.agent.Tools.str
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit

/** One thing a connected service can do. */
@Serializable
data class McpTool(val name: String, val about: String, val schema: JsonObject, /** The service says that it changes nothing. */ val readOnly: Boolean)

/** [spoken] can be said to the user as it is. */
open class McpException(val spoken: String) : Exception(spoken)
/** They have to sign in first, or again. [where] is where the service says how, if it says. */
class NeedsSignIn(val where: String?, /** What to ask for there. */ val asks: String? = null) : McpException("You need to sign in to that service first, in Bodi's settings.")

/**
 * Talks to a service over the Model Context Protocol, by its "Streamable HTTP" way: every message is a POST, and
 * the answer is either JSON or a stream of events with the answer in it.
 * https://modelcontextprotocol.io/specification/2025-11-25/basic/transports
 */
internal class Mcp(private val url: HttpUrl, client: OkHttpClient, private val token: suspend () -> String?) {
    // A redirect could take the words and the token somewhere the user never chose.
    private val client = client.newBuilder().followRedirects(false).callTimeout(60, TimeUnit.SECONDS).build()
    private val turn = Mutex()
    private var session: String? = null
    private var version: String? = null
    private var open = false
    private var ids = 0

    /** What the service calls itself. */
    suspend fun open(): String = turn.withLock { hello() }

    suspend fun tools(): List<McpTool> = turn.withLock {
        val all = ArrayList<McpTool>(); var next: String? = null
        for (page in 0 until PAGES) {
            val r = ask("tools/list", buildJsonObject { next?.let { put("cursor", it) } })
            (r["tools"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.forEach { t ->
                val name = t.str("name") ?: return@forEach
                val notes = t["annotations"] as? JsonObject
                all += McpTool(name.take(128), (t.str("description") ?: t.str("title") ?: "").take(1000), t["inputSchema"] as? JsonObject ?: JsonObject(emptyMap()), (notes?.get("readOnlyHint") as? JsonPrimitive)?.booleanOrNull == true)
            }
            next = r.str("nextCursor") ?: break
            if (all.size >= MOST) break
        }
        all.take(MOST)
    }

    /** The answer in words. */
    suspend fun call(name: String, input: JsonObject): String = turn.withLock {
        val r = ask("tools/call", buildJsonObject { put("name", name); put("arguments", input) })
        val words = (r["content"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.joinToString("\n") { c ->
            when (c.str("type")) {
                "text" -> c.str("text").orEmpty()
                "resource" -> (c["resource"] as? JsonObject)?.str("text").orEmpty()
                "resource_link" -> listOfNotNull(c.str("name"), c.str("uri")).joinToString(": ")
                else -> "(a ${c.str("type") ?: "thing"} that can't be read out)"
            }
        }.ifBlank { r["structuredContent"]?.toString().orEmpty() }
        if ((r["isError"] as? JsonPrimitive)?.booleanOrNull == true) throw McpException("It said that this did not work: ${words.take(600)}")
        words
    }

    private suspend fun hello(): String {
        open = false; session = null; version = null
        val r = send("initialize", buildJsonObject {
            put("protocolVersion", VERSION); putJsonObject("capabilities") {}; putJsonObject("clientInfo") { put("name", "Bodi"); put("version", "1") }
        }) ?: throw McpException("That service didn't answer.")
        version = r.str("protocolVersion") ?: VERSION
        send("notifications/initialized", null, note = true)
        open = true
        return (r["serverInfo"] as? JsonObject)?.let { it.str("title") ?: it.str("name") }.orEmpty()
    }

    private suspend fun ask(method: String, params: JsonObject): JsonObject {
        if (!open) hello()
        return try { send(method, params) } catch (_: Gone) { hello(); send(method, params) } ?: throw McpException("That service didn't answer.")
    }

    /** The service has forgotten this conversation, and wants a new one. */
    private class Gone : IOException()

    private suspend fun send(method: String, params: JsonObject?, note: Boolean = false): JsonObject? {
        val id = if (note) null else ++ids
        val body = buildJsonObject { put("jsonrpc", "2.0"); id?.let { put("id", it) }; put("method", method); params?.let { put("params", it) } }
        val key = token()
        val request = Request.Builder().url(url).header("Accept", "application/json, text/event-stream").apply {
            key?.let { header("Authorization", "Bearer $it") }; session?.let { header("MCP-Session-Id", it) }; version?.let { header("MCP-Protocol-Version", it) }
        }.post(body.toString().toRequestBody(JSON)).build()
        return withContext(Dispatchers.IO) {
            val call = client.newCall(request)
            val hangUp = launch { try { awaitCancellation() } finally { call.cancel() } }
            try {
                call.execute().use { r ->
                    when {
                        r.code == 401 || r.code == 403 -> throw r.headers("WWW-Authenticate").let { h -> NeedsSignIn(h.firstNotNullOfOrNull { METADATA.find(it)?.groupValues?.get(1) }, h.firstNotNullOfOrNull { SCOPE.find(it)?.groupValues?.get(1) }) }
                        r.code == 404 && session != null -> throw Gone()
                        !r.isSuccessful -> throw McpException(if (r.code in 300..399 || r.code in 404..406) "There is no service that Bodi can connect to at that address." else "That service is having trouble. Try again in a moment.")
                    }
                    r.header("MCP-Session-Id")?.takeIf { s -> s.length <= 1000 && s.all { it in '!'..'~' } }?.let { session = it }
                    if (id == null) null else answer(r, id)
                }
            } catch (e: IOException) {
                ensureActive()
                throw if (e is Gone) e else McpException("I couldn't reach that service.")
            } finally { hangUp.cancel() }
        }
    }

    private fun answer(r: Response, id: Int): JsonObject {
        val source = r.body!!.source()
        if (r.body!!.contentType()?.subtype != "event-stream") {
            source.request(LIMIT + 1L); if (source.buffer.size > LIMIT) throw McpException("That service sent more than I can take in.")
            return result(source.readUtf8(), id) ?: throw McpException("That service gave an answer I don't understand.")
        }
        val data = StringBuilder(); var all = 0L
        while (true) {
            val line = source.readUtf8Line()
            if (line.isNullOrEmpty()) { if (data.isNotEmpty()) { result(data.toString(), id)?.let { return it }; data.setLength(0) }; if (line == null) throw McpException("That service hung up before it had answered.") else continue }
            all += line.length; if (all > LIMIT) throw McpException("That service sent more than I can take in.")
            if (line.startsWith("data:")) { if (data.isNotEmpty()) data.append('\n'); data.append(line.substring(5).removePrefix(" ")) }
        }
    }

    /** Null if this is not the answer to [id], as with a note on how far it has got. */
    private fun result(text: String, id: Int): JsonObject? {
        val m = parse(text) as? JsonObject ?: return null
        if ((m["id"] as? JsonPrimitive)?.intOrNull != id || "method" in m) return null
        (m["error"] as? JsonObject)?.let { throw McpException("It said that this did not work: ${it.str("message").orEmpty().take(300)}") }
        return m["result"] as? JsonObject
    }

    companion object {
        const val VERSION = "2025-11-25"
        private const val PAGES = 5
        private const val MOST = 100
        private const val LIMIT = 2_000_000
        private val METADATA = Regex("resource_metadata=\"([^\"]+)\"", RegexOption.IGNORE_CASE)
        private val SCOPE = Regex("\\bscope=\"([^\"]+)\"", RegexOption.IGNORE_CASE)
        internal val JSON = "application/json".toMediaType()
        internal fun parse(s: String): JsonElement? = runCatching { Json.parseToJsonElement(s) }.getOrNull()
    }
}
