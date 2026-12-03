package pl.tuneprint.server

import io.ktor.http.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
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
    val spotify = loginProviders()["spotify"]
    val spotifyLocks = Array(32) { kotlinx.coroutines.sync.Mutex() }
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
        if (profile.verifiedStatsFmSource != user) {
            call.respondText("To konto jest połączone z innym profilem stats.fm.", status = HttpStatusCode.Forbidden)
            return@get
        }
        val token = auth.removePrefix("Bearer ")
        if (user == "Spotify" && accounts.spotifyRefresh(token) != null) {
            if (spotify == null) {
                call.respondText("Import Spotify jest niedostępny.", status = HttpStatusCode.ServiceUnavailable)
                return@get
            }
            try {
                val page = withContext(Dispatchers.IO) {
                    val lock = spotifyLocks[Math.floorMod(profile.accountId.hashCode(), spotifyLocks.size)]
                    val access = lock.withLock {
                        val refresh = accounts.spotifyRefresh(token) ?: throw IOException()
                        fun enc(s: String) = java.net.URLEncoder.encode(s, Charsets.UTF_8)
                        val body = "grant_type=refresh_token&client_id=" + enc(spotify.clientId) + "&refresh_token=" + enc(refresh) +
                            (spotify.clientSecret?.let { "&client_secret=" + enc(it) } ?: "")
                        val reply = providerRequest(URI(spotify.token), null, body)
                        reply["refresh_token"]?.jsonPrimitive?.contentOrNull?.let { accounts.rotateSpotifyToken(token, refresh, it) }
                        reply["access_token"]?.jsonPrimitive?.contentOrNull ?: throw IOException()
                    }
                    val range = period.name.lowercase() + "_term"
                    val reply = providerRequest(URI("https://api.spotify.com/v1/me/top/tracks?time_range=$range&limit=50&offset=$offset"), "Bearer $access")
                    val tracks = reply.getValue("items").jsonArray.mapNotNull {
                        val track = it.jsonObject
                        val id = track["id"]?.jsonPrimitive?.contentOrNull?.takeIf(spotifyId::matches) ?: return@mapNotNull null
                        val artists = track.getValue("artists").jsonArray.map { a -> a.jsonObject.getValue("name").jsonPrimitive.content }
                        ImportTrack(id, track.getValue("name").jsonPrimitive.content, artists, setOf(period))
                    }
                    StatsPage(tracks, if (reply["next"]?.jsonPrimitive?.contentOrNull != null) offset + 50 else null)
                }
                call.respondText(Json.encodeToString(page), ContentType.Application.Json)
            } catch (_: IOException) {
                call.respondText("Spotify odmówiło dostępu. Wybierz profil stats.fm lub połącz Spotify ponownie.", status = HttpStatusCode.BadGateway)
            }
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
