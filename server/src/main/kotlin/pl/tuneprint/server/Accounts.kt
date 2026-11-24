package pl.tuneprint.server

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.utils.io.readRemaining
import kotlinx.io.readByteArray
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.*
import pl.tuneprint.net.AccountProfile
import pl.tuneprint.net.GameStats
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale
import java.text.Normalizer
import java.util.concurrent.Semaphore
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

internal data class SpotifyUser(val id: String, val name: String, val imageUrl: String?)

private val accountJson = Json { encodeDefaults = true }
private const val SESSION_MS = 90L * 24 * 60 * 60 * 1000
private const val HASH_ROUNDS = 600_000
private val handlePattern = Regex("[\\p{L}\\p{Nd}._-]{3,32}")

@Serializable
private data class Credentials(val name: String, val password: String)

private class AuthFailure(val status: HttpStatusCode) : RuntimeException()

/** Limit both concentrated guesses and attempts spread over many handles. */
private class AuthLimits {
    private data class Window(val until: Long, var count: Int = 0)
    private val windows = mutableMapOf<String, Window>()
    private var cleanupAt = 0L

    @Synchronized
    fun check(source: String, handle: String) {
        val now = System.nanoTime() / 1_000_000
        if (now >= cleanupAt) {
            windows.entries.removeIf { it.value.until <= now }
            cleanupAt = now + 60_000
        }
        fun count(key: String, max: Int, duration: Long) {
            val window = windows[key]?.takeIf { it.until > now } ?: Window(now + duration).also { windows[key] = it }
            if (window.count >= max) throw AuthFailure(HttpStatusCode.TooManyRequests)
            window.count++
        }
        count("total", 150, 60_000)
        count("source:$source", 40, 60_000)
        count("name:$handle", 10, 300_000)
    }
}

internal class Accounts(
    private val file: Path = Path.of(System.getenv("TUNEPRINT_ACCOUNTS_FILE")
        ?: Path.of(System.getProperty("user.home"), ".local", "share", "tuneprint", "accounts.json").toString()),
) {
    @Serializable
    private data class PasswordHash(val salt: String, val digest: String, val rounds: Int)
    @Serializable
    private data class Entry(val profile: AccountProfile, val sessions: Map<String, Long>, val matches: Set<String> = emptySet(),
                             val password: PasswordHash? = null)
    private val random = SecureRandom()
    private val authLimits = AuthLimits()
    private val hashingSlots = Semaphore(2)
    private var saved: Map<String, Entry>? = null
    private fun entries(): Map<String, Entry> = saved ?: (if (Files.exists(file))
        accountJson.decodeFromString<Map<String, Entry>>(Files.readString(file)) else emptyMap()).also { saved = it }

    private fun save(next: Map<String, Entry>) {
        atomicWrite(file, accountJson.encodeToString(next))
        saved = next
    }

    private fun atomicWrite(target: Path, data: String) {
        val dir = file.toAbsolutePath().parent
        Files.createDirectories(dir)
        val tmp = Files.createTempFile(dir, ".accounts-", ".tmp")
        try {
            java.io.FileOutputStream(tmp.toFile()).use { out ->
                out.write(data.toByteArray(Charsets.UTF_8))
                out.fd.sync()
            }
            Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(tmp)
        }
    }

    private fun hash(value: String) = Base64.getUrlEncoder().withoutPadding().encodeToString(
        MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8)))

    @Synchronized
    fun login(user: SpotifyUser): AccountProfile {
        val id = hash(user.id)
        return externalSession(id, user.name, user.imageUrl)
    }

    @Synchronized
    fun loginVerifiedStatsFm(user: StatsFmIdentity): AccountProfile =
        externalSession("statsfm-" + hash(user.id), user.name, null, user.id)

    private fun externalSession(id: String, name: String, imageUrl: String?, verifiedSource: String? = null): AccountProfile {
        val old = entries()[id]
        val profile = AccountProfile(name, imageUrl, old?.profile?.stats ?: GameStats(), accountId = id, verifiedStatsFmSource = verifiedSource)
        return issue(id, Entry(profile, old?.sessions.orEmpty(), old?.matches.orEmpty()))
    }

    // Caller holds this Accounts instance's lock. Merge the latest stats and sessions before saving.
    private fun issue(id: String, entry: Entry): AccountProfile {
        val now = System.currentTimeMillis()
        val token = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also(random::nextBytes))
        val sessions = entry.sessions.filterValues { it > now }.entries.sortedByDescending { it.value }
            .take(15).associate { it.toPair() } + (hash(token) to now + SESSION_MS)
        save(entries() + (id to entry.copy(sessions = sessions)))
        return entry.profile.copy(token = token)
    }

    fun authenticate(name: String, password: String, register: Boolean, source: String): AccountProfile {
        val display = Normalizer.normalize(name.trim(), Normalizer.Form.NFKC)
        if (!handlePattern.matches(display) || password.length !in 8..128 || password.isBlank())
            throw AuthFailure(HttpStatusCode.BadRequest)
        // Separate namespace: a public Spotify name, account ID or avatar cannot claim a named account.
        val id = "local-" + hash(display.lowercase(Locale.ROOT))
        authLimits.check(source, id)
        if (!hashingSlots.tryAcquire()) throw AuthFailure(HttpStatusCode.TooManyRequests)
        try {
            val known = synchronized(this) { entries()[id]?.password }
            if (register && known != null) throw AuthFailure(HttpStatusCode.Conflict)
            val salt = known?.let { Base64.getDecoder().decode(it.salt) } ?: ByteArray(16).also(random::nextBytes)
            val rounds = known?.rounds ?: HASH_ROUNDS
            val spec = PBEKeySpec(password.toCharArray(), salt, rounds, 256)
            val digest = try { SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded }
                finally { spec.clearPassword() }
            if (!register && (known == null || !MessageDigest.isEqual(digest, Base64.getDecoder().decode(known.digest))))
                throw AuthFailure(HttpStatusCode.Unauthorized)
            return synchronized(this) {
                val current = entries()[id]
                if (register && current != null) throw AuthFailure(HttpStatusCode.Conflict)
                val account = current ?: Entry(AccountProfile(display, null, GameStats(), accountId = id), emptyMap(),
                    password = PasswordHash(Base64.getEncoder().encodeToString(salt), Base64.getEncoder().encodeToString(digest), rounds))
                issue(id, account)
            }
        } finally { hashingSlots.release() }
    }

    @Synchronized
    fun identify(token: String): String? {
        if (token.length != 43) return null
        val digest = hash(token)
        val now = System.currentTimeMillis()
        return entries().entries.firstOrNull { (it.value.sessions[digest] ?: 0) > now }?.key
    }

    @Synchronized
    fun profile(token: String): AccountProfile? = identify(token)?.let { id ->
        entries().getValue(id).profile.copy(accountId = id)
    }

    private val journalPrefix = file.fileName.toString() + ".match-"

    @Synchronized
    fun stage(matchId: String, results: Map<String, GameStats>) {
        val target = file.resolveSibling(journalPrefix + java.util.UUID.fromString(matchId))
        atomicWrite(target, accountJson.encodeToString(results))
    }

    @Synchronized
    fun recover() {
        val dir = file.toAbsolutePath().parent
        if (!Files.isDirectory(dir)) return
        Files.newDirectoryStream(dir) { it.fileName.toString().startsWith(journalPrefix) }.use { journals ->
            for (journal in journals) {
                val matchId = journal.fileName.toString().removePrefix(journalPrefix)
                val results = accountJson.decodeFromString<Map<String, GameStats>>(Files.readString(journal))
                record(matchId, results)
                Files.delete(journal)
            }
        }
    }

    @Synchronized
    fun record(matchId: String, results: Map<String, GameStats>) {
        val next = entries().toMutableMap()
        for ((id, delta) in results) {
            val entry = next.getValue(id)
            if (matchId in entry.matches) continue
            val s = entry.profile.stats
            val total = GameStats(s.games + delta.games, s.wins + delta.wins,
                s.guessed + delta.guessed, s.rounds + delta.rounds)
            next[id] = entry.copy(profile = entry.profile.copy(stats = total), matches = entry.matches + matchId)
        }
        if (next != entries()) save(next)
    }
}

