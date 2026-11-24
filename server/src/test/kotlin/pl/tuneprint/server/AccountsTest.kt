package pl.tuneprint.server

import io.ktor.client.request.*
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import pl.tuneprint.net.AccountProfile
import pl.tuneprint.net.GameStats
import java.nio.file.Files
import kotlin.test.*

class AccountsTest {
    @Test fun retiredPasswordRoutesPreserveLegacySessions() = testApplication {
        val file = Files.createTempDirectory("tp-legacy").resolve("accounts.json")
        val token = "a".repeat(43)
        val digest = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(
            java.security.MessageDigest.getInstance("SHA-256").digest(token.toByteArray()))
        Files.writeString(file, """{"local-legacy":{"profile":{"name":"Marta","imageUrl":null,"stats":{"wins":3}},"sessions":{"$digest":9223372036854775807},"password":{"salt":"old","digest":"old","rounds":600000}}}""")
        val accounts = Accounts(file)
        application { routing { accountRoutes(accounts) } }
        try {
            assertEquals(HttpStatusCode.NotFound, client.post("/api/account/signin").status)
            assertEquals(HttpStatusCode.NotFound, client.post("/api/account/register").status)
            val profile = accounts.profile(token)!!
            assertEquals(3, profile.stats.wins)
            assertNull(profile.verifiedStatsFmSource)
            assertEquals(HttpStatusCode.NotFound, client.post("/api/account/login").status)
            accounts.loginVerifiedStatsFm(StatsFmIdentity("distinct", "Marta"))
            assertEquals(profile, Accounts(file).profile(token))
        } finally {
            Files.deleteIfExists(file)
            Files.deleteIfExists(file.parent)
        }
    }

    @Test fun freshSpotifyProofDoesNotUpgradeAnOldToken() {
        val file = Files.createTempDirectory("tp-prior-proof").resolve("accounts.json")
        try {
            val user = StatsFmIdentity("481", "Marta")
            val original = Accounts(file)
            val previous = original.loginVerifiedStatsFm(user)
            original.record("old-game", mapOf(previous.accountId!! to GameStats(games = 1)))
            val legacy = Json.parseToJsonElement(Files.readString(file)).jsonObject.mapValues {
                JsonObject(it.value.jsonObject - "verifiedSessions")
            }
            Files.writeString(file, JsonObject(legacy).toString())
            val restarted = Accounts(file)
            val fresh = restarted.loginVerifiedStatsFm(user)
            assertEquals(1, restarted.profile(previous.token!!)?.stats?.games)
            assertNull(restarted.verifiedAccountId(previous.token!!))
            assertEquals(previous.accountId, restarted.verifiedAccountId(fresh.token!!))
        } finally {
            Files.deleteIfExists(file)
            Files.deleteIfExists(file.parent)
        }
    }

    @Test fun restartReplaysPendingResultExactlyOnce() {
        val dir = Files.createTempDirectory("tp-recover")
        val path = dir.resolve("accounts.json")
        val first = Accounts(path)
        val profile = first.loginVerifiedStatsFm(StatsFmIdentity("a", "A"))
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
        application { routing { accountRoutes(accounts) } }
        try {
            fun login(key: String) = accounts.loginVerifiedStatsFm(StatsFmIdentity(key, "Ten sam nick")).token!!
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
