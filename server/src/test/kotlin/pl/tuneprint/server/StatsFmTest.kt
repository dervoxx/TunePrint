package pl.tuneprint.server

import pl.tuneprint.net.RankingPeriod
import kotlin.test.*

class StatsFmTest {
    @Test fun acceptsOnlyHandlesAndProfileLinks() {
        for (value in listOf("@player", "stats.fm/player", "https://www.stats.fm/player/?share=1")) {
            assertEquals("player", statsHandle(value))
        }
        for (value in listOf("https://stats.fm.example/player", "https://user@stats.fm/player", "../player", ".", "a/b", "")) {
            assertNull(statsHandle(value))
        }
    }

    @Test fun pagesByRawRankAndKeepsTracksWithoutSpotifyIds() {
        val row = """{"track":{"id":42,"externalIds":{"spotify":[]},"name":"Song","artists":[{"name":"Band"}]}}"""
        val rows = List(49) { row } + """{"track":null}"""
        val page = statsPage("""{"items":[${rows.joinToString(",")}]}""", RankingPeriod.SHORT, 50)
        assertEquals(100, page.nextOffset)
        assertEquals(49, page.tracks.size)
        assertEquals("statsfm-42", page.tracks.first().id)
        assertEquals(setOf(RankingPeriod.SHORT), page.tracks.first().periods)
        assertNull(statsPage("""{"items":[]}""", RankingPeriod.LONG, 100).nextOffset)
    }
}
