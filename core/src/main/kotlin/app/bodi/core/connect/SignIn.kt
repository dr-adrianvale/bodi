package app.bodi.core.connect

import app.bodi.core.agent.Tools.str
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/** What signing in gave. Kept encrypted. */
@kotlinx.serialization.Serializable
data class Pass(val token: String, val refresh: String? = null, val until: Long = 0, val client: String = "", val secret: String? = null, val at: String = "", val resource: String = "")

/**
 * Signs in to a service in the user's own browser, so Bodi never sees their password: OAuth 2.1 with PKCE, as the
 * Model Context Protocol asks for. The service says where to sign in, and lets Bodi introduce itself there.
 * https://modelcontextprotocol.io/specification/2025-11-25/basic/authorization
 */
internal class SignIn(client: OkHttpClient, private val clock: () -> Long, private val plain: Boolean = false) {
    private val client = client.newBuilder().followRedirects(false).build()
    private val random = SecureRandom()

    /** A sign-in that has begun. [page] is what to open in the browser. */
    class Begun(val page: String, internal val state: String, internal val verifier: String, internal val back: String, internal val tokens: HttpUrl, internal val id: String, internal val secret: String?, internal val resource: String)

    /** [back] is where the browser is to return to, on this phone. */
    suspend fun begin(service: HttpUrl, hint: String?, asks: String?, back: String): Begun {
        val about = listOfNotNull(hint?.toHttpUrlOrNull()?.takeIf { it.host == service.host || it.topPrivateDomain() == service.topPrivateDomain() && it.topPrivateDomain() != null }, known(service, "oauth-protected-resource"), root(service, "oauth-protected-resource")).firstNotNullOfOrNull { get(it) }
        val resource = about?.str("resource") ?: service.toString()
        // Otherwise one service could have the user sign in for it to another.
        if (resource.toHttpUrlOrNull()?.host != service.host) throw McpException("That service's way of signing in isn't safe enough, so I stopped.")
        // Older services keep it all in one place.
        val issuer = ((about?.get("authorization_servers") as? JsonArray)?.firstOrNull() as? JsonPrimitive)?.contentOrNull?.toHttpUrlOrNull() ?: root(service, null)
        val where = listOf(known(issuer, "oauth-authorization-server"), known(issuer, "openid-configuration"), issuer.newBuilder().encodedPath(issuer.encodedPath.trimEnd('/') + "/.well-known/openid-configuration").build(), root(issuer, "oauth-authorization-server")).firstNotNullOfOrNull { get(it) } ?: throw McpException("That service doesn't say how to sign in. If it gives you a key, paste that instead.")
        if ((where["code_challenge_methods_supported"] as? JsonArray)?.any { (it as? JsonPrimitive)?.contentOrNull == "S256" } != true) throw McpException("That service's way of signing in isn't safe enough, so I stopped.")
        val door = address(where.str("authorization_endpoint")); val tokens = address(where.str("token_endpoint"))
        val register = where.str("registration_endpoint")?.let(::address) ?: throw McpException("That service only lets in apps it already knows. If it gives you a key, paste that instead.")
        val me = post(register, buildJsonObject {
            put("client_name", "Bodi"); putJsonArray("redirect_uris") { add(JsonPrimitive(back)) }; putJsonArray("grant_types") { add(JsonPrimitive("authorization_code")); add(JsonPrimitive("refresh_token")) }
            putJsonArray("response_types") { add(JsonPrimitive("code")) }; put("token_endpoint_auth_method", "none"); put("application_type", "native")
        }.toString().toRequestBody(Mcp.JSON)) ?: throw McpException("That service didn't let Bodi introduce itself.")
        val id = me.str("client_id") ?: throw McpException("That service didn't let Bodi introduce itself.")
        val verifier = secret(); val state = secret()
        val scopes = asks?.split(' ')?.filter { it.isNotBlank() } ?: (about?.get("scopes_supported") as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
        val page = door.newBuilder().setQueryParameter("response_type", "code").setQueryParameter("client_id", id).setQueryParameter("redirect_uri", back).setQueryParameter("state", state)
            .setQueryParameter("code_challenge", url64(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))).setQueryParameter("code_challenge_method", "S256").setQueryParameter("resource", resource)
            .apply { if (scopes.isNotEmpty()) setQueryParameter("scope", scopes.joinToString(" ")) }.build()
        return Begun(page.toString(), state, verifier, back, tokens, id, me.str("client_secret"), resource)
    }

    /** [answer] is the address the browser came back with. */
    suspend fun finish(b: Begun, answer: String): Pass {
        val a = answer.toHttpUrlOrNull() ?: throw McpException("Signing in didn't finish.")
        // Anything else on the phone could knock on this door too.
        if (a.queryParameter("state") != b.state) throw McpException("That answer wasn't to my question, so I ignored it.")
        val code = a.queryParameter("code") ?: throw McpException(if (a.queryParameter("error") == "access_denied") "You chose not to sign in." else "Signing in didn't work.")
        return pass(b.tokens, b.id, b.secret, b.resource, null) { add("grant_type", "authorization_code"); add("code", code); add("redirect_uri", b.back); add("code_verifier", b.verifier) }
    }

    suspend fun renew(p: Pass): Pass? {
        val old = p.refresh ?: return null
        return pass(address(p.at), p.client, p.secret, p.resource, old) { add("grant_type", "refresh_token"); add("refresh_token", old) }
    }

    private suspend fun pass(at: HttpUrl, id: String, secret: String?, resource: String, refresh: String?, form: FormBody.Builder.() -> Unit): Pass {
        val r = post(at, FormBody.Builder().apply(form).add("client_id", id).apply { secret?.let { add("client_secret", it) } }.add("resource", resource).build()) ?: throw NeedsSignIn(null)
        val seconds = (r["expires_in"] as? JsonPrimitive)?.intOrNull
        return Pass(r.str("access_token") ?: throw NeedsSignIn(null), r.str("refresh_token") ?: refresh, if (seconds == null) 0 else clock() + seconds * 1000L, id, secret, at.toString(), resource)
    }

    private fun secret() = url64(ByteArray(32).also(random::nextBytes))
    private fun url64(b: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(b)
    private fun address(s: String?) = s?.toHttpUrlOrNull()?.takeIf { it.isHttps || plain } ?: throw McpException("That service's way of signing in isn't safe enough, so I stopped.")

    /** `/.well-known/name` goes in front of the path. */
    private fun known(u: HttpUrl, name: String) = u.newBuilder().encodedPath("/.well-known/$name${u.encodedPath.trimEnd('/')}").query(null).fragment(null).build()
    private fun root(u: HttpUrl, name: String?) = u.newBuilder().encodedPath(name?.let { "/.well-known/$it" } ?: "/").query(null).fragment(null).build()

    private suspend fun get(u: HttpUrl) = if (!u.isHttps && !plain) null else run(Request.Builder().url(u).header("Accept", "application/json").build())
    private suspend fun post(u: HttpUrl, body: okhttp3.RequestBody) = run(Request.Builder().url(u).header("Accept", "application/json").post(body).build())
    private suspend fun run(r: Request): JsonObject? = withContext(Dispatchers.IO) {
        try { client.newCall(r).execute().use { a -> if (!a.isSuccessful) null else a.body!!.source().let { it.request(200_000); Mcp.parse(it.buffer.readUtf8()) as? JsonObject } } } catch (_: IOException) { throw McpException("I couldn't reach that service.") }
    }
}
