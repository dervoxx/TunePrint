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
}
