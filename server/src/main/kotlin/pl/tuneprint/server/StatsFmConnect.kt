package pl.tuneprint.server

import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import pl.tuneprint.net.AccountProfile
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.Semaphore

private val url64 = Base64.getUrlEncoder().withoutPadding()
private val random = SecureRandom()
private val secretPattern = Regex("[A-Za-z0-9_-]{43}")
private val wire = Json { encodeDefaults = true }
private fun secret() = url64.encodeToString(ByteArray(32).also(random::nextBytes))
private fun form(s: String) = URLEncoder.encode(s, Charsets.UTF_8)
internal data class StatsFmIdentity(val id: String, val name: String)
internal data class LoginProvider(val key: String, val authorize: String, val token: String, val userinfo: String,
    val scope: String, val clientId: String, val clientSecret: String?) {
    val callback get() = "https://tuneprint.mliczek.com/api/login/$key/callback"
    fun url(state: String, verifier: String): String {
        val params = mutableMapOf("client_id" to clientId, "redirect_uri" to callback, "scope" to scope,
            "response_type" to "code", "state" to state)
        if (key != "discord") {
            params["code_challenge_method"] = "S256"
            params["code_challenge"] = url64.encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
        }
        return authorize + "?" + params.entries.joinToString("&") { (k,v) -> "$k=${form(v)}" }
    }
    fun tokens(code: String, verifier: String): JsonObject {
        val params = mutableMapOf("client_id" to clientId, "redirect_uri" to callback,
            "grant_type" to "authorization_code", "code" to code)
        if (key != "discord") params["code_verifier"] = verifier
        clientSecret?.let { params["client_secret"] = it }
        return providerRequest(URI(token), null, params.entries.joinToString("&") { (k,v) -> "$k=${form(v)}" })
    }
}

internal fun loginProviders(env: Map<String,String> = System.getenv()): Map<String,LoginProvider> {
    fun provider(key: String, authorize: String, token: String, info: String, scope: String): LoginProvider? {
        val prefix = key.uppercase() + "_CLIENT_"
        val id = env[prefix+"ID"]?.takeIf(String::isNotBlank) ?: return null
        val password = env[prefix+"SECRET"]?.takeIf(String::isNotBlank)
        if (key != "spotify" && password == null) return null
        return LoginProvider(key, authorize, token, info, scope, id, password)
    }
    return listOfNotNull(
        provider("google", "https://accounts.google.com/o/oauth2/v2/auth", "https://oauth2.googleapis.com/token",
            "https://openidconnect.googleapis.com/v1/userinfo", "openid profile"),
        provider("discord", "https://discord.com/oauth2/authorize", "https://discord.com/api/oauth2/token",
            "https://discord.com/api/users/@me", "identify"),
        provider("spotify", "https://accounts.spotify.com/authorize", "https://accounts.spotify.com/api/token",
            "", "user-top-read")
    ).associateBy { it.key }
}

internal fun providerRequest(target: URI, authorization: String?, body: String? = null): JsonObject {
    val conn = target.toURL().openConnection() as HttpURLConnection
    try {
        conn.instanceFollowRedirects = false
        conn.useCaches = false
        conn.connectTimeout = 5000
        conn.readTimeout = 8000
        conn.setRequestProperty("Accept", "application/json")
        authorization?.let { conn.setRequestProperty("Authorization", it) }
        if (body != null) {
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        }
        if (conn.responseCode == 404) throw java.io.FileNotFoundException()
        if (conn.responseCode != 200) throw IOException("Provider request failed")
        val maxBytes = if (target.host == "api.spotify.com") 2_000_000 else 65_536
        val bytes = conn.inputStream.use { it.readNBytes(maxBytes + 1) }
        if (bytes.size > maxBytes) throw IOException("Provider response too large")
        return Json.parseToJsonElement(bytes.decodeToString()).jsonObject
    } finally { conn.disconnect() }
}

@Serializable private data class StartReply(val authorizationUrl: String, val receipt: String)
@Serializable private data class Connected(val account: AccountProfile, val source: String)
private class OAuthError(val status: HttpStatusCode) : RuntimeException()

private class ConnectStore(val now: () -> Long) {
    class Pending(val android: Boolean, val expires: Long, var state: String = secret(),
        val receipt: String = secret(), val claim: String = secret()) {
        var oauth: Grant? = null
        var identity: SocialIdentity? = null
        var source: String? = null
        var refresh: String? = null
    }
    class Grant(val provider: LoginProvider, val nonce: String = secret(), val verifier: String = secret())
    private val pending = mutableMapOf<String, Pending>()
    private val attempts = mutableMapOf<String, Int>()
    private var rateWindow = now()
    val exchanges = Semaphore(8)

