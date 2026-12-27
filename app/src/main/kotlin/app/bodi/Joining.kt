package app.bodi

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.bodi.core.connect.McpException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException

/** Connects another service. Lives apart from any screen, because signing in happens in the browser. */
object Joining {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null
    /** What is happening, or what went wrong, for the settings page. */
    var status by mutableStateOf(""); private set
    var busy by mutableStateOf(false); private set

    fun forget() { job?.cancel(); status = ""; busy = false }

    fun connect(c: Context, name: String, address: String, key: String?, then: () -> Unit) {
        job?.cancel(); busy = true; status = "Connecting"
        val app = App.of(c)
        job = scope.launch {
            val door = withContext(Dispatchers.IO) { ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")) }
            try {
                val made = app.connections.connect(name, address, key, "http://127.0.0.1:${door.localPort}$PATH") { page ->
                    status = "Sign in there, then come back"
                    // Only ever a web page, whatever the service says.
                    if (!page.startsWith("https://")) throw McpException("That service's way of signing in isn't safe enough, so I stopped.")
                    runCatching { app.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(page)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.onFailure { throw McpException("There is no web browser to sign in with.") }
                    waitAt(door)
                }
                status = "${made.name} is connected"; then()
            } catch (e: McpException) { status = e.spoken } finally { busy = false; runCatching { door.close() } }
        }
    }

    /** Waits for the browser to come back, for as long as signing in may take. */
    private suspend fun waitAt(door: ServerSocket): String? = runInterruptible(Dispatchers.IO) {
        val until = System.currentTimeMillis() + PATIENCE; var found: String? = null
        door.soTimeout = 1_000
        while (found == null && System.currentTimeMillis() < until) {
            if (Thread.interrupted()) throw InterruptedException()
            try {
                door.accept().use { s ->
                    s.soTimeout = 3_000
                    val asked = runCatching { s.getInputStream().bufferedReader().readLine() }.getOrNull().orEmpty().take(8_000).split(' ').getOrNull(1).orEmpty()
                    val ours = asked.startsWith("$PATH?")
                    val page = if (ours) PAGE else ""
                    runCatching { s.getOutputStream().write("HTTP/1.1 ${if (ours) "200 OK" else "404 Not Found"}\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${page.toByteArray().size}\r\nConnection: close\r\n\r\n$page".toByteArray()) }
                    if (ours) found = "http://127.0.0.1:${door.localPort}$asked"
                }
            } catch (_: SocketTimeoutException) { continue }
        }
        found
    }

    private const val PATH = "/connected"
    private const val PATIENCE = 5 * 60_000L
    private const val PAGE = "<!doctype html><meta name=viewport content=\"width=device-width\"><title>Bodi</title><body style=\"background:#0C0E09;color:#F4F5EE;font:600 28px system-ui;display:grid;place-items:center;height:90vh;margin:0\"><p>That's it. Go back to Bodi."
}
