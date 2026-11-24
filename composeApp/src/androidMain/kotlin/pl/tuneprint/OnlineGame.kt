package pl.tuneprint

import android.app.Application
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.edit
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import pl.tuneprint.audio.RoundAudioPlayer
import kotlinx.coroutines.CompletableDeferred
import pl.tuneprint.net.RankingPeriod
import pl.tuneprint.net.CatalogProgress
import pl.tuneprint.net.ImportTrack
import pl.tuneprint.net.ClientCommand
import pl.tuneprint.net.RoomListing
import pl.tuneprint.net.RoomState
import pl.tuneprint.net.ServerEvent

internal val gameServerRequest = Request.Builder().url("wss://tuneprint.mliczek.com/game").build()

/** Socket callbacks, room changes and playback are serialized on the main thread. */
class OnlineGame(application: Application, private val saved: SavedStateHandle) : AndroidViewModel(application) {
    private val profile = application.getSharedPreferences("player", Application.MODE_PRIVATE)
    internal var topTracks by mutableStateOf<List<ImportTrack>>(emptyList())
        private set
    var catalog by mutableStateOf(emptySet<String>())
        private set
    private var excludedTracks by mutableStateOf(saved.get<ArrayList<String>>("excludedTracks")?.toSet().orEmpty())
    val selectedTrackCount get() = catalog.count { it !in excludedTracks }
    fun trackSelected(id: String) = id !in excludedTracks
    fun setTrackSelected(id: String, selected: Boolean) {
        if (id !in catalog || busy || state != null) return
        excludedTracks = if (selected) excludedTracks - id else excludedTracks + id
        saved["excludedTracks"] = ArrayList(excludedTracks)
    }

