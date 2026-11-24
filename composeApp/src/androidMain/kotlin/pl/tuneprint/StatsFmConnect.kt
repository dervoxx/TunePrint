package pl.tuneprint

import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import pl.tuneprint.net.AccountProfile

internal data class ConnectStart(val url: String, val receipt: String)
internal data class ConnectedProfile(val account: AccountProfile, val source: String)
internal class ConnectExpired : IOException()
internal class MissingSpotifyLink : IOException()

internal class StatsFmConnect(private val client: OkHttpClient) {
    private val base = "https://tuneprint.mliczek.com/api/statsfm/connect/"
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun available(): Boolean = withContext(Dispatchers.IO) {
        client.newCall(Request.Builder().url(base + "config").build()).execute().use { response ->
            if (!response.isSuccessful) throw IOException()
            val config = json.parseToJsonElement(response.body?.string().orEmpty()).jsonObject
            config["available"]?.jsonPrimitive?.booleanOrNull == true
        }
    }

    suspend fun start(): ConnectStart = withContext(Dispatchers.IO) {
        client.newCall(Request.Builder().url(base + "start?platform=android").post(ByteArray(0).toRequestBody()).build()).execute().use { response ->
            if (!response.isSuccessful) throw IOException()
            val payload = json.parseToJsonElement(response.body?.string().orEmpty()).jsonObject
            val url = payload["authorizationUrl"]?.jsonPrimitive?.contentOrNull?.toHttpUrlOrNull()
            val receipt = payload["receipt"]?.jsonPrimitive?.contentOrNull
            if (url == null || !url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty() ||
                receipt == null || !connectSecret.matches(receipt)) throw IOException()
            ConnectStart(url.toString(), receipt)
        }
    }

    suspend fun result(receipt: String, claim: String): ConnectedProfile? = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(base + "result").header("Authorization", "Bearer $receipt").header("X-StatsFM-Claim", claim).build()
        client.newCall(request).execute().use { response ->
            if (response.code == 422) throw MissingSpotifyLink()
            if (response.code == 202) return@use null
            if (response.code in listOf(400, 401, 403, 404, 410)) throw ConnectExpired()
            if (!response.isSuccessful) throw IOException()
            val payload = json.parseToJsonElement(response.body?.string().orEmpty()).jsonObject
            val profile = json.decodeFromJsonElement(AccountProfile.serializer(), payload.getValue("account"))
            val source = payload["source"]?.jsonPrimitive?.contentOrNull
            if (profile.token.isNullOrBlank() || source.isNullOrBlank()) throw IOException()
            ConnectedProfile(profile, source)
        }
    }
    suspend fun cancel(receipt: String) = withContext(Dispatchers.IO) {
        client.newCall(Request.Builder().url(base + "result").header("Authorization", "Bearer $receipt").delete().build())
            .execute().close()
    }

}

private val connectSecret = Regex("[A-Za-z0-9_-]{43}")
internal fun statsFmClaim(value: String?): String? {
    val prefix = "https://tuneprint.mliczek.com/api/statsfm/connect/return#statsfm-claim="
    return value?.takeIf { it.startsWith(prefix) }?.removePrefix(prefix)?.takeIf(connectSecret::matches)
}
