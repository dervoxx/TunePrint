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

internal const val statsCallback = "https://tuneprint.mliczek.com/api/statsfm/connect/callback"
private val url64 = Base64.getUrlEncoder().withoutPadding()
private val random = SecureRandom()
private val secretPattern = Regex("[A-Za-z0-9_-]{43}")
private val wire = Json { encodeDefaults = true }
private fun secret() = url64.encodeToString(ByteArray(32).also(random::nextBytes))
private fun form(s: String) = URLEncoder.encode(s, Charsets.UTF_8)
internal data class StatsFmIdentity(val id: String, val name: String)
private class MissingSpotify(val statsId: String) : IOException()

internal data class StatsFmOAuth(val authorize: URI, val token: URI, val userinfo: URI, val clientId: String,
    val clientSecret: String? = null, val scope: String? = null) {
    companion object {
        fun configured(env: Map<String, String> = System.getenv()): StatsFmOAuth? {
            fun value(key: String) = env["STATSFM_OAUTH_$key"]?.takeIf { it.isNotBlank() && it.length <= 4096 && it.none(Char::isISOControl) }
            fun endpoint(key: String): URI? = value(key)?.let { runCatching { URI(it) }.getOrNull() }?.takeIf {
                it.scheme == "https" && it.host != null && it.userInfo == null && it.fragment == null && it.query == null
            }
            if (listOf("CLIENT_SECRET", "SCOPE").any { !env["STATSFM_OAUTH_$it"].isNullOrEmpty() && value(it) == null }) return null
            return StatsFmOAuth(endpoint("AUTHORIZE_URL") ?: return null, endpoint("TOKEN_URL") ?: return null,
                endpoint("USERINFO_URL") ?: return null, value("CLIENT_ID") ?: return null, value("CLIENT_SECRET"), value("SCOPE"))
        }
    }

    fun authorization(state: String, verifier: String): String {
        val challenge = url64.encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))
        val params = mutableMapOf("response_type" to "code", "client_id" to clientId, "redirect_uri" to statsCallback,
            "state" to state, "code_challenge_method" to "S256", "code_challenge" to challenge)
        scope?.let { params["scope"] = it }
        return "$authorize?" + params.entries.joinToString("&") { (key, value) -> "$key=${form(value)}" }
    }

    private fun request(target: URI, authorization: String?, body: String? = null): JsonObject {
        val conn = target.toURL().openConnection() as HttpURLConnection
        try {
            conn.instanceFollowRedirects = false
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
            if (conn.responseCode != 200) throw IOException("Provider request failed")
            val bytes = conn.inputStream.use { it.readNBytes(65_537) }
            if (bytes.size > 65_536) throw IOException("Provider response too large")
            return Json.parseToJsonElement(bytes.decodeToString()).jsonObject
        } finally { conn.disconnect() }
    }

    // The trusted userinfo endpoint must identify the current bearer, returning its immutable stats.fm ID
    // as item.id (stats.fm API envelope) or id (unwrapped). This ID is also the source accepted by /users/{id}.
    fun exchange(code: String, verifier: String): StatsFmIdentity {
        val basic = clientSecret?.let { "Basic " + Base64.getEncoder().encodeToString("${form(clientId)}:${form(it)}".toByteArray()) }
        val body = "grant_type=authorization_code&code=${form(code)}&redirect_uri=${form(statsCallback)}&code_verifier=${form(verifier)}" +
            if (basic == null) "&client_id=${form(clientId)}" else ""
        val tokens = request(token, basic, body)
        val access = (tokens["access_token"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            ?.takeIf { it.length in 1..8192 && it.all { c -> c.code in 33..126 } } ?: throw IOException("Missing access token")
        val kind = (tokens["token_type"] as? JsonPrimitive)?.contentOrNull
        if (kind != null && !kind.equals("Bearer", ignoreCase = true)) throw IOException("Unsupported token type")
        val response = request(userinfo, "Bearer $access")
        val user = response["item"]?.jsonObject ?: response
        val id = (user["id"] as? JsonPrimitive)?.let {
            if (it.isString || it.longOrNull != null) it.contentOrNull else null
        }?.takeIf { statsHandle(it) == it } ?: throw IOException("Missing immutable provider ID")
        val spotify = user["spotifyAuth"] as? JsonObject ?: throw MissingSpotify(id)
        val spotifyId = (spotify["platformUserId"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
        if (spotifyId.isNullOrBlank() || spotifyId.length > 256 || spotifyId.any(Char::isISOControl) ||
            listOf("disabled", "revoked").any { flag -> flag in spotify && spotify[flag] != JsonPrimitive(false) })
            throw MissingSpotify(id)
        val name = sequenceOf("displayName", "display_name", "username").mapNotNull {
            (user[it] as? JsonPrimitive)?.takeIf { p -> p.isString }?.contentOrNull
        }.firstOrNull { it.isNotBlank() && it.length <= 100 && it.none(Char::isISOControl) } ?: id
        return StatsFmIdentity(id, name)
    }
}

@Serializable private data class StartReply(val authorizationUrl: String, val receipt: String)
@Serializable private data class Connected(val account: AccountProfile, val source: String)
private class OAuthError(val status: HttpStatusCode) : RuntimeException()

private class ConnectStore(val provider: StatsFmOAuth?, val now: () -> Long) {
    class Pending(val android: Boolean, val expires: Long, val state: String = secret(), val verifier: String = secret(),
        val receipt: String = secret(), val claim: String = secret()) {
        var started = false
        var identity: StatsFmIdentity? = null
        var error: HttpStatusCode? = null
    }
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
        val oauth = provider ?: throw OAuthError(HttpStatusCode.ServiceUnavailable)
        if (pending.size >= 256) throw OAuthError(HttpStatusCode.TooManyRequests)
        val p = Pending(android, now() + 300_000)
        pending[p.receipt] = p
        return StartReply(oauth.authorization(p.state, p.verifier), p.receipt)
    }
    @Synchronized fun begin(state: String): Pending {
        val p = pending.values.firstOrNull { it.state == state && !it.started && it.expires > now() }
            ?: throw OAuthError(HttpStatusCode.Gone)
        p.started = true
        return p
    }
    @Synchronized fun finish(p: Pending, identity: StatsFmIdentity?, error: HttpStatusCode?) {
        if (pending[p.receipt] !== p || p.expires <= now()) throw OAuthError(HttpStatusCode.Gone)
        p.identity = identity
        p.error = error
    }
    @Synchronized fun result(receipt: String, claim: String?, accounts: Accounts): Connected? {
        val p = pending[receipt] ?: throw OAuthError(HttpStatusCode.Gone)
        if (p.expires <= now()) { pending.remove(receipt); throw OAuthError(HttpStatusCode.Gone) }
        if (claim == null || !secretPattern.matches(claim) || !MessageDigest.isEqual(claim.toByteArray(), p.claim.toByteArray())) return null
        p.error?.let { pending.remove(receipt); throw OAuthError(it) }
        val user = p.identity ?: return null
        val account = accounts.loginVerifiedStatsFm(user)
        pending.remove(receipt)
        return Connected(account, user.id)
    }
    @Synchronized fun cancel(receipt: String) { pending.remove(receipt) }
    @Synchronized fun invalidateSpotifyProof(id: String) {
        pending.values.filter { it.identity?.id == id }.forEach {
            it.identity = null
            it.error = HttpStatusCode.UnprocessableEntity
        }
    }
}

internal fun Route.statsFmConnectRoutes(accounts: Accounts, provider: StatsFmOAuth? = StatsFmOAuth.configured(),
    now: () -> Long = { System.nanoTime() / 1_000_000 }) {
    val store = ConnectStore(provider, now)
    suspend fun ApplicationCall.returnToClient(p: ConnectStore.Pending) {
        val path = if (p.android) "/api/statsfm/connect/return" else "/"
        val link = "https://tuneprint.mliczek.com$path#statsfm-claim=${p.claim}"
        response.headers.append(HttpHeaders.Location, link)
        respondText("""<!doctype html><html lang="pl"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>TunePrint</title><a href="$link">Wróć do TunePrint</a></html>""", ContentType.Text.Html, HttpStatusCode.SeeOther)
    }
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
            if (e.status == HttpStatusCode.UnprocessableEntity)
                respondText("Połącz aktywne konto Spotify w stats.fm, a następnie zaloguj się ponownie.", status = e.status)
            else respond(e.status)
        }
        catch (_: IOException) { respond(HttpStatusCode.ServiceUnavailable) }
    }
    route("/api/statsfm/connect") {
        get("/config") {
            call.response.headers.append("Cache-Control", "no-store")
            call.respondText("""{"available":${provider != null}}""", ContentType.Application.Json)
        }
        post("/start") { call.guarded(false) {
            if (call.request.headers[HttpHeaders.ContentLength]?.toLongOrNull()?.let { it != 0L } == true ||
                call.request.headers[HttpHeaders.TransferEncoding] != null) throw OAuthError(HttpStatusCode.BadRequest)
            val platform = call.request.queryParameters["platform"]
            if (platform !in listOf(null, "android", "web")) throw OAuthError(HttpStatusCode.BadRequest)
            call.respondText(wire.encodeToString(store.start(platform == "android")), ContentType.Application.Json)
        } }
        get("/callback") { call.guarded(false) {
            val q = call.request.queryParameters
            val state = q.getAll("state")?.singleOrNull()?.takeIf(secretPattern::matches) ?: throw OAuthError(HttpStatusCode.BadRequest)
            val p = store.begin(state)
            if (q["error"] != null) {
                store.finish(p, null, HttpStatusCode.Forbidden)
                call.returnToClient(p)
                return@guarded
            }
            val code = q.getAll("code")?.singleOrNull()?.takeIf { it.length in 1..2048 && it.none(Char::isISOControl) }
            if (code == null) { store.finish(p, null, HttpStatusCode.BadRequest); call.returnToClient(p); return@guarded }
            if (!store.exchanges.tryAcquire()) {
                store.finish(p, null, HttpStatusCode.TooManyRequests)
                call.returnToClient(p)
                return@guarded
            }
            val user = try { withContext(Dispatchers.IO) { requireNotNull(provider).exchange(code, p.verifier) } }
            catch (missing: MissingSpotify) {
                store.invalidateSpotifyProof(missing.statsId)
                withContext(Dispatchers.IO) { accounts.revokeStatsFmProof(missing.statsId) }
                store.finish(p, null, HttpStatusCode.UnprocessableEntity)
                call.returnToClient(p)
                return@guarded
            }
            catch (_: IOException) { null }
            catch (_: IllegalArgumentException) { null }
            finally { store.exchanges.release() }
            store.finish(p, user, if (user == null) HttpStatusCode.BadGateway else null)
            call.returnToClient(p)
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
