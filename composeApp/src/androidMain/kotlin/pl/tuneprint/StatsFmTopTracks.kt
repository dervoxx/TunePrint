package pl.tuneprint

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import pl.tuneprint.net.ImportTrack
import pl.tuneprint.net.RankingPeriod

internal open class MusicImportException(message: String) : IOException(message)

internal class StatsFmTopTracks(client: OkHttpClient) {
    private val http = client.newBuilder().readTimeout(25, TimeUnit.SECONDS).callTimeout(45, TimeUnit.SECONDS).build()
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun importTracks(
        source: String,
        token: String,
        match: suspend (RankingPeriod, Int, List<ImportTrack>) -> Map<String, String>,
        onPartial: (String) -> Unit,
        cachedPages: MutableMap<String, JsonObject>,
    ): List<ImportTrack> {
        val tracks = linkedMapOf<String, ImportTrack>()
        var failure: IOException? = null
        for (period in RankingPeriod.entries) {
            var offset = 0
            val seen = mutableSetOf<String>()
            val matched = mutableSetOf<String>()
            try {
                while (matched.size < 50) {
                    currentCoroutineContext().ensureActive()
                    val key = "${period.name}/$offset"
                    val page = cachedPages[key] ?: fetchPage(source, period, offset, token).also { cachedPages[key] = it }
                    val items = page["tracks"] ?: throw MusicImportException("Brak listy utworów w odpowiedzi stats.fm.")
                    val candidates = json.decodeFromJsonElement(ListSerializer(ImportTrack.serializer()), items)
                        .filter { seen.add(it.id) }
                    if (candidates.isNotEmpty()) {
                        val keys = match(period, matched.size, candidates)
                        for (track in candidates) {
                            val recording = keys[track.id] ?: continue
                            if (!matched.add(recording)) continue
                            val first = tracks[recording]
                            tracks[recording] = (first ?: track).copy(recordingKey = recording, periods = first?.periods.orEmpty() + period)
                            if (matched.size == 50) break
                        }
                    }
                    val next = page["nextOffset"]?.jsonPrimitive?.intOrNull ?: break
                    if (next <= offset) throw MusicImportException("Niepoprawna kolejna strona rankingu stats.fm.")
                    offset = next
                }
            } catch (error: IOException) {
                if (error is StatsFmAccessException) throw error
                failure = error
            }
        }
        failure?.let {
            if (tracks.isEmpty()) throw it
            onPartial("Import częściowy. Ponów import, aby uzupełnić rankingi.")
        }
        return tracks.values.toList()
    }

    private suspend fun fetchPage(source: String, period: RankingPeriod, offset: Int, token: String): JsonObject = withContext(Dispatchers.IO) {
        val url = "https://tuneprint.mliczek.com/api/statsfm/tracks".toHttpUrl().newBuilder()
            .addQueryParameter("user", source).addQueryParameter("period", period.name).addQueryParameter("offset", offset.toString()).build()
        http.newCall(Request.Builder().url(url).header("Authorization", "Bearer $token").build()).execute().use { response ->
            when (response.code) {
                400 -> throw StatsFmAccessException("Podaj nazwę użytkownika lub adres publicznego profilu stats.fm.")
                401 -> throw StatsFmAccessException("Sesja TunePrint wygasła. Zaloguj się ponownie.")
                403, 404 -> throw StatsFmAccessException("Nie znaleziono publicznego rankingu. Sprawdź nazwę profilu i ustawienia prywatności w stats.fm.")
                429 -> throw StatsFmAccessException("Zbyt wiele zapytań do stats.fm. Spróbuj później.")
            }
            if (!response.isSuccessful) throw MusicImportException("Nie udało się pobrać rankingu stats.fm (HTTP ${response.code}).")
            json.parseToJsonElement(response.body?.string().orEmpty()).jsonObject
        }
    }
    private class StatsFmAccessException(message: String) : MusicImportException(message)
}
