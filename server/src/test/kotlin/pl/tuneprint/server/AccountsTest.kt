package pl.tuneprint.server

import io.ktor.client.request.*
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import pl.tuneprint.net.AccountProfile
import pl.tuneprint.net.GameStats
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlin.test.*

class AccountsTest {
    @Test fun namedAccountsKeepIndependentPersistentIdentity() = testApplication {
        val file = Files.createTempDirectory("tp-named").resolve("accounts.json")
        val accounts = Accounts(file)
        application { routing { accountRoutes(accounts) } }
        try {
            suspend fun auth(route: String, name: String, pass: String = "example-password") =
                client.post("/api/account/$route") {
                    contentType(io.ktor.http.ContentType.Application.Json)
                    setBody("""{"name":"$name","password":"$pass"}""")
                }
            val spotify = accounts.login(SpotifyUser("sam", "Säm", null))
            val registered = auth("register", "Säm")
            assertEquals(HttpStatusCode.OK, registered.status)
            val named = Json.decodeFromString<AccountProfile>(registered.bodyAsText())
            assertNotEquals(spotify.accountId, named.accountId)
            assertEquals("no-store", registered.headers["Cache-Control"])
            assertEquals(HttpStatusCode.Conflict, auth("register", " SÄM ").status)
            assertEquals(HttpStatusCode.Unauthorized, auth("signin", "säm", "wrong-password").status)
            assertEquals(HttpStatusCode.Unauthorized, auth("signin", "unknown").status)
            assertEquals(HttpStatusCode.BadRequest, auth("register", "?!").status)
            assertEquals(HttpStatusCode.BadRequest, auth("register", "marta", "short").status)
            val stats = GameStats(1, 1, 2, 3)
            accounts.record("named-match", mapOf(named.accountId!! to stats))
            val signed = Json.decodeFromString<AccountProfile>(auth("signin", "säm").bodyAsText())
            assertNotEquals(named.token, signed.token)
            assertEquals(stats, Accounts(file).profile(signed.token!!)?.stats)
            assertEquals(GameStats(), Accounts(file).profile(spotify.token!!)?.stats)
            assertFalse(Files.readString(file).contains("example-password"))
            repeat(10) { auth("signin", "another", "wrong-password") }
            assertEquals(HttpStatusCode.TooManyRequests, auth("signin", "another", "wrong-password").status)
            assertEquals(HttpStatusCode.PayloadTooLarge, auth("register", "marta", "x".repeat(5000)).status)
        } finally {
            Files.deleteIfExists(file)
            Files.deleteIfExists(file.parent)
        }
    }

    @Test fun concurrentRegistrationCreatesOnlyOneAccount() {
        val file = Files.createTempDirectory("tp-race").resolve("accounts.json")
        val accounts = Accounts(file)
        val start = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)
        try {
            val attempts = List(2) { index -> executor.submit<Boolean> {
                start.await()
                runCatching { accounts.authenticate("racer", "test-password-$index", true, "local") }.isSuccess
            } }
            start.countDown()
            assertEquals(1, attempts.count { it.get() })
        } finally {
            executor.shutdownNow()
            Files.deleteIfExists(file)
            Files.deleteIfExists(file.parent)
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
