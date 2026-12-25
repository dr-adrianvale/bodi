package app.bodi.core

import app.bodi.core.llm.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.*
import org.junit.*
import org.junit.Assert.*

class LlmTest {
    private val server = MockWebServer()
    @Before fun up() = server.start()
    @After fun down() = server.shutdown()
    private fun sse(vararg d: String) = MockResponse().setBody(d.joinToString("") { "event: x\ndata: $it\n\n" })
    private val claude get() = ClaudeLlm("k", baseUrl = server.url("/").toString().trimEnd('/'))
    private val ask = Request("sys", listOf(Message(Role.USER, "hi")), app.bodi.core.agent.Tools.ALL)

    @Test fun claudeStreamsTextToolsAndKeepsThinking() = runBlocking {
        server.enqueue(sse("""{"type":"message_start","message":{"usage":{"input_tokens":5,"cache_read_input_tokens":100}}}""",
            """{"type":"content_block_start","index":0,"content_block":{"type":"thinking","thinking":"","signature":""}}""", """{"type":"content_block_delta","index":0,"delta":{"type":"signature_delta","signature":"abc"}}""",
            """{"type":"content_block_start","index":1,"content_block":{"type":"text","text":""}}""", """{"type":"content_block_delta","index":1,"delta":{"type":"text_delta","text":"On it."}}""",
            """{"type":"content_block_start","index":2,"content_block":{"type":"tool_use","id":"t1","name":"act","input":{}}}""", """{"type":"content_block_delta","index":2,"delta":{"type":"input_json_delta","partial_json":"{\"steps\":[{\"do\""}}""",
            """{"type":"content_block_delta","index":2,"delta":{"type":"input_json_delta","partial_json":":\"home\"}]}"}}""", """{"type":"message_delta","delta":{"stop_reason":"tool_use"},"usage":{"output_tokens":9}}""", """{"type":"message_stop"}"""))
        val heard = StringBuilder(); val r = claude.ask(ask) { heard.append(it) }
        assertEquals("On it.", heard.toString()); assertEquals(Stop.TOOLS, r.stop); assertEquals(1, app.bodi.core.agent.Tools.steps(r.toolCalls[0].input).size); assertEquals(105, r.inputTokens)
        val replay = claude.body(Request("sys", ask.messages + r.message)); assertTrue("\"signature\":\"abc\"" in replay.toString())
        val sent = server.takeRequest(); assertEquals("k", sent.getHeader("x-api-key")); assertTrue("claude-haiku-5-5" in sent.body.readUtf8())
    }
    @Test fun retriesBusyServerButNotBadKey() = runBlocking {
        val ok = arrayOf("""{"type":"content_block_start","index":0,"content_block":{"type":"text","text":"yo"}}""", """{"type":"message_delta","delta":{"stop_reason":"end_turn"}}""", """{"type":"message_stop"}""")
        server.enqueue(MockResponse().setResponseCode(529)); server.enqueue(sse(*ok)); assertEquals("yo", claude.ask(ask).text)
        server.enqueue(MockResponse().setResponseCode(401)); val e = runCatching { claude.ask(ask) }.exceptionOrNull() as LlmException; assertTrue("key" in e.spoken); assertEquals(3, server.requestCount)
    }
    @Test fun droppedConnectionIsAnError() = runBlocking {
        repeat(3) { server.enqueue(sse("""{"type":"message_start","message":{}}""")) }
        assertTrue(runCatching { claude.ask(ask) }.exceptionOrNull() is LlmException)
    }
    @Test fun stoppingHangsUpAtOnce() = runBlocking {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)); val j = launch(Dispatchers.Default) { claude.ask(ask) }; delay(300)
        val t = System.nanoTime(); j.cancelAndJoin(); assertTrue((System.nanoTime() - t) / 1e6 < 1000)
    }
    @Test fun searchSourcesComeFromResults() {
        val r = ClaudeLlm.Reader {}; r.accept("""{"type":"content_block_start","index":0,"content_block":{"type":"web_search_tool_result","tool_use_id":"s","content":[{"type":"web_search_result","url":"https://a.b/c","title":"T"}]}}""")
        r.accept("""{"type":"message_delta","delta":{"stop_reason":"pause_turn"}}"""); assertEquals(listOf(Source("https://a.b/c", "T")), r.reply().sources); assertEquals(Stop.PAUSED, r.reply().stop)
    }
    @Test fun otherProvidersWork() = runBlocking {
        server.enqueue(sse("""{"choices":[{"delta":{"content":"Hi"}}]}""", """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"c","function":{"name":"act","arguments":"{\"steps\":"}}]}}]}""",
            """{"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"[{\"do\":\"back\"}]}"}}]},"finish_reason":"tool_calls"}]}""", "[DONE]"))
        val r = OpenAiStyleLlm("k", server.url("/v1").toString(), "m").ask(ask); assertEquals("Hi", r.text); assertEquals(1, app.bodi.core.agent.Tools.steps(r.toolCalls[0].input).size)
        assertEquals("/v1/chat/completions", server.takeRequest().path)
    }
}
