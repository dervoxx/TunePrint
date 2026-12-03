package pl.tuneprint.server

import io.ktor.client.request.*
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import pl.tuneprint.net.AccountProfile
import pl.tuneprint.net.GameStats
import java.nio.file.Files
import kotlin.test.*

class AccountsTest {
    @Test fun deprecatedSignInSessionsCannotAuthenticateAfterRestart() {
        val dir = Files.createTempDirectory("tp-deprecated-login")
        val file = dir.resolve("accounts.json")
        try {
            val accounts = Accounts(file)
            val spotify = accounts.login(SpotifyUser("spotify", "Spotify", null))
            val legacy = accounts.login(SpotifyUser("legacy", "Legacy", null))
            val stored = Files.readString(file).replace("\"${legacy.accountId}\":", "\"google-${legacy.accountId}\":")
                .replace("\"sessions\":", "\"verifiedSessions\":[],\"sessions\":")
            Files.writeString(file, stored)

            val restarted = Accounts(file)
            assertNotNull(restarted.profile(spotify.token!!))
            assertNull(restarted.profile(legacy.token!!))
            restarted.login(SpotifyUser("new", "New", null))
            assertNull(Accounts(file).profile(legacy.token!!))
        } finally {
            Files.deleteIfExists(file)
            Files.deleteIfExists(dir)
        }
    }

    @Test fun restartReplaysPendingResultExactlyOnce() {
        val dir = Files.createTempDirectory("tp-recover")
        val path = dir.resolve("accounts.json")
        val first = Accounts(path)
        val profile = first.login(SpotifyUser("a", "A", null))
        val match = java.util.UUID.randomUUID().toString()
        val delta = GameStats(1, 1, 2, 3)
        val totals = mapOf(profile.accountId!! to delta)
        try {
            first.stage(match, totals)
            Accounts(path).recover()
            assertEquals(delta, Accounts(path).profile(profile.token!!)?.stats)
            first.stage(match, totals)
            Accounts(path).recover()
            assertEquals(delta, Accounts(path).profile(profile.token!!)?.stats)
        } finally {
            Files.deleteIfExists(path)
            Files.deleteIfExists(dir)
        }
    }

    @Test
    fun devicesSharePersistentStatsAndCannotEraseThem() = testApplication {
        val file = Files.createTempDirectory("tp-account-test").resolve("accounts.json")
        val accounts = Accounts(file)
        application {
            routing {
                accountRoutes(accounts) { token ->
                    if (token in listOf("a", "b")) SpotifyUser(token, "Ten sam nick", null) else null
                }
            }
        }
        try {
            suspend fun login(key: String): String {
                val response = client.post("/api/account/login") { bearerAuth(key) }
                return Json.decodeFromString<AccountProfile>(response.bodyAsText()).token!!
            }
            val phone = login("a")
            val web = login("a")
            val other = login("b")
            assertNotEquals(phone, web)
            val stats = GameStats(2, 1, 3, 5)
            accounts.record("test-game", mapOf(accounts.identify(phone)!! to stats, accounts.identify(other)!! to stats))
            val before = client.get("/api/account") { bearerAuth(web) }
            assertEquals(stats, Json.decodeFromString<AccountProfile>(before.bodyAsText()).stats)
            assertEquals(HttpStatusCode.Unauthorized, client.get("/api/account") { bearerAuth("fake") }.status)
            assertEquals(HttpStatusCode.NotFound, client.delete("/api/account/stats") { bearerAuth(web) }.status)
            val restarted = Accounts(file)
            assertEquals(stats, restarted.profile(phone)?.stats)
            assertEquals(stats, restarted.profile(other)?.stats)
            assertFalse(Files.readString(file).contains(phone))
        } finally {
            Files.deleteIfExists(file)
            Files.deleteIfExists(file.parent)
        }
    }
}
