package pl.tuneprint

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlin.math.roundToInt
import pl.tuneprint.net.RankingPeriod
import pl.tuneprint.net.ClientCommand
import pl.tuneprint.net.RoomState
import pl.tuneprint.ui.*

private val spotifyTrackId = Regex("[a-zA-Z0-9]{22}")
private val modes = mapOf("OWNERS" to "Właściciele", "TITLE" to "Tytuł", "ARTIST" to "Wykonawca")

@Composable
fun OnlineScreens(game: OnlineGame) {
    val room = game.state
    var confirmLeave by rememberSaveable { mutableStateOf(false) }
    BackHandler(enabled = room != null || game.playerId != null || game.browsing || (game.busy && !game.preparing)) {
        if (room != null || game.playerId != null) confirmLeave = true else game.leave()
    }
    TunePrintTheme {
        Surface(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize()) {
                when {
                    room != null -> OnlineRoom(room, game) { confirmLeave = true }
                    game.playerId != null -> TextButton(onClick = { confirmLeave = true }) { Text("Opuść pokój") }
                    game.importing || game.preparing || game.choosingSource || game.account.profile?.token == null || game.catalog.isEmpty() -> ImportGate(game)
                    game.browsing -> JoinRoomScreen(game.code, game::changeCode, { game.enterRoom(true) }, game::leave,
                        rooms = game.rooms.map { UiRoom(it.code, it.hostName, it.roundCount) },
                        onSelectRoom = { if (!game.busy) { game.changeCode(it); game.enterRoom(true) } },
                        error = game.message, onRefresh = game::browse, canJoin = !game.busy && game.selectedTrackCount > 0)
                    else -> HomeScreen(game.name, game::changeName, { game.enterRoom(false) }, game::browse,
                        heading = "Gra ze znajomymi", canEnter = !game.busy && game.selectedTrackCount > 0,
                        settings = { OnlineSettings(game) },
                        extraActions = {
                            game.importMessage?.let {
                                Text(it)
                                TextButton(onClick = game::importTopTracks) { Text("Ponów import") }
                            }
                            AccountButton(game)
                        })
                }
                val status = game.message?.takeUnless { game.browsing && !game.busy } ?: game.audioError
                if (status != null || (game.busy && !game.preparing)) {
                    Surface(Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(horizontal = 12.dp, vertical = 4.dp)
                        .widthIn(max = 480.dp).semantics { liveRegion = LiveRegionMode.Polite },
                        shape = RoundedCornerShape(14.dp), color = Ink.Raised, shadowElevation = 6.dp) {
                        Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (status == null) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                            Text(status ?: "Łączenie…", modifier = Modifier.weight(1f, fill = false))
                            if (game.audioError != null) TextButton(onClick = game::retryAudio) { Text("Ponów audio") }
                        }
                    }
                }
            }
        }
        if (confirmLeave) AlertDialog(onDismissRequest = { confirmLeave = false },
            title = { Text("Opuścić pokój?") },
            confirmButton = { TextButton(onClick = { confirmLeave = false; game.leave() }) { Text("Opuść") } },
            dismissButton = { TextButton(onClick = { confirmLeave = false }) { Text("Zostań") } })
    }
}

