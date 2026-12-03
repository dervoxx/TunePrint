package pl.tuneprint.server

import io.ktor.client.request.*
import io.ktor.client.statement.bodyAsText
import io.ktor.http.*
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.*
import java.net.URI
import java.nio.file.Files
import kotlin.test.*

class StatsFmConnectTest {
    @Test fun providersRequireTheirOwnCredentials() {
        assertTrue(loginProviders(emptyMap()).isEmpty())
        assertTrue(loginProviders(mapOf("DISCORD_CLIENT_ID" to "id")).isEmpty())
        val providers = loginProviders(mapOf("GOOGLE_CLIENT_ID" to "google", "GOOGLE_CLIENT_SECRET" to "secret",
            "DISCORD_CLIENT_ID" to "discord", "DISCORD_CLIENT_SECRET" to "secret", "SPOTIFY_CLIENT_ID" to "spotify"))
        assertEquals(setOf("google", "discord", "spotify"), providers.keys)
        for ((key, provider) in providers) {
            assertTrue(provider.callback.endsWith("/$key/callback"))
            assertEquals(key != "discord", provider.url("nonce", "verifier").contains("code_challenge_method=S256"))
        }
    }

    @Test fun musicChoiceCannotCreateAnIdentityAndCallbacksAreBoundToProvider() = testApplication {
        val dir = Files.createTempDirectory("tp-music-auth")
        val accounts = Accounts(dir.resolve("accounts.json"))
        val providers = loginProviders(mapOf("GOOGLE_CLIENT_ID" to "google", "GOOGLE_CLIENT_SECRET" to "secret",
            "SPOTIFY_CLIENT_ID" to "spotify"))
        var now = 0L
        application { routing { statsFmConnectRoutes(accounts, providers) { now } } }
        val browser = createClient { followRedirects = false }
        try {
            val reply = Json.parseToJsonElement(browser.post("/api/statsfm/connect/start").bodyAsText()).jsonObject
            val state = URI(reply.getValue("authorizationUrl").jsonPrimitive.content).fragment
            suspend fun post(path: String, key: String = state) = browser.post("/api/statsfm/connect/$path") { bearerAuth(key) }
            assertEquals(HttpStatusCode.Unauthorized, post("source?user=someone").status)
            assertEquals(HttpStatusCode.Forbidden, post("authorize/spotify").status)
            assertEquals(HttpStatusCode.NotFound, post("bio/verify").status)
            val url = Json.parseToJsonElement(post("authorize/google").bodyAsText()).jsonObject.getValue("url").jsonPrimitive.content
            val nonce = parseQueryString(URI(url).rawQuery)["state"]!!
            assertEquals(HttpStatusCode.Gone, browser.get("/api/login/discord/callback?state=$nonce").status)
            val cancelled = browser.get("/api/login/google/callback?state=$nonce&error=access_denied")
            assertEquals(HttpStatusCode.SeeOther, cancelled.status)
            val next = cancelled.headers[HttpHeaders.Location]!!.substringAfter('#').substringBefore('!')
            assertNotEquals(state, next)
            assertEquals(HttpStatusCode.Gone, browser.get("/api/login/google/callback?state=$nonce").status)
            assertEquals(HttpStatusCode.Gone, post("options").status)
            assertEquals(HttpStatusCode.Unauthorized, post("source?user=someone", next).status)
            now += 300_001
            assertEquals(HttpStatusCode.Gone, post("options", next).status)
        } finally { Files.deleteIfExists(dir) }
    }

    @Test fun musicSourceAndNicknameNeverIdentifyThePlayer() {
        val dir = Files.createTempDirectory("tp-social-id")
        val file = dir.resolve("accounts.json")
        try {
            val accounts = Accounts(file)
            val google = SocialIdentity("google", "123", "Ola")
            val a = accounts.loginSocial(google, "common", null)
            val b = accounts.loginSocial(SocialIdentity("discord", "123", "Ola"), "common", null)
            assertNotEquals(a.accountId, b.accountId)
            assertEquals(a.accountId, accounts.loginSocial(google.copy(name = "Inny nick"), "Spotify", "refresh").accountId)
            assertNull(accounts.spotifyRefresh(b.token!!))
        } finally { Files.deleteIfExists(file); Files.deleteIfExists(dir) }
    }
}
