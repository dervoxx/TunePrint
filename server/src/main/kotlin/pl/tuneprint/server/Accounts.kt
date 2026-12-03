package pl.tuneprint.server

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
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

internal data class SpotifyUser(val id: String, val name: String, val imageUrl: String?)

private val accountJson = Json { encodeDefaults = true; ignoreUnknownKeys = true }
private val spotifyAccountKey = Regex("[A-Za-z0-9_-]{43}")
private const val SESSION_MS = 90L * 24 * 60 * 60 * 1000

internal class Accounts(
    private val file: Path = Path.of(System.getenv("TUNEPRINT_ACCOUNTS_FILE")
        ?: Path.of(System.getProperty("user.home"), ".local", "share", "tuneprint", "accounts.json").toString()),
) {
    @Serializable
    private data class Entry(val profile: AccountProfile, val sessions: Map<String, Long>, val matches: Set<String> = emptySet())
    private val random = SecureRandom()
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
        val old = entries()[id]
        val profile = AccountProfile(user.name, user.imageUrl, old?.profile?.stats ?: GameStats(), accountId = id)
        val now = System.currentTimeMillis()
        val token = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also(random::nextBytes))
        val sessions = old?.sessions.orEmpty().filterValues { it > now }.entries.sortedByDescending { it.value }
            .take(15).associate { it.toPair() } + (hash(token) to now + SESSION_MS)
        save(entries() + (id to Entry(profile, sessions, old?.matches.orEmpty())))
        return profile.copy(token = token)
    }

    @Synchronized
    fun identify(token: String): String? {
        if (token.length != 43) return null
        val digest = hash(token)
        val now = System.currentTimeMillis()
        return entries().entries.firstOrNull { (id, entry) ->
            spotifyAccountKey.matches(id) && (entry.sessions[digest] ?: 0) > now
        }?.key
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
