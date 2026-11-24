package pl.tuneprint.server

import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class WebClientTest {
    @Test fun servesTheBrowserClientAndItsStatsFmImporter() = testApplication {
        application { gameServer() }
        val browser = createClient { followRedirects = false }
        assertTrue(Regex("""src="/app\.js\?v=[0-9a-f]{16}"""").containsMatchIn(browser.get("/").bodyAsText()))
        assertEquals(HttpStatusCode.OK, browser.get("/statsfm.js").status)
        assertTrue("/api/statsfm/tracks" in browser.get("/statsfm.js").bodyAsText())
    }
}