    var progress by mutableStateOf(pl.tuneprint.net.CatalogProgress(0, 0, 0))
        private set
    var preparing by mutableStateOf(false)
        private set
    var importPeriod by mutableStateOf(RankingPeriod.LONG)
        private set
    private var pageReply: CompletableDeferred<ServerEvent>? = null
    private var previouslyFound = 0
    private var importCacheSource: String? = null
    private val cachedPages = mutableMapOf<String, kotlinx.serialization.json.JsonObject>()
    private val resolvedTracks = mutableMapOf<String, String?>()
    private var startedImport = false
    var importing by mutableStateOf(false)
        private set
    var importMessage by mutableStateOf<String?>(null)
        private set
    private var importJob: Job? = null
    var code by mutableStateOf(saved.get<String>("code") ?: "")
        private set
    var browsing by mutableStateOf(false)
        private set
    var rooms by mutableStateOf(emptyList<RoomListing>())
        private set
    var state by mutableStateOf<RoomState?>(null)
        private set
    var playerId by mutableStateOf(saved.get<String>("streamPlayerId"))
        private set
    var busy by mutableStateOf(false)
        private set
    var sessionConnected by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)
        private set
    var audioError by mutableStateOf<String?>(null)
        private set
    var remaining by mutableLongStateOf(0L)
        private set
    var owners by mutableStateOf(saved.get<ArrayList<String>>("owners")?.toSet() ?: emptySet())
        private set
    var answerText by mutableStateOf(saved.get<String>("answerText") ?: "")
        private set

    private var token: String? = saved["streamToken"]
    private val handler = Handler(Looper.getMainLooper())
    private val client = OkHttpClient.Builder()
        .dns(TunePrintDns())
        .pingInterval(5, TimeUnit.SECONDS)
        .build()
    private val json = Json { ignoreUnknownKeys = true }
    internal val account = PlayerAccount(application.noBackupFilesDir, client, viewModelScope)
    private val nameKey get() = "name." + account.profile?.accountId.orEmpty()
    var name by mutableStateOf(saved.get<String>(nameKey) ?: profile.getString(nameKey, null)
        ?: account.profile?.name?.take(20).orEmpty())
        private set
    private var socket: WebSocket? = null
    private var opened = false
    private var awaitingResume = false
    private var foreground = false
    private var retryDelay = 1000L
    private val reconnect = Runnable { connectForSession() }
    private var deadline = 0L
    var volume by mutableStateOf(profile.getFloat("roundVolume", 1f).coerceIn(0f, 1f))
        private set
    var audioLevels by mutableStateOf(emptyList<Float>())
        private set
    private val audio = RoundAudioPlayer(client, checkNotNull(application.getSystemService(android.media.AudioManager::class.java))).apply { setGain(volume) }
    private var preparedKey: String? = null
    private var playingKey: String? = null
    private val tick = object : Runnable {
        override fun run() {
            remaining = remainingNow()
            updatePlayback()
            if (foreground && sessionConnected && state?.phase in timedPhases) handler.postDelayed(this, 100)
        }
    }

    fun changeName(value: String) {
        name = value.take(20)
        saved[nameKey] = name
    }

    private val sourceKey get() = "statsfm." + (account.profile?.accountId ?: account.profile?.name.orEmpty())
    var source by mutableStateOf(account.profile?.verifiedStatsFmSource ?: profile.getString(sourceKey, "").orEmpty())
        private set
    var signingIn by mutableStateOf(false)
        private set

    private val connectApi = StatsFmConnect(client)
    private data class PendingConnect(val expires: Long, val receipt: String, val claim: String? = null)
    private val receiptFile = android.util.AtomicFile(java.io.File(application.noBackupFilesDir, "statsfm-connect"))
    private var pendingReceipt by mutableStateOf(runCatching {
        receiptFile.readFully().decodeToString().split('\n', limit = 3).let { lines ->
            PendingConnect(lines[0].toLong(), lines[1], lines.getOrNull(2)?.takeIf { it.isNotBlank() }).takeIf { it.receipt.isNotBlank() }
        }
    }.getOrNull())
    private var connectJob: Job? = null
    private var configJob: Job? = null
    var connectAvailable by mutableStateOf<Boolean?>(null)
        private set
    val awaitingConnect get() = pendingReceipt != null
    private fun storeLogin(profileData: pl.tuneprint.net.AccountProfile) {
        clearCatalog()
        account.store(profileData)
        changeName(profile.getString(nameKey, null) ?: profileData.name)
        source = profileData.verifiedStatsFmSource ?: profile.getString(sourceKey, "").orEmpty()
    }

    fun startVerifiedConnect(openBrowser: (String) -> Unit) {
        if (connectAvailable != true || awaitingConnect || signingIn || importing || preparing || busy || state != null) return
        signingIn = true
        importMessage = null
        viewModelScope.launch {
            try {
                val start = connectApi.start()
                val deadline = System.currentTimeMillis() + 5 * 60_000L
                savePending(PendingConnect(deadline, start.receipt))
                openBrowser(start.url)
                pollConnect()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                cancelVerifiedConnect()
                importMessage = "Nie udało się otworzyć logowania. Spróbuj ponownie."
            } finally { signingIn = false }
        }
    }

    private fun savePending(pending: PendingConnect) {
        val out = receiptFile.startWrite()
        try {
            out.write("${pending.expires}\n${pending.receipt}\n${pending.claim.orEmpty()}".encodeToByteArray())
            receiptFile.finishWrite(out)
        } catch (error: java.io.IOException) {
            receiptFile.failWrite(out)
            throw error
        }
        pendingReceipt = pending
    }

    fun receiveConnectReturn(link: String?) {
        val pending = pendingReceipt ?: return
        val claim = statsFmClaim(link) ?: return
        if (claim == pending.claim) return
        try {
            savePending(pending.copy(claim = claim))
            connectJob?.cancel()
            connectJob = null
            pollConnect()
        } catch (_: java.io.IOException) {
            cancelVerifiedConnect()
            importMessage = "Nie udało się zapisać logowania. Połącz się ponownie."
        }
    }

    fun cancelVerifiedConnect() {
        connectJob?.cancel()
        connectJob = null
        val receipt = pendingReceipt?.receipt
        receiptFile.delete()
        pendingReceipt = null
        if (receipt != null) viewModelScope.launch {
            try { connectApi.cancel(receipt) } catch (_: java.io.IOException) { }
        }
    }

    private fun pollConnect() {
        val pending = pendingReceipt ?: return
        if (!foreground || connectJob?.isActive == true) return
        connectJob = viewModelScope.launch {
            var delayMs = 1500L
            while (foreground && pending == pendingReceipt && System.currentTimeMillis() < pending.expires) {
                try {
                    val verified = pending.claim?.let { connectApi.result(pending.receipt, it) }
                    if (verified != null && pending == pendingReceipt) {
                        val verifiedSource = verified.source
                        storeLogin(verified.account.copy(verifiedStatsFmSource = verifiedSource))
                        source = verifiedSource
                        profile.edit(commit = true) { putString(sourceKey, source) }
                        receiptFile.delete()
                        pendingReceipt = null
                        if (source.isNotEmpty()) importTopTracks()
                        return@launch
                    }
                    delayMs = 1500L
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: MissingSpotifyLink) {
                    receiptFile.delete()
                    pendingReceipt = null
                    importMessage = "Połącz Spotify w stats.fm i spróbuj ponownie."
                    return@launch
                }
                catch (_: ConnectExpired) { break }
                catch (_: Exception) { delayMs = (delayMs * 2).coerceAtMost(8000) }
                kotlinx.coroutines.delay(delayMs)
            }
            if (pending == pendingReceipt && foreground) {
                receiptFile.delete()
                pendingReceipt = null
                importMessage = "Logowanie wygasło lub zostało anulowane. Spróbuj ponownie."
            }
        }
    }

    private fun clearCatalog() {
        topTracks = emptyList()
        catalog = emptySet()
        excludedTracks = emptySet()
        saved.remove<ArrayList<String>>("excludedTracks")
        resolvedTracks.clear()
        cachedPages.clear()
        importCacheSource = null
        startedImport = false
    }

    fun switchAccount() {
        if (importing || preparing || busy || state != null || signingIn) return
        clearCatalog()
        account.clear()
        source = ""
        name = ""
        message = null
        importMessage = null
    }

    fun importTopTracks() = importTracks(source)

    private fun importTracks(handle: String) {
        val target = account.profile?.verifiedStatsFmSource ?: handle.trim()
        val credential = account.profile?.token ?: return
        if (target.isEmpty() || importing || preparing || busy || state != null) return
        if (importCacheSource != target) {
            resolvedTracks.clear()
            cachedPages.clear()
            importCacheSource = target
        }
        startedImport = true
        message = null
        importing = true
        importMessage = null
        importJob = viewModelScope.launch {
            try {
                val imported = StatsFmTopTracks(client).importTracks(target, credential, ::matchPage, { importMessage = it }, cachedPages)
                if (imported.isEmpty()) throw MusicImportException("W rankingach stats.fm nie znaleziono nagrań z fragmentem w Apple Music.")
                if (account.profile?.token != credential) return@launch
                if (target != source) {
                    excludedTracks = emptySet()
                    saved.remove<ArrayList<String>>("excludedTracks")
                }
                source = target
                profile.edit { putString(sourceKey, target) }
                if (importMessage == null) {
                    resolvedTracks.clear()
                    cachedPages.clear()
                }
                topTracks = imported
                catalog = imported.map { it.recordingKey ?: it.id }.toSet()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: java.io.IOException) {
                importMessage = if (error is MusicImportException) error.message else "Nie udało się pobrać rankingu stats.fm. Sprawdź połączenie."
            } catch (_: Exception) {
                importMessage = "Import nie powiódł się. Sprawdź połączenie i spróbuj ponownie."
            } finally {
                preparing = false
                busy = false
                importing = false
            }
        }
    }

    fun cancelImport() {
        if (preparing) closeSocket()
        importJob?.cancel()
    }

    private suspend fun matchPage(period: RankingPeriod, found: Int, tracks: List<ImportTrack>): Map<String, String> {
        importing = false
        preparing = true
        importPeriod = period
        previouslyFound = found
        progress = CatalogProgress(0, tracks.size, found)
        var pending = tracks.filterNot { it.id in resolvedTracks }
        val matched = tracks.mapNotNull { track -> resolvedTracks[track.id]?.let { track.id to it } }.toMap().toMutableMap()
        if (pending.isEmpty()) return matched
        for (attempt in 1..3) {
            val reply = CompletableDeferred<ServerEvent>()
            pageReply = reply
            try {
                requestEntry(ClientCommand("import", tracks = pending, reportProgress = true))
                val event = kotlinx.coroutines.withTimeoutOrNull(180_000) { reply.await() }
                    ?: throw java.io.IOException("Upłynął czas oczekiwania na serwer.")
                matched.putAll(event.recordingKeys)
                for (track in pending) {
                    if (track.id !in event.unavailableIds) resolvedTracks[track.id] = event.recordingKeys[track.id]
                }
                if (event.unavailableIds.isEmpty()) return matched
                pending = pending.filter { it.id in event.unavailableIds }
                if (attempt == 3) {
                    importMessage = "Import częściowy. Ponów import, aby uzupełnić rankingi."
                    return matched
                }
                kotlinx.coroutines.delay(attempt * 1000L)
            } catch (error: java.io.IOException) {
                if (attempt == 3) {
                    if (matched.isEmpty()) throw error
                    importMessage = "Import częściowy. Ponów import, aby uzupełnić rankingi."
                    return matched
                }
                closeSocket()
                kotlinx.coroutines.delay(attempt * 1000L)
            } finally {
                pageReply = null
            }
        }
        error("Import interrupted")
    }

    fun changeCode(value: String) {
        code = value
        saved["code"] = code
    }

    val canEnterRoom get() = !account.profile?.token.isNullOrBlank() && !account.profile?.verifiedStatsFmSource.isNullOrBlank() &&
        !busy && !awaitingConnect && !signingIn && selectedTrackCount > 0

    fun browse() {
        if (!canEnterRoom) return
        browsing = true
        requestEntry(ClientCommand("list"))
    }

    fun enterRoom(join: Boolean) {
        if (!canEnterRoom || name.isBlank()) return
        requestEntry(ClientCommand(if (join) "join" else "create", name = name.trim(),
            code = if (join) code else null,
            tracks = topTracks.filter { trackSelected(it.recordingKey ?: it.id) }, accountToken = account.profile?.token))
    }

    private fun requestEntry(command: ClientCommand) {
        message = null
        busy = true
        if (opened) send(command) else connect(command)
    }

    private fun connectForSession() {
        val credential = token ?: return
        if (!foreground || socket != null) return
        busy = true
        message = "Wznawianie połączenia…"
        awaitingResume = true
        connect(ClientCommand("resume", code = code, token = credential))
    }

    private fun connect(initial: ClientCommand) {
        closeSocket()
        socket = client.newWebSocket(gameServerRequest, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) = onCurrent(webSocket) {
                opened = true
                send(initial)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val receivedAt = SystemClock.elapsedRealtime()
                onCurrent(webSocket) {
                    try {
                        receive(json.decodeFromString(ServerEvent.serializer(), text), receivedAt)
                    } catch (_: SerializationException) {
                        disconnected("Nieprawidłowa odpowiedź serwera.")
                    }
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) = onCurrent(webSocket) {
                disconnected("Serwer zakończył połączenie.")
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = onCurrent(webSocket) {
                disconnected("Brak połączenia z serwerem. Sprawdź połączenie z internetem.")
            }
        })
    }

    private fun onCurrent(source: WebSocket, action: () -> Unit) {
        handler.post { if (socket === source) action() }
    }

    fun command(command: ClientCommand) {
        if (foreground && sessionConnected) {
            message = null
            send(command)
        }
    }

    private fun send(command: ClientCommand) {
        if (socket?.send(json.encodeToString(ClientCommand.serializer(), command)) != true) {
            disconnected("Nie udało się wysłać polecenia.")
        }
    }

    private fun receive(event: ServerEvent, receivedAt: Long) {
        when (event.type) {
            "catalogProgress" -> if (preparing) event.progress?.let { progress = it.copy(found = previouslyFound) }
            "catalog" -> {
                busy = false
                pageReply?.complete(event)
            }
            "rooms" -> {
                rooms = event.rooms
                if (browsing) busy = false
            }
            "state" -> {
                val room = event.state ?: return
                event.token?.let {
                    token = it
                    saved["streamToken"] = it
                    profile.edit {
                        putString(nameKey, name)
                        remove("catalog")
                        remove("endpoint")
                    }
                }
                event.playerId?.let {
                    playerId = it
                    saved["streamPlayerId"] = it
                }
                changeCode(room.code)
                val resuming = awaitingResume
                busy = false
                browsing = false
                awaitingResume = false
                retryDelay = 1000L
                sessionConnected = true
                val draftRound = "${room.code}:${room.roundNumber}"
                val sameRound = draftRound == saved.get<String>("draftRound")
                if (!sameRound || (room.phase != "ROUND" && state?.phase != room.phase)) {
                    clearDraft()
                    saved["draftRound"] = draftRound
                }
                if (resuming || state?.phase != room.phase) message = null
                if (room.roundNumber != state?.roundNumber || room.audioKey != state?.audioKey ||
                    room.phase !in setOf("COUNTDOWN", "ROUND")) stopAudio()
                state = room
                deadline = receivedAt + room.remainingMs
                restartClock()
                if (resuming && sameRound && canAnswer()) sendAnswer("draft")
            }
            "error" -> {
                if (awaitingResume) resetRoom()
                busy = false
                showRequestError(event.message ?: "Serwer odrzucił polecenie.")
            }
            "left" -> resetRoom()
        }
    }

    private fun disconnected(reason: String) {
        closeSocket()
        sessionConnected = false
        busy = false
        showRequestError(reason)
        stopAudio()
        handler.removeCallbacks(tick)
        if (token != null && foreground) {
            handler.postDelayed(reconnect, retryDelay)
            retryDelay = (retryDelay * 2).coerceAtMost(8000L)
        }
    }

    private fun showRequestError(reason: String) {
        if (preparing) {
            pageReply?.completeExceptionally(MusicImportException(reason))
        } else message = reason
    }

    private fun closeSocket() {
        handler.removeCallbacks(reconnect)
        val old = socket
        socket = null
        opened = false
        old?.cancel()
    }

    fun leave() {
        // Queue leave before the close frame so the server sees an explicit departure.
        if (opened && (sessionConnected || busy)) {
            val old = socket
            old?.send(json.encodeToString(ClientCommand.serializer(), ClientCommand("leave")))
            old?.close(1000, null)
            socket = null
        }
        resetRoom()
    }

    private fun resetRoom() {
        closeSocket()
        stopAudio()
        handler.removeCallbacks(tick)
        saved.remove<String>("streamToken")
        saved.remove<String>("streamPlayerId")
        saved.remove<String>("draftRound")
        token = null
        playerId = null
        state = null
        sessionConnected = false
        awaitingResume = false
        busy = false
        browsing = false
        rooms = emptyList()
        message = null
        changeCode("")
        clearDraft()
        ensureStartup()
    }

    private fun clearDraft() {
        owners = emptySet()
        answerText = ""
        saved.remove<ArrayList<String>>("owners")
        saved.remove<String>("answerText")
    }

    fun editOwners(id: String) {
        if (!canAnswer()) return
        owners = if (id in owners) owners - id else owners + id
        saved["owners"] = ArrayList(owners)
        sendAnswer("draft")
    }

    fun editText(value: String) {
        if (!canAnswer()) return
        answerText = value.take(200)
        saved["answerText"] = answerText
        sendAnswer("draft")
    }

    private fun canAnswer(): Boolean {
        val room = state ?: return false
        return foreground && sessionConnected && room.phase == "ROUND" &&
            playerId !in room.answeredIds && remainingNow() > 0
    }

    fun sendAnswer(type: String) {
        val room = state ?: return
        if (!canAnswer()) return
        send(ClientCommand(type, roundNumber = room.roundNumber,
            ownerIds = owners.toList().takeIf { room.mode == "OWNERS" },
            title = answerText.takeIf { room.mode == "TITLE" },
            artist = answerText.takeIf { room.mode == "ARTIST" }))
    }

    private fun remainingNow() = (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0)

    fun resume() {
        foreground = true
        if (pendingReceipt != null) pollConnect()
        else if (token == null) refreshConnectAvailability()
        ensureStartup()
        restartClock()
    }

    fun refreshConnectAvailability() {
        if (configJob?.isActive == true) return
        configJob = viewModelScope.launch {
            try { connectAvailable = connectApi.available() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { connectAvailable = false }
        }
    }

    private fun ensureStartup() {
        if (!foreground || awaitingConnect) return
        if (token != null) connectForSession()
        else if (!startedImport && account.profile?.token != null && source.isNotBlank()) importTopTracks()
    }

    fun pause() {
        foreground = false
        handler.removeCallbacks(tick)
        handler.removeCallbacks(reconnect)
        stopAudio()
    }

    private fun restartClock() {
        handler.removeCallbacks(tick)
        if (foreground && sessionConnected) tick.run()
    }

    private fun updatePlayback() {
        val room = state
        val key = room?.audioKey
        if (room?.phase == "COUNTDOWN" && key != null && room.previewUrl != null) {
            preparedKey = key
            audio.preload(room.previewUrl!!, room.roundDurationMs)
            return
        }
        if (room?.phase != "ROUND" || key == null || remaining == 0L) {
            stopAudio()
            return
        }
        if (playingKey == key || audioError != null) return
        playingKey = key
        val preview = room.previewUrl
        if (preview == null) {
            audioError = "Serwer nie udostępnił fragmentu dla tej rundy."
            return
        }
        audio.play(preview, onLevels = { audioLevels = it }, onError = { audioError = it },
            roundDurationMs = room.roundDurationMs, elapsedInRoundMs = { room.roundDurationMs - remainingNow() })
    }

    fun changeVolume(value: Float) {
        volume = value.coerceIn(0f, 1f)
        audio.setGain(volume)
    }

    fun saveVolume() {
        profile.edit { putFloat("roundVolume", volume) }
    }

    fun retryAudio() {
        stopAudio()
        restartClock()
    }

    private fun stopAudio() {
        if (playingKey != null || preparedKey != null) audio.stop()
        preparedKey = null
        audioLevels = emptyList()
        playingKey = null
        audioError = null
    }

    override fun onCleared() {
        closeSocket()
        handler.removeCallbacksAndMessages(null)
        audio.release()
        client.dispatcher.executorService.shutdown()
        client.connectionPool.evictAll()
    }

    private companion object {
        val timedPhases = setOf("COUNTDOWN", "ROUND", "RESULTS")
    }
}
