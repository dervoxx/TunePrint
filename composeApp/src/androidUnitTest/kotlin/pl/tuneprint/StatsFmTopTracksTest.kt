package pl.tuneprint

import java.io.IOException
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import pl.tuneprint.net.RankingPeriod
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class StatsFmTopTracksTest {
    @Test fun fillsEachPeriodFromLaterPagesAndMergesRecordingsAcrossPeriods() = runBlocking {
        val requests = mutableListOf<String>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            assertEquals("Bearer session", req.header("Authorization"))
            assertEquals("tuneprint.mliczek.com", req.url.host)
            assertEquals("/api/statsfm/tracks", req.url.encodedPath)
            assertEquals("https://stats.fm/fixture", req.url.queryParameter("user"))
            val period = req.url.queryParameter("period")
            val offset = req.url.queryParameter("offset")!!.toInt()
            requests += "$period/$offset"
            val ids = if (offset == 0) 1..50 else 51..55
            val items = ids.joinToString { """{"id":"statsfm-$it","title":"Track $it","artists":["Artist"]}""" }
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"tracks":[$items],"nextOffset":${if (offset == 0) 50 else 55}}""".toResponseBody()).build()
        }.build()
        val tracks = StatsFmTopTracks(client).importTracks("https://stats.fm/fixture", "session", { _, _, page ->
            page.filterNot { it.id == "statsfm-2" }.associate { it.id to (if (it.id == "statsfm-3") "statsfm-1" else it.id) }
        }, { error(it) }, mutableMapOf())
        assertEquals(RankingPeriod.entries.flatMap { listOf("${it.name}/0", "${it.name}/50") }, requests)
        assertEquals(listOf(1) + (4..52), tracks.map { it.id.removePrefix("statsfm-").toInt() })
        assertTrue(tracks.all { it.periods == RankingPeriod.entries.toSet() })
    }

    @Test fun failedPrivateProfileIsReportedWithoutFetchingOtherPeriods() {
        var requests = 0
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            requests++
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(403).message("Forbidden")
                .body("{}".toResponseBody()).build()
        }.build()
        assertFailsWith<IOException> { runBlocking {
            StatsFmTopTracks(client).importTracks("fixture", "session", { _, _, _ -> emptyMap() }, {}, mutableMapOf())
        } }
        assertEquals(1, requests)
    }

    @Test fun verifiedConnectRequiresExactReturnLinkAndBothDeviceSecrets() = runBlocking {
        val receipt = "r".repeat(43)
        val claim = "c".repeat(43)
        val path = "https://tuneprint.mliczek.com/api/statsfm/connect/return"
        assertEquals(claim, statsFmClaim("$path#statsfm-claim=$claim"))
        for (invalid in listOf("$path?token=x", "$path/", path.replace("https:", "http:"), path.replace(".com", ".com.example"))) {
            assertEquals(null, statsFmClaim("$invalid#statsfm-claim=$claim"))
        }
        assertEquals(null, statsFmClaim("$path#statsfm-claim=invalid"))
        var polls = 0
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            var code = 200
            val body = when (req.url.encodedPath.substringAfterLast('/')) {
                "config" -> """{"available":true}"""
                "start" -> {
                    assertEquals("POST", req.method)
                    assertEquals("android", req.url.queryParameter("platform"))
                    """{"receipt":"$receipt","authorizationUrl":"https://example.org/auth"}"""
                }
                else -> {
                    assertEquals("Bearer $receipt", req.header("Authorization"))
                    assertEquals(claim, req.header("X-StatsFM-Claim"))
                    if (++polls == 1) { code = 202; "" } else
                        """{"account":{"name":"QA","imageUrl":null,"stats":{},"token":"session","verifiedStatsFmSource":"42"},"source":"42"}"""
                }
            }
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(code).message("Test").body(body.toResponseBody()).build()
        }.build()
        val api = StatsFmConnect(client)
        assertTrue(api.available())
        val start = api.start()
        assertEquals(null, api.result(start.receipt, claim))
        val result = requireNotNull(api.result(start.receipt, claim))
        assertEquals(result.account.verifiedStatsFmSource, result.source)
    }
}