private suspend fun spotifyUser(token: String): SpotifyUser? = withContext(Dispatchers.IO) {
    val connection = URI("https://api.spotify.com/v1/me").toURL().openConnection() as HttpURLConnection
    try {
        connection.instanceFollowRedirects = false
        connection.connectTimeout = 6000
        connection.readTimeout = 8000
        connection.setRequestProperty("Authorization", "Bearer " + token)
        when (connection.responseCode) {
            401, 403 -> return@withContext null
            200 -> Unit
            else -> throw IOException("Spotify profile unavailable")
        }
        val user = connection.inputStream.bufferedReader().use { Json.parseToJsonElement(it.readText()).jsonObject }
        val id = user["account_id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: throw IOException("Missing Spotify account identifier")
        val name = user["display_name"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: "Gracz Spotify"
        val photo = (user["images"] as? JsonArray)?.firstOrNull()?.jsonObject?.get("url")?.jsonPrimitive?.contentOrNull
        SpotifyUser(id, name, photo?.takeIf { it.startsWith("https://") })
    } finally { connection.disconnect() }
}

internal fun Route.accountRoutes(accounts: Accounts, lookup: suspend (String) -> SpotifyUser? = ::spotifyUser) {
    suspend fun handleCredentials(call: ApplicationCall, register: Boolean) {
        call.response.headers.append(HttpHeaders.CacheControl, "no-store")
        try {
            val body = call.receiveChannel().readRemaining(4097).readByteArray()
            if (body.size > 4096) throw AuthFailure(HttpStatusCode.PayloadTooLarge)
            val credentials = accountJson.decodeFromString<Credentials>(body.decodeToString())
            val source = call.request.local.remoteHost
            val profile = withContext(Dispatchers.IO) {
                accounts.authenticate(credentials.name, credentials.password, register, source)
            }
            call.respondText(accountJson.encodeToString(profile), ContentType.Application.Json)
        } catch (failure: AuthFailure) {
            call.respond(failure.status)
        } catch (_: SerializationException) {
            call.respond(HttpStatusCode.BadRequest)
        } catch (_: IOException) {
            call.respond(HttpStatusCode.ServiceUnavailable)
        }
    }
    post("/api/account/register") { handleCredentials(call, register = true) }
    post("/api/account/signin") { handleCredentials(call, register = false) }
    suspend fun respondProfile(call: ApplicationCall, login: Boolean = false) {
        call.response.headers.append(HttpHeaders.CacheControl, "no-store")
        val header = call.request.headers[HttpHeaders.Authorization].orEmpty()
        val token = header.substringAfter("Bearer ", "")
        if (!header.startsWith("Bearer ") || token.isBlank() || token.length > 8192) {
            call.respond(HttpStatusCode.Unauthorized)
            return
        }
        try {
            val profile = if (login) lookup(token)?.let(accounts::login) else accounts.profile(token)
            if (profile == null) call.respond(HttpStatusCode.Unauthorized)
            else call.respondText(accountJson.encodeToString(profile), ContentType.Application.Json)
        } catch (_: IOException) {
            call.respond(HttpStatusCode.ServiceUnavailable)
        }
    }
    post("/api/account/login") { respondProfile(call, login = true) }
    get("/api/account") { respondProfile(call) }
}
