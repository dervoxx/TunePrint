package pl.tuneprint

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.AtomicFile
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import pl.tuneprint.net.AccountProfile

internal class AccountLoginException(message: String) : IOException(message)

internal class PlayerAccount(directory: File, private val client: OkHttpClient, private val scope: CoroutineScope) {
    private val file = AtomicFile(File(directory, "tuneprint-account.json"))
    private val json = Json { ignoreUnknownKeys = true }
    var profile by mutableStateOf(runCatching {
        json.decodeFromString(AccountProfile.serializer(), file.readFully().decodeToString())
    }.getOrNull())
        private set
    var loading by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)
        private set
    val canRetry get() = profile?.token != null

    suspend fun authenticate(name: String, password: String, register: Boolean): AccountProfile = withContext(Dispatchers.IO) {
        val credentials = buildJsonObject { put("name", name.trim()); put("password", password) }.toString()
        val path = if (register) "register" else "signin"
        val request = Request.Builder().url("https://tuneprint.mliczek.com/api/account/$path")
            .post(credentials.toRequestBody("application/json".toMediaType())).build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw AccountLoginException(when (response.code) {
                400 -> "Nazwa powinna mieć 3–32 znaki, a hasło 8–128 znaków."
                401 -> "Nieprawidłowa nazwa konta lub hasło."
                409 -> "Ta nazwa konta jest już zajęta."
                429 -> "Zbyt wiele prób. Spróbuj ponownie później."
                else -> "Nie udało się połączyć z kontem TunePrint."
            })
            json.decodeFromString(AccountProfile.serializer(), response.body?.string().orEmpty()).also {
                if (it.token.isNullOrBlank()) throw AccountLoginException("Brak sesji konta TunePrint.")
            }
        }
    }

    private suspend fun fetch(token: String): AccountProfile = withContext(Dispatchers.IO) {
        val request = Request.Builder().header("Authorization", "Bearer $token")
            .url("https://tuneprint.mliczek.com/api/account").build()
        client.newCall(request).execute().use { response ->
            if (response.code == 401) throw ExpiredAccount()
            if (!response.isSuccessful) throw IOException()
            json.decodeFromString(AccountProfile.serializer(), response.body?.string().orEmpty())
        }
    }

    fun clear() {
        file.delete()
        profile = null
        message = null
    }

    fun store(account: AccountProfile) {
        val out = file.startWrite()
        try {
            out.write(json.encodeToString(AccountProfile.serializer(), account).encodeToByteArray())
            file.finishWrite(out)
        } catch (error: IOException) {
            file.failWrite(out)
            throw error
        }
        profile = account
        message = null
    }

    fun refresh() {
        val token = profile?.token ?: return
        if (loading) return
        loading = true
        scope.launch {
            try {
                val updated = fetch(token)
                if (profile?.token == token) store(updated.copy(token = token))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: ExpiredAccount) {
                if (profile?.token == token) {
                    profile = null
                    file.delete()
                    message = "Sesja konta wygasła. Zaloguj się ponownie do TunePrint."
                }
            } catch (_: IOException) {
                if (profile?.token == token) message = "Nie udało się połączyć z kontem. Spróbuj ponownie."
            } finally {
                loading = false
            }
        }
    }

    suspend fun avatar(url: String): Bitmap? = withContext(Dispatchers.IO) {
        if (url.toHttpUrlOrNull()?.isHttps != true) return@withContext null
        try {
            client.newCall(Request.Builder().url(url).build()).execute().use { response ->
                val source = response.body?.source() ?: return@use null
                if (!response.isSuccessful || source.request(2_097_153)) return@use null
                val bytes = source.readByteArray()
                val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                options.inSampleSize = (maxOf(options.outWidth, options.outHeight) / 160).coerceAtLeast(1)
                options.inJustDecodeBounds = false
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            }
        } catch (_: IOException) { null }
    }

    private class ExpiredAccount : IOException()
}