    @Synchronized fun limit(peer: String, poll: Boolean) {
        val time = now()
        pending.values.removeIf { it.expires <= time }
        if (time - rateWindow >= 60_000) { attempts.clear(); rateWindow = time }
        fun take(key: String, max: Int) {
            val n = attempts[key] ?: 0
            if (n >= max) throw OAuthError(HttpStatusCode.TooManyRequests)
            attempts[key] = n + 1
        }
        take("total-$poll", if (poll) 4000 else 150)
        take("peer-$poll:$peer", if (poll) 1200 else 60)
    }
    @Synchronized fun start(android: Boolean): StartReply {
        if (pending.size >= 256) throw OAuthError(HttpStatusCode.TooManyRequests)
        val p = Pending(android, now() + 300_000)
        pending[p.receipt] = p
        return StartReply("https://tuneprint.mliczek.com/verify-profile.html#${p.state}", p.receipt)
    }
    @Synchronized fun attempt(state: String) = pending.values.firstOrNull { it.state == state && it.expires > now() && it.source == null }
        ?: throw OAuthError(HttpStatusCode.Gone)
    @Synchronized fun authorize(state: String, provider: LoginProvider): String {
        val p = attempt(state)
        if ((provider.key == "spotify") != (p.identity != null)) throw OAuthError(HttpStatusCode.Forbidden)
        val grant = Grant(provider)
        p.oauth = grant
        return provider.url(grant.nonce, grant.verifier)
    }
    @Synchronized fun consume(key: String, nonce: String): Pair<Pending,Grant> {
        val p = pending.values.firstOrNull { it.oauth?.nonce == nonce && it.oauth?.provider?.key == key && it.expires > now() }
            ?: throw OAuthError(HttpStatusCode.Gone)
        val grant = requireNotNull(p.oauth)
        p.oauth = null
        p.state = secret()
        return p to grant
    }
    @Synchronized fun login(p: Pending, identity: SocialIdentity) {
        attempt(p.state)
        p.identity = identity
    }
    @Synchronized fun finish(state: String, source: String, refresh: String? = null): String {
        val p = attempt(state)
        if (p.identity == null) throw OAuthError(HttpStatusCode.Unauthorized)
        p.source = source
        p.refresh = refresh
        p.oauth = null
        return (if (p.android) "/api/statsfm/connect/return" else "/") + "#statsfm-claim=" + p.claim
    }
    @Synchronized fun result(receipt: String, claim: String?, accounts: Accounts): Connected? {
        val p = pending[receipt]?.takeIf { it.expires > now() } ?: throw OAuthError(HttpStatusCode.Gone)
        if (claim != p.claim) return null
        val source = p.source ?: return null
        val account = accounts.loginSocial(requireNotNull(p.identity), source, p.refresh)
        pending.remove(receipt)
        return Connected(account, source)
    }
    @Synchronized fun cancel(receipt: String) { pending.remove(receipt) }
}

