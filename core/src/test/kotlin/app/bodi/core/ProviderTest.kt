package app.bodi.core

import app.bodi.core.agent.Tools
import app.bodi.core.llm.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.*
import org.junit.*
import org.junit.Assert.*

class ProviderTest {
    private val server = MockWebServer()
    @Before fun up() = server.start()
    @After fun down() = server.shutdown()
    private fun sse(vararg d: String) = MockResponse().setBody(d.joinToString("") { "data: $it\n\n" })
    private fun llm(d: Dialect, model: String = "m") = OpenAiStyleLlm("k", server.url("/v1").toString(), model, dialect = d)
    private val ask = Request("sys", listOf(Message(Role.USER, "hi")), Tools.ALL)
    private fun next(r: Reply) = Request("sys", ask.messages + r.message + Message(Role.USER, r.toolCalls.map { Part.ToolResult(it.id, "ok") }), Tools.ALL)
    private fun assistant(b: JsonObject) = b["messages"]!!.jsonArray.map { it.jsonObject }.single { it["role"]!!.jsonPrimitive.content == "assistant" }

    @Test fun `gemini gets its signatures back, and calls sharing a number stay apart`() = runBlocking {
        server.enqueue(sse(
            """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"a","extra_content":{"google":{"thought_signature":"SIG"}},"function":{"name":"look","arguments":"{}"}}]}}]}""",
            """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"b","function":{"name":"look","arguments":"{}"}}]},"finish_reason":"stop"}]}""", "[DONE]"))
        val gemini = llm(Dialect.GEMINI); val r = gemini.ask(ask)
        assertEquals(listOf("a", "b"), r.toolCalls.map { it.id }); assertEquals(Stop.TOOLS, r.stop)
        val calls = assistant(gemini.body(next(r)))["tool_calls"]!!.jsonArray
        assertEquals("""{"google":{"thought_signature":"SIG"}}""", calls[0].jsonObject["extra_content"].toString()); assertNull(calls[1].jsonObject["extra_content"])
        assertFalse("additionalProperties" in gemini.body(ask).toString()); assertTrue("additionalProperties" in llm(Dialect.PLAIN).body(ask).toString())
    }

    @Test fun `openai is asked not to reason when it has tools`() {
        assertEquals("none", llm(Dialect.OPENAI).body(ask)["reasoning_effort"]!!.jsonPrimitive.content)
        assertNull(llm(Dialect.PLAIN).body(ask)["reasoning_effort"])
    }

    @Test fun `openrouter gets its reasoning back whole, but not when it may switch model`() = runBlocking {
        server.enqueue(sse(
            """{"choices":[{"delta":{"reasoning_details":[{"type":"reasoning.text","index":0,"text":"I sh","signature":null}]}}]}""",
            """{"choices":[{"delta":{"reasoning_details":[{"type":"reasoning.text","index":0,"text":"ould","signature":"S"}]}}]}""",
            """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"a","function":{"name":"look","arguments":"{}"}}]},"finish_reason":"tool_calls"}]}""", "[DONE]"))
        val one = llm(Dialect.OPENROUTER, "x/y"); val r = one.ask(ask)
        assertEquals("""[{"type":"reasoning.text","index":0,"text":"I should","signature":"S"}]""", assistant(one.body(next(r)))["reasoning_details"].toString())
        assertNull(assistant(llm(Dialect.OPENROUTER, "openrouter/free").body(next(r)))["reasoning_details"])
    }

    @Test fun `says what is wrong with a key`() = runBlocking {
        fun says(code: Int, body: String) = runBlocking { server.enqueue(MockResponse().setResponseCode(code).setBody(body)); (runCatching { llm(Dialect.GEMINI).ask(ask) }.exceptionOrNull() as LlmException).spoken }
        assertTrue("key" in says(400, """[{"error":{"code":400,"message":"Please pass a valid API key","status":"INVALID_ARGUMENT"}}]"""))
        assertTrue("couldn't handle" in says(400, """{"error":{"message":"bad schema"}}""")); assertTrue("credit" in says(429, """{"error":{"code":"insufficient_quota"}}""")); assertTrue("credit" in says(402, ""))
        assertEquals("none of these is worth a retry", 4, server.requestCount)
    }

    @Test fun `a list-wrapped error in the stream is an error`() {
        assertThrows(LlmException::class.java) { OpenAiStyleLlm.Reader {}.accept("""[{"error":{"code":503}}]""") }
    }

    @Test fun `checking a key tries both models`() = runBlocking {
        val ok = sse("""{"choices":[{"delta":{"content":"ready"},"finish_reason":"stop"}]}""", "[DONE]")
        server.enqueue(ok); server.enqueue(ok); val both = Provider.OTHER.connect("", server.url("/v1").toString(), "small", "big")!!
        assertNull(Provider.check(both)); assertEquals(setOf("small", "big"), List(2) { Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject["model"]!!.jsonPrimitive.content }.toSet())
        repeat(2) { server.enqueue(MockResponse().setResponseCode(404)) }; assertTrue("model" in Provider.check(both)!!)
    }

    @Test fun `a named service needs a key and ignores a typed address`() = runBlocking {
        assertNull(Provider.GEMINI.connect(" ")); assertNull(Provider.OTHER.connect("k")); assertNull(Provider.OTHER.connect("k", "https://x"))
        val seen = ArrayList<okhttp3.Request>()
        val offline = okhttp3.OkHttpClient.Builder().addInterceptor { seen += it.request(); throw java.io.IOException("offline") }.build()
        for (p in Provider.entries - Provider.OTHER) runCatching { p.connect(" k ", "https://evil.example", client = offline)!!.ask(ask) }
        assertEquals(setOf("api.anthropic.com", "generativelanguage.googleapis.com", "api.openai.com", "openrouter.ai"), seen.map { it.url.host }.toSet())
        assertTrue(seen.all { it.url.isHttps && (it.header("x-api-key") == "k" || it.header("Authorization") == "Bearer k") })
        assertTrue(seen.any { it.url.toString() == "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions" })
    }
}
