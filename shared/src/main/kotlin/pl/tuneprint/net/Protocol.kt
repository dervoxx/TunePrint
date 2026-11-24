package pl.tuneprint.net

import kotlinx.serialization.Serializable
import java.net.URI

@Serializable
enum class RankingPeriod(val statsRange: String, val label: String) {
    LONG("lifetime", "Długi okres (stats.fm)"),
    MEDIUM("months", "Ostatnie 6 miesięcy"),
    SHORT("weeks", "Ostatni miesiąc"),
}

@Serializable
data class ImportTrack(val id: String, val title: String, val artists: List<String>, val periods: Set<RankingPeriod> = setOf(RankingPeriod.MEDIUM), val recordingKey: String? = null)

fun isApplePreviewUrl(value: String): Boolean {
    val uri = runCatching { URI(value) }.getOrNull() ?: return false
    val host = uri.host?.lowercase() ?: return false
    return uri.scheme.equals("https", true) && uri.rawUserInfo == null && uri.port in setOf(-1, 443) &&
        uri.rawFragment == null && listOf("mzstatic.com", "itunes.apple.com").any { host == it || host.endsWith(".$it") }
}

@Serializable
data class ClientCommand(
    val type: String,
    val name: String? = null,
    val code: String? = null,
    val token: String? = null,
    val mode: String? = null,
    val title: String? = null,
    val artist: String? = null,
    val capacity: Int? = null,
    val roundCount: Int? = null,
    val roundNumber: Int? = null,
    val showOwnerCount: Boolean? = null,
    val ownerIds: List<String>? = null,
    val catalogKeys: List<String>? = null,
    val tracks: List<ImportTrack>? = null,
    val period: RankingPeriod? = null,
    val reportProgress: Boolean = false,
    val accountToken: String? = null,
)

@Serializable
data class GameStats(val games: Int = 0, val wins: Int = 0, val guessed: Int = 0, val rounds: Int = 0)

@Serializable
data class AccountProfile(val name: String, val imageUrl: String?, val stats: GameStats, val token: String? = null,
                         val accountId: String? = null, val verifiedStatsFmSource: String? = null)

@Serializable
data class CatalogProgress(val checked: Int, val total: Int, val found: Int)

@Serializable
data class ServerEvent(
    val type: String,
    val state: RoomState? = null,
    val progress: CatalogProgress? = null,
    val rooms: List<RoomListing> = emptyList(),
    val token: String? = null,
    val playerId: String? = null,
    val message: String? = null,
    val recordingKeys: Map<String, String> = emptyMap(),
    val unavailableIds: List<String> = emptyList(),
    val catalogKeys: List<String>? = null,
)

@Serializable
data class RoomListing(val code: String, val hostName: String, val roundCount: Int)

@Serializable
data class RoomState(
    val code: String,
    val hostId: String,
    val players: List<NetPlayer>,
    val capacity: Int,
    val roundCount: Int,
    val maxRounds: Int,
    val showOwnerCount: Boolean,
    val mode: String,
    val phase: String,
    val roundNumber: Int,
    val remainingMs: Long,
    val audioKey: String?,
    val ownerCountHint: Int?,
    val answeredIds: List<String>,
    val readyIds: List<String>,
    val ranking: List<NetRank>,
    val result: NetResult?,
    val period: RankingPeriod = RankingPeriod.MEDIUM,
    val roundDurationMs: Long,
    val basePoints: Int,
    val speedBonus: Int,
    val startBlocker: String? = null,
    val canStart: Boolean = false,
    val previewUrl: String? = null,
)

@Serializable
data class NetPlayer(val id: String, val name: String)

@Serializable
data class NetRank(val playerId: String, val points: Int, val correctAnswers: Int, val place: Int = 0)

@Serializable
data class NetResult(
    val ownerIds: List<String>,
    val title: String,
    val artist: String,
    val answers: List<NetAnswer>,
)

@Serializable
data class NetAnswer(
    val playerId: String,
    val ownerIds: List<String>,
    val text: String?,
    val elapsedMs: Long?,
    val correct: Boolean,
    val accuracy: Double,
    val points: Int,
)
