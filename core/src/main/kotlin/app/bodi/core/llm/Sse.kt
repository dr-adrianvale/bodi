package app.bodi.core.llm

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request as HttpRequest
import okhttp3.Response
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Sends JSON, reads server-sent events. Stopping the coroutine closes the connection at once. */
internal class Sse(private val client: OkHttpClient) {

    suspend fun post(url: String, headers: Map<String, String>, body: String, tries: Int = 3, onData: (String) -> Unit) {
        var attempt = 0
        while (true) {
            var received = false
            try {
                return once(url, headers, body) { received = true; onData(it) }
            } catch (e: LlmException) {
                // Once words have been spoken a retry would say them twice.
                if (!e.retryable || received || ++attempt >= tries) throw e
                delay(400L * attempt * attempt)
            }
        }
    }

    /** Opens the connection and leaves it open. No key is sent. */
    fun warm(url: String) {
        val call = runCatching { client.newCall(HttpRequest.Builder().url(url).head().build()) }.getOrNull() ?: return
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = Unit
            override fun onResponse(call: Call, response: Response) = response.close()
        })
    }

    private suspend fun once(url: String, headers: Map<String, String>, body: String, onData: (String) -> Unit) = withContext(Dispatchers.IO) {
        val call = client.newCall(
            HttpRequest.Builder().url(url).apply { headers.forEach { (k, v) -> header(k, v) } }
                .post(body.toRequestBody(JSON)).build(),
        )
        // The read below blocks its thread, so something else has to hang up when the user says stop.
        val hangUp = launch { try { awaitCancellation() } finally { call.cancel() } }
        try {
            call.execute().use { r ->
                if (!r.isSuccessful) throw failure(r.code, r.body?.string().orEmpty())
                val source = r.body!!.source()
                while (true) {
                    val line = source.readUtf8Line() ?: break
                    // Lines already received must not be spoken after "stop".
                    ensureActive()
                    if (line.startsWith("data:")) onData(line.substring(5).trim())
                }
            }
        } catch (e: IOException) {
            ensureActive()
            throw LlmException("I can't reach the internet right now.", retryable = true, e)
        } finally {
            hangUp.cancel()
        }
    }

    private fun failure(code: Int, body: String) = when {
        // Gemini answers a wrong key with 400, not 401.
        code == 401 || code == 403 || (code == 400 && BAD_KEY.containsMatchIn(body)) ->
            LlmException("Your AI key isn't being accepted. Please check it in Bodi's settings.", false)
        code == 402 || (code == 429 && "insufficient_quota" in body) -> LlmException("Your AI account has no credit left.", false)
        code == 404 -> LlmException("The AI model set in Bodi's settings wasn't found.", false)
        code == 429 -> LlmException("The AI service says we've asked too much for now. Try again in a minute.", true)
        code in 500..599 -> LlmException("The AI service is having trouble. Try again in a moment.", true)
        else -> LlmException("The AI service couldn't handle that request.", false, IOException("HTTP $code ${body.take(500)}"))
    }

    companion object {
        private val BAD_KEY = Regex("api[ _]key", RegexOption.IGNORE_CASE)
        private val JSON = "application/json".toMediaType()

        /** One shared, pre-warmed client: a reused connection saves a full TLS handshake per step. */
        val defaultClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(8, TimeUnit.SECONDS)
                .readTimeout(120, TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
                .build()
        }
    }
}
