package pl.tuneprint.server

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import pl.tuneprint.net.AccountProfile
import pl.tuneprint.net.GameStats
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64


private val accountJson = Json { encodeDefaults = true; ignoreUnknownKeys = true }
private const val SESSION_MS = 90L * 24 * 60 * 60 * 1000
internal data class SocialIdentity(val provider: String, val subject: String, val name: String)
internal class Accounts(
    private val file: Path = Path.of(System.getenv("TUNEPRINT_ACCOUNTS_FILE")
        ?: Path.of(System.getProperty("user.home"), ".local", "share", "tuneprint", "accounts.json").toString()),
) {
    @Serializable
    private data class Entry(val profile: AccountProfile, val sessions: Map<String, Long>, val matches: Set<String> = emptySet(),
                             val verifiedSessions: Set<String> = emptySet(), val spotifyRefresh: String? = null)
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
    fun loginVerifiedStatsFm(user: StatsFmIdentity): AccountProfile {
        return login("statsfm-" + hash(user.id), user.name, user.id, null)
    }

    @Synchronized fun loginSocial(user: SocialIdentity, source: String, refresh: String?): AccountProfile =
        login(user.provider + "-" + hash(user.subject), user.name, source, refresh)

    @Synchronized fun spotifyRefresh(token: String): String? = identify(token)?.let { entries()[it]?.spotifyRefresh }

    @Synchronized fun rotateSpotifyToken(token: String, previous: String, next: String) {
        val id = identify(token) ?: return
        val entry = entries().getValue(id)
        if (entry.spotifyRefresh == previous && next != previous)
            save(entries() + (id to entry.copy(spotifyRefresh = next)))
    }

    private fun login(id: String, name: String, source: String, refresh: String?): AccountProfile {
        val old = entries()[id]
        val profile = AccountProfile(name, null, old?.profile?.stats ?: GameStats(), accountId = id, verifiedStatsFmSource = source)
        val now = System.currentTimeMillis()
        val token = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also(random::nextBytes))
        val sessions = old?.sessions.orEmpty().filterValues { it > now }.entries.sortedByDescending { it.value }
            .take(15).associate { it.toPair() } + (hash(token) to now + SESSION_MS)
        val verified = old?.verifiedSessions.orEmpty().intersect(sessions.keys) + hash(token)
        save(entries() + (id to Entry(profile, sessions, old?.matches.orEmpty(), verified, refresh)))
        return profile.copy(token = token)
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
        val entry = entries().getValue(id)
        entry.profile.copy(accountId = id, verifiedStatsFmSource = entry.profile.verifiedStatsFmSource.takeIf { hash(token) in entry.verifiedSessions })
    }

    fun verifiedAccountId(token: String): String? = profile(token)?.takeIf { it.verifiedStatsFmSource != null }?.accountId

    @Synchronized
    fun revokeStatsFmProof(statsId: String) {
        val id = "statsfm-" + hash(statsId)
        val entry = entries()[id] ?: return
        if (entry.verifiedSessions.isNotEmpty()) save(entries() + (id to entry.copy(verifiedSessions = emptySet())))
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

internal fun Route.accountRoutes(accounts: Accounts) {
    get("/api/account") {
        call.response.headers.append(HttpHeaders.CacheControl, "no-store")
        val header = call.request.headers[HttpHeaders.Authorization].orEmpty()
        val token = header.substringAfter("Bearer ", "")
        if (!header.startsWith("Bearer ") || token.isBlank() || token.length > 8192) {
            call.respond(HttpStatusCode.Unauthorized)
            return@get
        }
        try {
            val profile = withContext(Dispatchers.IO) { accounts.profile(token) }
            if (profile == null) call.respond(HttpStatusCode.Unauthorized)
            else call.respondText(accountJson.encodeToString(profile), ContentType.Application.Json)
        } catch (_: IOException) {
            call.respond(HttpStatusCode.ServiceUnavailable)
        }
    }
}