internal fun Route.statsFmConnectRoutes(accounts: Accounts, providers: Map<String, LoginProvider> = loginProviders(),
    now: () -> Long = { System.nanoTime() / 1_000_000 }) {
    val store = ConnectStore(now)
    fun ApplicationCall.receipt(): String {
        val auth = request.headers[HttpHeaders.Authorization].orEmpty()
        return auth.removePrefix("Bearer ").takeIf { auth.startsWith("Bearer ") && secretPattern.matches(it) }
            ?: throw OAuthError(HttpStatusCode.Unauthorized)
    }
    suspend fun ApplicationCall.guarded(poll: Boolean, block: suspend () -> Unit) {
        response.headers.append("Cache-Control", "no-store")
        response.headers.append("Referrer-Policy", "no-referrer")
        response.headers.append("Content-Security-Policy", "default-src 'none'; base-uri 'none'; frame-ancestors 'none'")
        try {
            store.limit(request.local.remoteHost, poll)
            block()
        } catch (e: OAuthError) {
            respond(e.status)
        } catch (_: IOException) { respond(HttpStatusCode.ServiceUnavailable) }
          catch (_: IllegalArgumentException) { respond(HttpStatusCode.BadGateway) }
    }
    get("/api/login/{provider}/callback") { call.guarded(false) {
        val key = call.parameters["provider"].orEmpty()
        val q = call.request.queryParameters
        val (p, grant) = store.consume(key, q["state"].orEmpty())
        val code = q["code"]?.takeIf { it.length in 1..2048 }
        val page = "/verify-profile.html#"
        var destination = page + p.state
        if (code != null && store.exchanges.tryAcquire()) {
            try {
                withContext(Dispatchers.IO) {
                    val tokens = grant.provider.tokens(code, grant.verifier)
                    if (key == "spotify") {
                        val refresh = tokens["refresh_token"]?.jsonPrimitive?.contentOrNull ?: throw IOException()
                        val access = tokens["access_token"]?.jsonPrimitive?.contentOrNull ?: throw IOException()
                        providerRequest(URI("https://api.spotify.com/v1/me/top/tracks?limit=1"), "Bearer $access")
                        destination = store.finish(p.state, "Spotify", refresh)
                    } else {
                        val access = tokens["access_token"]?.jsonPrimitive?.contentOrNull ?: throw IOException()
                        val info = providerRequest(URI(grant.provider.userinfo), "Bearer $access")
                        val id = info[if (key == "google") "sub" else "id"]?.jsonPrimitive?.contentOrNull
                            ?.takeIf { it.length in 1..200 } ?: throw IOException()
                        val name = listOf("name","global_name","username").firstNotNullOfOrNull {
                            info[it]?.jsonPrimitive?.contentOrNull?.takeIf(String::isNotBlank)
                        } ?: id
                        store.login(p, SocialIdentity(key, id, name.take(100)))
                    }
                }
            } catch (_: IOException) { destination = page + p.state + "!retry" }
              catch (_: IllegalArgumentException) { destination = page + p.state + "!retry" }
            finally { store.exchanges.release() }
        } else destination += "!retry"
        call.response.headers.append(HttpHeaders.Location, destination)
        call.respond(HttpStatusCode.SeeOther)
    } }
    route("/api/statsfm/connect") {
        get("/config") {
            call.response.headers.append("Cache-Control", "no-store")
            call.respondText("""{"available":${providers.keys.any { it != "spotify" }}}""", ContentType.Application.Json)
        }
        post("/start") { call.guarded(false) {
            if (call.request.headers[HttpHeaders.ContentLength]?.toLongOrNull()?.let { it != 0L } == true ||
                call.request.headers[HttpHeaders.TransferEncoding] != null) throw OAuthError(HttpStatusCode.BadRequest)
            val platform = call.request.queryParameters["platform"]
            if (platform !in listOf(null, "android", "web")) throw OAuthError(HttpStatusCode.BadRequest)
            call.respondText(wire.encodeToString(store.start(platform == "android")), ContentType.Application.Json)
        } }
        post("/options") { call.guarded(false) {
            val p = store.attempt(call.receipt())
            call.respondText(buildJsonObject {
                put("signedIn", p.identity != null)
                providers.keys.forEach { put(it, true) }
            }.toString(), ContentType.Application.Json)
        } }
        post("/authorize/{provider}") { call.guarded(false) {
            val provider = providers[call.parameters["provider"]] ?: throw OAuthError(HttpStatusCode.ServiceUnavailable)
            call.respondText(buildJsonObject { put("url", store.authorize(call.receipt(), provider)) }.toString(), ContentType.Application.Json)
        } }
        post("/source") { call.guarded(false) {
            val state = call.receipt()
            if (store.attempt(state).identity == null) throw OAuthError(HttpStatusCode.Unauthorized)
            val handle = statsHandle(call.request.queryParameters["user"].orEmpty()) ?: throw OAuthError(HttpStatusCode.BadRequest)
            val profile = try { withContext(Dispatchers.IO) { providerRequest(URI("https://api.stats.fm/api/v1/users/$handle"), null) } }
                catch (_: java.io.FileNotFoundException) { throw OAuthError(HttpStatusCode.NotFound) }
            val source = (profile["item"] as? JsonObject)?.get("id")?.jsonPrimitive?.contentOrNull
                ?.takeIf { statsHandle(it) == it } ?: throw OAuthError(HttpStatusCode.BadGateway)
            call.respondText(buildJsonObject { put("returnPath", store.finish(state, source)) }.toString(), ContentType.Application.Json)
        } }
        get("/result") { call.guarded(true) {
            val result = withContext(Dispatchers.IO) { store.result(call.receipt(), call.request.headers["X-StatsFM-Claim"], accounts) }
            if (result == null) call.respond(HttpStatusCode.Accepted)
            else call.respondText(wire.encodeToString(result), ContentType.Application.Json)
        } }
        delete("/result") { call.guarded(true) { store.cancel(call.receipt()); call.respond(HttpStatusCode.NoContent) } }
        get("/return") {
            val nonce = secret()
            call.response.headers.append("Cache-Control", "no-store")
            call.response.headers.append("Referrer-Policy", "no-referrer")
            call.response.headers.append("Content-Security-Policy", "default-src 'none'; script-src 'nonce-$nonce'; base-uri 'none'; frame-ancestors 'none'")
            call.respondText("""<!doctype html><html lang="pl"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>TunePrint</title><h1>Wróć do TunePrint</h1><p>Dokończ logowanie w aplikacji na tym urządzeniu.</p><a id="open" hidden>Otwórz aplikację TunePrint</a><script nonce="$nonce">if (/^#statsfm-claim=[A-Za-z0-9_-]{43}$/.test(location.hash)) {const link=document.getElementById('open');link.href='intent://tuneprint.mliczek.com/api/statsfm/connect/return'+location.hash+'#Intent;scheme=https;package=pl.tuneprint;end';link.hidden=false}</script></html>""", ContentType.Text.Html)
        }
    }
}
