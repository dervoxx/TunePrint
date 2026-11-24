package pl.tuneprint.server

import com.sun.net.httpserver.HttpServer
import io.ktor.client.request.*
import io.ktor.client.statement.bodyAsText
import io.ktor.http.*
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.*
import java.net.InetSocketAddress
import java.net.URI
import java.net.URLDecoder
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Base64
import kotlin.test.*

class StatsFmConnectTest {
    @Test fun configRequiresTrustedHttpsEndpoints() {
        val valid = mapOf("STATSFM_OAUTH_AUTHORIZE_URL" to "https://partner.test/auth",
            "STATSFM_OAUTH_TOKEN_URL" to "https://partner.test/token", "STATSFM_OAUTH_USERINFO_URL" to "https://partner.test/me",
            "STATSFM_OAUTH_CLIENT_ID" to "test")
        assertNotNull(StatsFmOAuth.configured(valid))
        for (bad in listOf("http://partner.test/token", "https://user@partner.test/token", "https://partner.test/token#bad"))
            assertNull(StatsFmOAuth.configured(valid + ("STATSFM_OAUTH_TOKEN_URL" to bad)))
        assertNull(StatsFmOAuth.configured(emptyMap()))
    }

    @Test fun codeExchangeRequiresProviderIdentityReceiptAndBrowserClaim() = testApplication {
        val mock = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        var challenge = ""
        var upstreamId: String? = "481"
        var spotify = """{"platformUserId":"test-player","disabled":false}"""
        var tokenCalls = 0
        mock.createContext("/token") { req ->
            val form = parseQuery(req.requestBody.bufferedReader().use { it.readText() })
            val verifier = form["code_verifier"].orEmpty()
            val valid = form["code"] == "one-use" && form["redirect_uri"] == statsCallback &&
                form["client_id"] == "example" && form["grant_type"] == "authorization_code" && verifier.length == 43 &&
                Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray())) == challenge
            tokenCalls++
            val reply = """{"access_token":"provider-token","token_type":"Bearer"}""".toByteArray()
            req.sendResponseHeaders(if (valid) 200 else 400, reply.size.toLong())
            req.responseBody.use { it.write(reply) }
        }
        mock.createContext("/me") { req ->
            val reply = """{"item":{"id":${upstreamId ?: "null"},"displayName":"Marta","spotifyAuth":$spotify,"appleMusicAuth":{"active":true}}}""".toByteArray()
            req.sendResponseHeaders(if (req.requestHeaders.getFirst("Authorization") == "Bearer provider-token") 200 else 401,
                reply.size.toLong())
            req.responseBody.use { it.write(reply) }
        }
        mock.start()
        val base = URI("http://127.0.0.1:${mock.address.port}/")
        val file = Files.createTempDirectory("tp-statsfm-oauth").resolve("accounts.json")
        val accounts = Accounts(file)
        var now = 1000L
        application { routing { statsFmConnectRoutes(accounts, StatsFmOAuth(base.resolve("auth"), base.resolve("token"), base.resolve("me"), "example")) { now } } }
        val browser = createClient { followRedirects = false }
        try {
            suspend fun start(platform: String = "web"): Pair<String, String> {
                val response = browser.post("/api/statsfm/connect/start?platform=$platform")
                val data = Json.parseToJsonElement(response.bodyAsText()).jsonObject
                val args = parseQuery(URI(data.getValue("authorizationUrl").jsonPrimitive.content).rawQuery)
                challenge = args.getValue("code_challenge")
                assertEquals("S256", args["code_challenge_method"])
                assertEquals(statsCallback, args["redirect_uri"])
                return data.getValue("receipt").jsonPrimitive.content to args.getValue("state")
            }
            suspend fun poll(receipt: String, claim: String? = null) = browser.get("/api/statsfm/connect/result") {
                bearerAuth(receipt)
                claim?.let { header("X-StatsFM-Claim", it) }
            }
            suspend fun callback(state: String) = browser.get("/api/statsfm/connect/callback?state=$state&code=one-use")
            val (receipt, state) = start()
            assertEquals(HttpStatusCode.Accepted, poll(receipt).status)
            assertEquals(HttpStatusCode.Gone, callback("Z".repeat(43)).status)
            val redirect = callback(state)
            assertEquals(HttpStatusCode.SeeOther, redirect.status)
            val link = redirect.headers[HttpHeaders.Location]!!
            assertTrue(link.startsWith("https://tuneprint.mliczek.com/#statsfm-claim="))
            assertEquals("no-referrer", redirect.headers["Referrer-Policy"])
            val claim = link.substringAfter('=')
            assertNotEquals(receipt, claim)
            assertEquals(HttpStatusCode.Gone, callback(state).status)
            assertEquals(HttpStatusCode.Accepted, poll(receipt).status)
            assertEquals(HttpStatusCode.Accepted, poll(receipt, "W".repeat(43)).status)
            val result = Json.parseToJsonElement(poll(receipt, claim).bodyAsText()).jsonObject
            assertEquals("481", result["source"]?.jsonPrimitive?.content)
            val session = result.getValue("account").jsonObject.getValue("token").jsonPrimitive.content
            assertEquals("481", Accounts(file).profile(session)?.verifiedStatsFmSource)
            assertTrue(accounts.identify(session)!!.startsWith("statsfm-"))
            assertEquals(HttpStatusCode.Gone, poll(receipt, claim).status)
            val (second, androidState) = start("android")
            val androidLink = callback(androidState).headers[HttpHeaders.Location]!!
            assertTrue(androidLink.contains("/api/statsfm/connect/return#statsfm-claim="))
            assertEquals(HttpStatusCode.NoContent, browser.delete("/api/statsfm/connect/result") { bearerAuth(second) }.status)
            assertEquals(HttpStatusCode.Gone, poll(second, androidLink.substringAfter('=')).status)
            val (denied, deniedState) = start()
            val denial = browser.get("/api/statsfm/connect/callback?state=$deniedState&error=access_denied")
            assertEquals(HttpStatusCode.Forbidden, poll(denied, denial.headers[HttpHeaders.Location]!!.substringAfter('=')).status)
            val (expired, expiredState) = start()
            now += 300_001
            assertEquals(HttpStatusCode.Gone, callback(expiredState).status)
            assertEquals(HttpStatusCode.Gone, poll(expired).status)
            upstreamId = null
            val (malformed, invalidState) = start()
            val failure = callback(invalidState)
            assertEquals(HttpStatusCode.SeeOther, failure.status)
            assertEquals(HttpStatusCode.BadGateway, poll(malformed, failure.headers[HttpHeaders.Location]!!.substringAfter('=')).status)
            assertEquals(3, tokenCalls)
            for (unlinked in listOf("null", "{}", """{"platformUserId":" "}""",
                """{"platformUserId":"test-player","disabled":true}""", """{"platformUserId":"test-player","revoked":true}""")) {
                upstreamId = "481"
                spotify = unlinked
                val (unsupported, newState) = start()
                val destination = callback(newState).headers[HttpHeaders.Location]!!
                assertEquals(HttpStatusCode.UnprocessableEntity, poll(unsupported, destination.substringAfter('=')).status)
                assertNull(accounts.verifiedAccountId(session))
                assertNotNull(accounts.profile(session))
            }
            assertFalse(Files.readString(file).contains("provider-token"))
        } finally {
            mock.stop(0)
            Files.deleteIfExists(file)
            Files.deleteIfExists(file.parent)
        }
    }

    private fun parseQuery(query: String) = query.split('&').associate {
        it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), Charsets.UTF_8)
    }
}