@Composable
private fun ImportGate(game: OnlineGame) {
    val signedIn = game.account.profile?.token != null
    var accountName by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var register by rememberSaveable { mutableStateOf(false) }
    var handle by rememberSaveable(game.account.profile?.accountId, game.source) { mutableStateOf(game.source) }
    LaunchedEffect(signedIn) { if (signedIn) password = "" }
    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Text("TunePrint", style = MaterialTheme.typography.headlineLarge)
        when {
            !signedIn -> {
                Text(if (register) "Utwórz konto TunePrint" else "Zaloguj się do TunePrint", style = MaterialTheme.typography.titleLarge)
                OutlinedTextField(value = accountName, onValueChange = { accountName = it }, singleLine = true,
                    label = { Text("Nazwa konta") }, enabled = !game.signingIn, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = password, onValueChange = { password = it }, singleLine = true,
                    label = { Text("Hasło TunePrint") }, visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), enabled = !game.signingIn, modifier = Modifier.fillMaxWidth())
                if (register) Text("Nazwa: 3–32 litery, cyfry lub . _ -. Hasło: 8–128 znaków.", color = Ink.Muted)
                Button(onClick = { game.authenticate(accountName, password, register) },
                    enabled = !game.signingIn && accountName.isNotBlank() && password.isNotEmpty()) {
                    Text(if (game.signingIn) "Łączenie…" else if (register) "Utwórz konto" else "Zaloguj się")
                }
                TextButton(enabled = !game.signingIn, onClick = { register = !register }) {
                    Text(if (register) "Mam już konto" else "Załóż konto TunePrint")
                }
            }
            game.preparing || game.importing -> {
                Text(if (game.preparing) "Apple Music · ${game.importPeriod.label}" else "Pobieranie rankingu ze stats.fm")
                if (game.preparing) {
                    val progress = game.progress
                    LinearProgressIndicator(progress = { progress.checked.toFloat() / progress.total.coerceAtLeast(1) },
                        modifier = Modifier.fillMaxWidth())
                    Text("Sprawdzone w tej partii: ${progress.checked} z ${progress.total}\nFragmenty z tego okresu: ${progress.found}/50",
                        modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
                } else LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Text("Możesz przełączyć aplikację.", color = Ink.Muted)
                TextButton(onClick = game::cancelImport) { Text("Anuluj import") }
            }
            else -> {
                Text("Twoje rankingi ze stats.fm", style = MaterialTheme.typography.titleLarge)
                OutlinedTextField(value = handle, onValueChange = { handle = it }, singleLine = true,
                    label = { Text("Publiczny profil stats.fm") }, placeholder = { Text("Nazwa lub link do profilu") },
                    modifier = Modifier.fillMaxWidth())
                Button(onClick = { game.importTracks(handle) }, enabled = handle.isNotBlank()) { Text("Pobierz utwory") }
                if (game.catalog.isNotEmpty()) TextButton(onClick = { game.chooseSource(false) }) { Text("Wróć") }
                AccountButton(game)
            }
        }
        game.importMessage?.let { Text(it, textAlign = TextAlign.Center, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
    }
}

@Composable
private fun OnlineSettings(game: OnlineGame) {
    var showCatalog by rememberSaveable { mutableStateOf(false) }
    var filter by rememberSaveable { mutableStateOf<RankingPeriod?>(null) }
    val context = LocalContext.current
    OutlinedButton(onClick = { showCatalog = true }, enabled = !game.busy, modifier = Modifier.fillMaxWidth()) {
        Text("Twoje utwory do gry · ${game.selectedTrackCount} z ${game.catalog.size}")
    }
    if (showCatalog) Dialog(onDismissRequest = { showCatalog = false },
        properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.padding(12.dp).widthIn(max = 560.dp).fillMaxWidth().heightIn(max = 700.dp).fillMaxHeight(.94f),
            shape = RoundedCornerShape(24.dp), color = Ink.Surface) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("stats.fm", style = MaterialTheme.typography.titleMedium)
                    Text("Wybrane: ${game.selectedTrackCount} z ${game.catalog.size}", color = Ink.Muted,
                        style = MaterialTheme.typography.labelLarge)
                }
                Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (period in RankingPeriod.entries) {
                        val active = filter == period
                        val interactions = remember { MutableInteractionSource() }
                        Box(Modifier.weight(1f).actionSurface(interactions, RoundedCornerShape(12.dp),
                            if (active) Ink.Violet.copy(alpha = .65f) else Ink.Raised, if (active) Ink.Highlight else Ink.ControlOutline)
                            .toggleable(active, role = Role.Button, interactionSource = interactions, indication = LocalIndication.current, onValueChange = { checked -> filter = if (checked) period else null })
                            .heightIn(min = 48.dp).padding(horizontal = 4.dp), contentAlignment = Alignment.Center) {
                            Text(period.catalogLabel(), textAlign = TextAlign.Center, style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
                val visibleTracks = remember(game.topTracks, filter) { game.topTracks.filter { filter == null || filter in it.periods } }
                val listState = rememberLazyListState()
                LaunchedEffect(filter) { listState.scrollToItem(0) }
                LazyColumn(Modifier.fillMaxWidth().weight(1f).clipToBounds(), state = listState,
                    contentPadding = PaddingValues(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (visibleTracks.isEmpty()) item { Text("Brak utworów w tym okresie.") }
                    items(visibleTracks, key = { it.id }) { track ->
                        val selected = game.trackSelected(track.recordingKey ?: track.id)
                        SelectionTile(selected, enabled = !game.busy, onToggle = { game.setTrackSelected(track.recordingKey ?: track.id, it) },
                            padding = PaddingValues(start = 14.dp, end = 16.dp, top = 12.dp, bottom = 2.dp)) {
                            Column {
                                Text(track.title, style = MaterialTheme.typography.titleMedium)
                                Text(track.artists.joinToString(", "), color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
                                Text(track.periods.joinToString(" · ") { it.catalogLabel() },
                                    color = Ink.Muted, style = MaterialTheme.typography.labelSmall)
                                if (spotifyTrackId.matches(track.id)) TextButton(onClick = {
                                    val link = android.net.Uri.parse("https://open.spotify.com/track").buildUpon()
                                        .appendPath(track.id).build()
                                    try {
                                        context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, link))
                                    } catch (_: android.content.ActivityNotFoundException) {
                                        android.widget.Toast.makeText(context, "Brak aplikacji do otwarcia linku.",
                                            android.widget.Toast.LENGTH_SHORT).show()
                                    }
                                }, contentPadding = PaddingValues(horizontal = 10.dp),
                                    colors = ButtonDefaults.textButtonColors(contentColor = Ink.Green,
                                        containerColor = Ink.Green.copy(alpha = .09f)),
                                    modifier = Modifier.semantics { contentDescription = "Otwórz w Spotify: ${track.title}" }) {
                                    Text("Otwórz w Spotify")
                                    Spacer(Modifier.width(4.dp))
                                    TablerIcon(Tabler.ExternalLink, modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                    }
                }
                TextButton(onClick = { showCatalog = false }, modifier = Modifier.align(Alignment.End)) { Text("Gotowe", color = Ink.Highlight) }
            }
        }
    }
}

private fun RankingPeriod.catalogLabel() = when (this) {
    RankingPeriod.LONG -> "All-time"
    RankingPeriod.MEDIUM -> "6 miesięcy"
    RankingPeriod.SHORT -> "Miesiąc"
}

@Composable
private fun AccountAvatar(image: android.graphics.Bitmap?, name: String?, size: Dp) {
    Box(Modifier.size(size).clip(CircleShape).background(MaterialTheme.colorScheme.secondaryContainer),
        contentAlignment = Alignment.Center) {
        if (image != null) Image(image.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else if (!name.isNullOrBlank()) Text(avatarInitial(name.trim()), color = MaterialTheme.colorScheme.onSecondaryContainer)
        else TablerIcon(Tabler.User, modifier = Modifier.size(size * .6f), tint = MaterialTheme.colorScheme.onSecondaryContainer)
    }
}

@Composable
private fun AccountButton(game: OnlineGame) {
    val account = game.account
    var open by rememberSaveable { mutableStateOf(false) }
    val profile = account.profile
    val image = produceState<android.graphics.Bitmap?>(null, profile?.imageUrl) {
        value = null
        profile?.imageUrl?.let { value = account.avatar(it) }
    }.value
    OutlinedButton(onClick = { open = true; account.refresh() },
        enabled = !game.busy, modifier = Modifier.fillMaxWidth()) {
        AccountAvatar(image, profile?.name, 28.dp)
        Spacer(Modifier.width(8.dp))
        Text("Moje konto")
    }
    if (open) AlertDialog(onDismissRequest = { open = false },
        title = { Text("Moje konto") },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (profile != null) {
                    Row(verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        AccountAvatar(image, profile.name, 52.dp)
                        Text(profile.name, style = MaterialTheme.typography.titleLarge)
                    }
                    HorizontalDivider()
                    val stats = profile.stats
                    val accuracy = if (stats.rounds == 0) "—" else "${(100.0 * stats.guessed / stats.rounds).roundToInt()}%"
                    listOf("Rozegrane gry" to stats.games.toString(), "Wygrane gry" to stats.wins.toString(),
                        "Odgadnięte utwory" to stats.guessed.toString(), "Rozegrane rundy" to stats.rounds.toString(),
                        "Skuteczność" to accuracy).forEach { (label, value) ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(label, Modifier.weight(1f))
                            Text(value, style = MaterialTheme.typography.titleMedium)
                        }
                    }
                }
                if (account.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                account.message?.let {
                    Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    if (account.canRetry) TextButton(onClick = { account.refresh() }, enabled = !account.loading) { Text("Odśwież") }
                }
                if (profile != null) {
                    game.source.takeIf { it.isNotBlank() }?.let { Text("Profil stats.fm: $it", color = Ink.Muted) }
                    OutlinedButton(onClick = { open = false; game.chooseSource(true) }, modifier = Modifier.fillMaxWidth()) {
                        Text("Wybierz profil stats.fm")
                    }
                }
                OutlinedButton(onClick = { open = false; game.switchAccount() }, modifier = Modifier.fillMaxWidth()) {
                    Text("Wyloguj z TunePrint")
                }
            }
        },
        confirmButton = { TextButton(onClick = { open = false }) { Text("Zamknij") } })
}

@Composable
private fun SettingsChoice(label: String, chosen: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val background by animateColorAsState(if (chosen) Ink.Highlight.copy(alpha = .16f) else Ink.Raised,
        tween(140), label = "choice background")
    val outline by animateColorAsState(if (chosen) Ink.Highlight else Ink.ControlOutline, tween(140), label = "choice border")
    val shape = RoundedCornerShape(14.dp)
    val interactions = remember { MutableInteractionSource() }
    Row(Modifier.fillMaxWidth().actionSurface(interactions, shape, background, outline, enabled)
        .selectable(chosen, enabled = enabled, role = Role.RadioButton, interactionSource = interactions,
            indication = LocalIndication.current, onClick = onClick)
        .heightIn(min = 48.dp).padding(horizontal = 14.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
            if (chosen) Box(Modifier.size(22.dp).background(Ink.Highlight, CircleShape), contentAlignment = Alignment.Center) {
                TablerIcon(Tabler.Check, modifier = Modifier.size(16.dp), tint = Ink.Ground)
            }
        }
    }
}

@Composable
private fun OnlineRoom(room: RoomState, game: OnlineGame, onLeave: () -> Unit) {
    val players = remember(room.players, room.ranking, room.result, room.answeredIds, room.readyIds, room.mode) {
        room.toUiPlayers()
    }
    val host = room.hostId == game.playerId
    val context = LocalContext.current
    val seconds = ((game.remaining + 999) / 1000).toInt()
    when (room.phase) {
        "LOBBY" -> LobbyScreen(players, { game.command(ClientCommand("start")) }, room.code, onLeave,
            isHost = host && game.sessionConnected, roundCount = room.roundCount, maxRounds = room.maxRounds,
            onRoundCountChange = { game.command(ClientCommand("configure", roundCount = it)) },
            capacity = room.capacity, onCapacityChange = { game.command(ClientCommand("configure", capacity = it)) },
            showOwnerCount = room.showOwnerCount,
            onShowOwnerCountChange = { game.command(ClientCommand("configure", showOwnerCount = it)) },
            canStart = game.sessionConnected && host && room.canStart,
            startLabel = when {
                !game.sessionConnected -> "Łączenie…"
                !host -> "Czekamy na gospodarza"
                !room.canStart -> room.startBlocker.orEmpty()
                else -> "Rozpocznij grę"
            },
            roundDurationMs = room.roundDurationMs, modeLabel = "${modes[room.mode]} · ${room.period.label}", ownerHintsAvailable = room.mode == "OWNERS",
            onShare = {
                val share = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(android.content.Intent.EXTRA_TEXT, "Dołącz do mojego pokoju w TunePrint. Kod: ${room.code}")
                context.startActivity(android.content.Intent.createChooser(share, "Udostępnij kod pokoju"))
            },
            modeControl = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Okres słuchania", modifier = Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                    Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        RankingPeriod.entries.forEach { period ->
                            SettingsChoice(period.label, period == room.period, enabled = host && game.sessionConnected) {
                                game.command(ClientCommand("configure", period = period))
                            }
                        }
                    }
                    Text("Tryb gry", modifier = Modifier.padding(top = 8.dp).semantics { heading() },
                        style = MaterialTheme.typography.titleMedium)
                    Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        modes.forEach { (mode, label) ->
                            SettingsChoice(label, mode == room.mode, enabled = host && game.sessionConnected) {
                                game.command(ClientCommand("configure", mode = mode))
                            }
                        }
                    }
                }
            })
        "COUNTDOWN" -> CountdownScreen(room.roundNumber, room.roundCount, seconds, onLeave)
        "ROUND" -> RoundScreen(room.roundNumber, room.roundCount, game.remaining,
            (room.basePoints + room.speedBonus * (game.remaining.toDouble() / room.roundDurationMs).coerceIn(0.0, 1.0)).roundToInt(), players, game.owners,
            game.playerId in room.answeredIds, game::editOwners, { game.sendAnswer("answer") },
            roundDurationMs = room.roundDurationMs, audioLevels = game.audioLevels, volume = game.volume, onVolumeChange = game::changeVolume,
            onVolumeChangeFinished = game::saveVolume, onLeave = onLeave,
            acceptingAnswers = game.sessionConnected && game.remaining > 0,
            ownerCountHint = room.ownerCountHint, textAnswer = game.answerText.takeUnless { room.mode == "OWNERS" },
            onTextChange = game::editText, question = when (room.mode) {
                "TITLE" -> "Jaki to tytuł?"
                "ARTIST" -> "Kto wykonuje ten utwór?"
                else -> "Czyj to utwór?"
            })
        "FINISHED" -> FinalPodium(players, room.result, room.players, host && game.sessionConnected,
            { game.command(ClientCommand("replay")) }, onLeave)
        "RESULTS" -> room.result?.let { result ->
            ResultsScreen(room.roundNumber, room.roundCount, result.title, result.artist,
                room.players.filter { it.id in result.ownerIds }.map { it.name }, players, seconds,
                game.playerId in room.readyIds, { game.command(ClientCommand("ready", roundNumber = room.roundNumber)) },
                onReplay = { game.command(ClientCommand("replay")) }, isFinal = room.phase == "FINISHED",
                canReplay = host && game.sessionConnected, onLeave = onLeave)
        }
    }
}

