package pl.tuneprint.server

import io.ktor.http.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import pl.tuneprint.net.ImportTrack
import pl.tuneprint.net.RankingPeriod
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI

private val handlePattern = Regex("[A-Za-z0-9_.-]{1,100}")
private val spotifyId = Regex("[A-Za-z0-9]{22}")

internal fun statsHandle(input: String): String? {
    val value = input.trim()
    val path = if ("://" in value || value.startsWith("stats.fm/") || value.startsWith("www.stats.fm/")) {
        val uri = runCatching { URI(if ("://" in value) value else "https://$value") }.getOrNull() ?: return null
        if (uri.scheme != "https" || uri.host?.lowercase() !in setOf("stats.fm", "www.stats.fm") ||
            uri.userInfo != null || uri.port != -1) return null
        uri.rawPath.trim('/').removePrefix("users/").removePrefix("user/")
    } else value
    return path.removePrefix("@").takeIf { handlePattern.matches(it) && it !in setOf(".", "..") }
}

@Serializable
internal data class StatsPage(val tracks: List<ImportTrack>, val nextOffset: Int?)

internal fun statsPage(body: String, period: RankingPeriod, offset: Int): StatsPage {
    val rows = requireNotNull(Json.parseToJsonElement(body).jsonObject["items"] as? JsonArray)
    val tracks = rows.mapNotNull { row ->
        val track = row.jsonObject["track"] as? JsonObject ?: return@mapNotNull null
        val id = ((track["externalIds"] as? JsonObject)?.get("spotify") as? JsonArray)
            ?.mapNotNull { it.jsonPrimitive.contentOrNull }?.firstOrNull(spotifyId::matches)
            ?: (track["id"] as? JsonPrimitive)?.longOrNull?.let { "statsfm-$it" } ?: return@mapNotNull null
        val title = (track["name"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
        val artists = (track["artists"] as? JsonArray)?.mapNotNull { (it.jsonObject["name"] as? JsonPrimitive)?.contentOrNull }
            ?: return@mapNotNull null
        if (title.isBlank() || title.length > 200 || title.any(Char::isISOControl) || artists.size !in 1..32 ||
            artists.any { it.isBlank() || it.length > 200 || it.any(Char::isISOControl) }) return@mapNotNull null
        ImportTrack(id, title, artists, setOf(period))
    }
    return StatsPage(tracks, if (rows.size == 50) offset + rows.size else null)
}

internal fun Route.statsFmRoutes(accounts: Accounts) {
    get("/api/statsfm/tracks") {
        val auth = call.request.headers[HttpHeaders.Authorization].orEmpty()
        val profile = auth.takeIf { it.startsWith("Bearer ") }?.removePrefix("Bearer ")?.let(accounts::profile)
        if (profile == null) {
            call.respondText("Zaloguj się do TunePrint.", status = HttpStatusCode.Unauthorized)
            return@get
        }
        val query = call.request.queryParameters
        val user = statsHandle(query["user"].orEmpty())
        val period = RankingPeriod.entries.find { it.name == query["period"] }
        val offset = (query["offset"] ?: "0").toIntOrNull()
        if (user == null || period == null || offset == null || offset !in 0..1000000) {
            call.respondText("Sprawdź profil stats.fm i zakres rankingu.", status = HttpStatusCode.BadRequest)
            return@get
        }
        if (profile.verifiedStatsFmSource != null && profile.verifiedStatsFmSource != user) {
            call.respondText("To konto jest połączone z innym profilem stats.fm.", status = HttpStatusCode.Forbidden)
            return@get
        }
        val uri = URI("https://api.stats.fm/api/v1/users/$user/top/tracks?range=${period.statsRange}&limit=50&offset=$offset")
        try {
            val (code, body) = withContext(Dispatchers.IO) {
                val conn = uri.toURL().openConnection() as HttpURLConnection
                try {
                    conn.connectTimeout = 6000
                    conn.readTimeout = 12000
                    conn.instanceFollowRedirects = false
                    conn.setRequestProperty("User-Agent", "TunePrint/1.0")
                    conn.responseCode to if (conn.responseCode == 200) conn.inputStream.bufferedReader().use { it.readText() } else ""
                } finally { conn.disconnect() }
            }
            when (code) {
                200 -> call.respondText(Json.encodeToString(statsPage(body, period, offset)), ContentType.Application.Json)
                403, 404 -> call.respondText("Profil stats.fm nie istnieje lub ranking jest prywatny.", status = HttpStatusCode.NotFound)
                429 -> call.respondText("Limit stats.fm. Spróbuj ponownie za chwilę.", status = HttpStatusCode.TooManyRequests)
                else -> throw IOException("Upstream status $code")
            }
        } catch (_: IOException) {
            call.respondText("Nie udało się pobrać rankingu ze stats.fm.", status = HttpStatusCode.BadGateway)
        } catch (_: IllegalArgumentException) {
            call.respondText("Nieczytelna odpowiedź stats.fm.", status = HttpStatusCode.BadGateway)
        }
    }
}
