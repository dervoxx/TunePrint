package pl.tuneprint.server

import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class WebClientTest {
    @Test fun servesTheBrowserClientAndRoutesSpotifyBackToItsPlatform() = testApplication {
        application { gameServer() }
        val browser = createClient { followRedirects = false }
        assertTrue(Regex("""src="/app\.js\?v=[0-9a-f]{16}"""").containsMatchIn(browser.get("/").bodyAsText()))
        assertEquals(HttpStatusCode.OK, browser.get("/spotify.js").status)
        val web = browser.get("/spotify/callback?state=web-test&code=sample")
        assertEquals(HttpStatusCode.Found, web.status)
        assertEquals("/#state=web-test&code=sample", web.headers[HttpHeaders.Location])
        assertTrue(browser.get("/spotify/callback?state=android&code=sample").bodyAsText().contains("package=pl.tuneprint"))
    }
}