private fun RoomState.toUiPlayers(): List<UiPlayer> {
    val answers = result?.answers.orEmpty().associateBy { it.playerId }
    val ranks = ranking.associateBy { it.playerId }
    val owners = result?.ownerIds.orEmpty()
    val roster = if (result == null) players else players.sortedBy { ranking.indexOf(ranks[it.id]) }
    return roster.map { player ->
        val answer = answers[player.id]
        val selected = answer?.ownerIds.orEmpty()
        UiPlayer(player.id, player.name, place = ranks[player.id]?.place, score = ranks[player.id]?.points ?: 0,
            answered = player.id in answeredIds, ready = player.id in readyIds, roundPoints = answer?.points ?: 0,
            outcome = when {
                answer == null -> UiOutcome.NONE
                answer.elapsedMs == null -> UiOutcome.TIMEOUT
                answer.correct -> UiOutcome.CORRECT
                answer.accuracy > 0 -> UiOutcome.PARTIAL
                else -> UiOutcome.WRONG
            },
            answerName = answer?.text ?: players.filter { it.id in selected }.joinToString(", ") { it.name },
            hitCount = selected.count { it in owners }, totalOwners = owners.size,
            wrongSelections = selected.count { it !in owners }, textAnswerMode = mode != "OWNERS")
    }
}
