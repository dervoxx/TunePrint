package pl.tuneprint.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import org.jetbrains.compose.resources.Font
import pl.tuneprint.resources.Res
import pl.tuneprint.resources.nunito_regular
import pl.tuneprint.resources.nunito_bold
import pl.tuneprint.resources.nunito_black
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import kotlin.math.ceil
import kotlinx.coroutines.delay

// All screens render public game state. Correct answers are supplied only for results.
data class UiPlayer(
    val id: String,
    val name: String,
    val score: Int = 0,
    val answered: Boolean = false,
    val ready: Boolean = false,
    val roundPoints: Int = 0,
    val outcome: UiOutcome = UiOutcome.NONE,
    val answerName: String? = null,
    val hitCount: Int = 0,
    val totalOwners: Int = 0,
    val wrongSelections: Int = 0,
    val textAnswerMode: Boolean = false,
    val place: Int? = null,
)

enum class UiOutcome { NONE, CORRECT, PARTIAL, WRONG, TIMEOUT }

data class UiRoom(val code: String, val hostName: String, val roundCount: Int)

internal object Ink {
    val Ground = Color(0xFF100C18)
    val Surface = Color(0xFF21192E)
    val Raised = Color(0xFF30243F)
    val Violet = Color(0xFF7739E8)
    val Highlight = Color(0xFFB58AFF)
    val Text = Color(0xFFF9F6FF)
    val Muted = Color(0xFFBBB1CA)
    val ControlOutline = Color(0xFF8F829D)
    val Green = Color(0xFF6EE7AE)
    val Red = Color(0xFFFF8E9D)
}

@Composable
fun TunePrintTheme(content: @Composable () -> Unit) {
    val family = FontFamily(
        Font(Res.font.nunito_regular, FontWeight.Normal),
        Font(Res.font.nunito_bold, FontWeight.Bold),
        Font(Res.font.nunito_black, FontWeight.Black),
    )
    val defaults = Typography()
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Ink.Highlight, onPrimary = Ink.Ground,
            primaryContainer = Ink.Raised, onPrimaryContainer = Ink.Text,
            secondary = Ink.Highlight, onSecondary = Ink.Ground,
            secondaryContainer = Ink.Raised, onSecondaryContainer = Ink.Text,
            surfaceContainerHigh = Ink.Surface, surfaceContainerHighest = Ink.Raised,
            background = Ink.Ground, onBackground = Ink.Text,
            surface = Ink.Surface, onSurface = Ink.Text,
            surfaceVariant = Ink.Raised, onSurfaceVariant = Ink.Muted,
            outline = Ink.Muted, outlineVariant = Ink.Muted, error = Ink.Red, onError = Ink.Ground,
        ),
        typography = Typography(
            displayLarge = defaults.displayLarge.copy(fontFamily = family),
            displayMedium = defaults.displayMedium.copy(fontFamily = family),
            displaySmall = defaults.displaySmall.copy(fontFamily = family),
            headlineSmall = defaults.headlineSmall.copy(fontFamily = family),
            titleMedium = defaults.titleMedium.copy(fontFamily = family),
            titleSmall = defaults.titleSmall.copy(fontFamily = family),
            bodySmall = defaults.bodySmall.copy(fontFamily = family),
            labelMedium = defaults.labelMedium.copy(fontFamily = family),
            labelSmall = defaults.labelSmall.copy(fontFamily = family),
            headlineLarge = TextStyle(fontFamily = family, fontWeight = FontWeight.Black, fontSize = 36.sp, lineHeight = 40.sp, letterSpacing = (-1).sp),
            headlineMedium = TextStyle(fontFamily = family, fontWeight = FontWeight.Bold, fontSize = 28.sp, lineHeight = 34.sp),
            titleLarge = TextStyle(fontFamily = family, fontWeight = FontWeight.Bold, fontSize = 22.sp, lineHeight = 28.sp),
            bodyLarge = TextStyle(fontFamily = family, fontSize = 16.sp, lineHeight = 24.sp),
            bodyMedium = TextStyle(fontFamily = family, fontSize = 14.sp, lineHeight = 20.sp),
            labelLarge = TextStyle(fontFamily = family, fontWeight = FontWeight.Bold, fontSize = 16.sp, lineHeight = 22.sp),
        ),
        content = content,
    )
}

@Composable
private fun Screen(
    compact: Boolean = false,
    scrollable: Boolean = true,
    footer: (@Composable ColumnScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(color = Ink.Ground, modifier = Modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding()) {
            val gutter = if (maxWidth > 600.dp) 32.dp else 24.dp
            Column(Modifier.align(Alignment.TopCenter).widthIn(max = 680.dp).fillMaxWidth().fillMaxHeight()) {
                Column(
                    Modifier.weight(1f).fillMaxWidth()
                        .then(if (scrollable) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                        .padding(horizontal = gutter, vertical = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(if (compact) 12.dp else 24.dp),
                    content = content,
                )
                if (footer != null) {
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = gutter)
                            .padding(top = 12.dp, bottom = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        content = footer,
                    )
                }
            }
        }
    }
}

/** The parent phase transition also drives each panel's entrance and exit. */
val LocalScreenTransition = staticCompositionLocalOf<AnimatedVisibilityScope?> { null }

@Composable
private fun Modifier.panelMotion(order: Int = 0): Modifier {
    val scope = LocalScreenTransition.current ?: return this
    return with(scope) {
        this@panelMotion.animateEnterExit(
            enter = fadeIn(tween(240, delayMillis = order * 35)) +
                slideInVertically(tween(260, delayMillis = order * 35)) { it.coerceAtMost(24) / 2 },
            exit = fadeOut(tween(140)) + slideOutVertically(tween(160)) { -it.coerceAtMost(20) / 2 },
        )
    }
}

@Composable
private fun Title(text: String, order: Int = 0) {
    Text(
        text, style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().panelMotion(order).semantics { heading() },
    )
}

@Composable
private fun RoundNumber(round: Int, totalRounds: Int) {
    Text("Runda $round z $totalRounds", color = Ink.Muted, textAlign = TextAlign.Center,
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.fillMaxWidth().panelMotion())
}

@Composable
private fun PrimaryAction(text: String, onClick: () -> Unit, enabled: Boolean = true, reservedLabels: List<String> = emptyList()) {
    Button(
        onClick = onClick, enabled = enabled,
        colors = ButtonDefaults.buttonColors(containerColor = Ink.Violet, contentColor = Color.White),
        modifier = Modifier.fillMaxWidth().heightIn(min = 60.dp).panelMotion(3),
        shape = RoundedCornerShape(16.dp),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
    ) {
        if (reservedLabels.isEmpty()) Text(text, textAlign = TextAlign.Center)
        else StableResultText(text, reservedLabels, LocalContentColor.current,
            LocalTextStyle.current.copy(textAlign = TextAlign.Center))
    }
}

@Composable
private fun HomeBrandHeader(subtitle: String) {
    val barHeights = remember { listOf(14, 36, 54, 30, 44, 20) }
    BoxWithConstraints(Modifier.fillMaxWidth().heightIn(min = 136.dp).clip(RoundedCornerShape(22.dp))) {
        val tile = (maxWidth * .24f).coerceIn(44.dp, 82.dp)
        Canvas(Modifier.matchParentSize()) {
            val side = tile.toPx()
            val center = Offset(size.width - 24.dp.toPx() - side / 2, size.height * .48f)
            drawRect(Brush.radialGradient(
                0f to Color(0xff674899), .46f to Color(0xff473063), .96f to Color(0xff2d203f),
                center = center, radius = size.width * .95f,
            ))
            val spacing = 16.dp.toPx()
            for (ring in 1..(size.maxDimension / spacing).toInt() + 2) {
                val rx = ring * spacing
                val ry = rx * .82f
                drawOval(Color(0x30d7b7ff), center - Offset(rx, ry), Size(2 * rx, 2 * ry),
                    style = Stroke(1.dp.toPx()))
            }
            rotate(-7f, center) {
                val origin = center - Offset(side / 2, side / 2)
                val corner = CornerRadius(side * .32f)
                drawRoundRect(Ink.Ground, origin, Size(side, side), corner)
                drawRoundRect(Ink.Highlight.copy(alpha = .5f), origin, Size(side, side), corner, style = Stroke(1.dp.toPx()))
                val unit = side * 1.1f / 108f
                barHeights.forEachIndexed { i, height ->
                    val bar = Size(6 * unit, height * unit)
                    val x = center.x + (29 + 10 * i - 54) * unit
                    drawRoundRect(Ink.Highlight, Offset(x - bar.width / 2, center.y - bar.height / 2),
                        bar, CornerRadius(bar.width / 2))
                }
            }
        }
        Column(Modifier.align(Alignment.BottomStart).padding(start = 20.dp, end = tile + 36.dp, top = 16.dp, bottom = 16.dp)) {
            Text("TunePrint", style = MaterialTheme.typography.headlineLarge.copy(letterSpacing = (-1.8).sp),
                color = Ink.Text, modifier = Modifier.semantics { heading() })
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = Ink.Text)
        }
    }
}

@Composable
fun HomeScreen(
    nickname: String,
    onNicknameChange: (String) -> Unit,
    onCreate: () -> Unit,
    onJoin: () -> Unit,
    heading: String = "Gra ze znajomymi",
    canEnter: Boolean = true,
    settings: @Composable () -> Unit = {},
    extraActions: @Composable () -> Unit = {},
) {
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    val validNickname = nickname.isNotBlank() && canEnter
    val open: (() -> Unit) -> Unit = { action ->
        if (validNickname) {
            focus.clearFocus()
            keyboard?.hide()
            action()
        }
    }
    Screen(compact = true) {
        HomeBrandHeader(heading)
        OutlinedTextField(
            value = nickname, onValueChange = { onNicknameChange(it.take(20)) },
            label = { Text("Twój nick") }, singleLine = true,
            colors = OutlinedTextFieldDefaults.colors(focusedLabelColor = Ink.Highlight, focusedBorderColor = Ink.Highlight, cursorColor = Ink.Highlight),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { focus.clearFocus(); keyboard?.hide() }),
            modifier = Modifier.fillMaxWidth().panelMotion(1), shape = RoundedCornerShape(16.dp),
        )
        settings()
        PrimaryAction("Utwórz pokój", { open(onCreate) }, validNickname)
        OutlinedButton(
            onClick = { open(onJoin) }, enabled = validNickname,
            colors = ButtonDefaults.outlinedButtonColors(contentColor = Ink.Text),
            modifier = Modifier.fillMaxWidth().heightIn(min = 60.dp).panelMotion(4),
            shape = RoundedCornerShape(16.dp),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
        ) { Text("Dołącz do pokoju", textAlign = TextAlign.Center) }
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { extraActions() }
    }
}

@Composable
fun JoinRoomScreen(
    code: String,
    onCodeChange: (String) -> Unit,
    onJoin: () -> Unit,
    onBack: () -> Unit,
    rooms: List<UiRoom>,
    onSelectRoom: (String) -> Unit,
    error: String?,
    onRefresh: (() -> Unit)? = null,
    canJoin: Boolean = true,
) {
    val validCode = canJoin && code.length == 6 && code.all { it in '0'..'9' }
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    val join = {
        if (validCode) {
            focus.clearFocus()
            keyboard?.hide()
            onJoin()
        }
    }
    Screen(footer = {
        PrimaryAction("Dołącz", join, validCode)
        TextButton(onClick = onBack, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).panelMotion(4)) {
            Text("Wróć", color = Ink.Muted)
        }
    }) {
        Title("Dołącz do pokoju")
        if (onRefresh != null) {
            if (rooms.isEmpty() && canJoin && error == null) Text("Brak otwartych pokoi. Możesz wpisać kod poniżej.", color = Ink.Muted)
            OutlinedButton(onClick = onRefresh, enabled = canJoin) { Text("Odśwież listę") }
        }
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            rooms.forEachIndexed { index, room ->
                OutlinedButton(onClick = {
                    focus.clearFocus()
                    keyboard?.hide()
                    onSelectRoom(room.code)
                }, enabled = canJoin, shape = RoundedCornerShape(16.dp), contentPadding = PaddingValues(20.dp),
                    modifier = Modifier.fillMaxWidth().panelMotion(index + 1)) {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(room.hostName, color = Ink.Text, style = MaterialTheme.typography.titleLarge)
                        Text("${room.code} · ${room.roundCount} ${roundNoun(room.roundCount)}", color = Ink.Muted)
                    }
                }
            }
        }
        OutlinedTextField(
            value = code,
            onValueChange = { onCodeChange(it.filter { character -> character in '0'..'9' }.take(6)) },
            label = { Text("Kod pokoju") },
            colors = OutlinedTextFieldDefaults.colors(focusedLabelColor = Ink.Highlight, focusedBorderColor = Ink.Highlight, cursorColor = Ink.Highlight),
            singleLine = true,
            isError = error != null,
            textStyle = MaterialTheme.typography.titleLarge.copy(textAlign = TextAlign.Center, letterSpacing = 4.sp),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { join() }),
            modifier = Modifier.fillMaxWidth().panelMotion(4),
            shape = RoundedCornerShape(16.dp),
        )
        StableResultText(error ?: " ", listOf("Nie znaleziono pokoju"), Ink.Red,
            MaterialTheme.typography.bodyMedium, Modifier.fillMaxWidth().panelMotion(4))
    }
}

@Composable
fun LobbyScreen(
    players: List<UiPlayer>,
    onStart: () -> Unit,
    roomCode: String,
    onLeave: () -> Unit,
    isHost: Boolean,
    roundCount: Int,
    maxRounds: Int,
    onRoundCountChange: (Int) -> Unit,
    capacity: Int,
    onCapacityChange: (Int) -> Unit,
    showOwnerCount: Boolean,
    onShowOwnerCountChange: (Boolean) -> Unit,
    canStart: Boolean = players.size >= 3,
    startLabel: String = "Zaczynamy",
    modeLabel: String? = null,
    onShare: (() -> Unit)? = null,
    ownerHintsAvailable: Boolean = true,
    roundDurationMs: Long = 15_000,
    modeControl: @Composable () -> Unit = {},
) {
    Screen(footer = {
        PrimaryAction(startLabel, onStart, canStart)
        TextButton(onClick = onLeave, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).panelMotion(4)) {
            Text("Wyjdź", color = Ink.Muted)
        }
    }) {
        Title("Lobby")
        Surface(color = Ink.Surface, shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Kod pokoju", color = Ink.Muted, style = MaterialTheme.typography.bodyMedium)
                Text(roomCode.chunked(3).joinToString(" "), color = Ink.Text, textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.headlineLarge.copy(letterSpacing = 3.sp, fontFeatureSettings = "tnum"))
                if (onShare != null) TextButton(onClick = onShare) { Text("Udostępnij kod", color = Ink.Highlight) }
            }
        }
        val roundLimit = maxRounds.coerceAtLeast(1)
        var settingsOpen by rememberSaveable(roomCode) { mutableStateOf(false) }
        Text(listOfNotNull(modeLabel, "$roundCount ${roundNoun(roundCount)}", "${roundDurationMs / 1000} s").joinToString("  ·  "), color = Ink.Muted,
            textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
        if (isHost) OutlinedButton(onClick = { settingsOpen = true },
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text("Ustawienia gry", color = Ink.Text)
        }
        if (isHost && settingsOpen) {
            Dialog(onDismissRequest = { settingsOpen = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
                Surface(Modifier.padding(12.dp).widthIn(max = 560.dp).fillMaxWidth().heightIn(max = 720.dp).fillMaxHeight(.94f),
                    color = Ink.Surface, shape = RoundedCornerShape(24.dp)) {
                    Column(Modifier.padding(horizontal = 18.dp, vertical = 12.dp)) {
                        Text("Ustawienia gry", modifier = Modifier.padding(vertical = 8.dp).semantics { heading() },
                            style = MaterialTheme.typography.headlineSmall, color = Ink.Text)
                        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            modeControl()
                            SettingsStepper("Liczba rund", roundCount, 1..roundLimit, onRoundCountChange)
                            SettingsStepper("Limit graczy", capacity, maxOf(3, players.size)..8, onCapacityChange)
                            val interactions = remember { MutableInteractionSource() }
                            Row(Modifier.fillMaxWidth().actionSurface(interactions, RoundedCornerShape(14.dp),
                                Ink.Raised, Ink.ControlOutline, enabled = ownerHintsAvailable)
                                .toggleable(value = ownerHintsAvailable && showOwnerCount, enabled = ownerHintsAvailable,
                                    role = Role.Switch, interactionSource = interactions, indication = ripple(color = Ink.Ground),
                                    onValueChange = onShowOwnerCountChange)
                                .heightIn(min = 56.dp).padding(horizontal = 14.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
                                    Text("Pokaż liczbę playlist", color = if (ownerHintsAvailable) Ink.Text else Ink.Muted)
                                    Text("W trybie Właściciele", color = Ink.Muted, style = MaterialTheme.typography.labelSmall)
                                }
                                Switch(checked = ownerHintsAvailable && showOwnerCount, enabled = ownerHintsAvailable, onCheckedChange = null)
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        PrimaryAction("Gotowe", { settingsOpen = false }, true)
                    }
                }
            }
        }
        if (!isHost && ownerHintsAvailable && showOwnerCount) {
            Text("Liczba playlist: widoczna", color = Ink.Muted, textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().panelMotion(2))
        }
        Text("Gracze ${players.size}/$capacity", color = Ink.Muted, textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().panelMotion(2))
        val lobbySlots = List(capacity) { index -> players.getOrNull(index) ?: UiPlayer("waiting-$index", "Czekamy") }
        PlayerGrid(lobbySlots) { player, index ->
            val waiting = index >= players.size
            Surface(color = Ink.Surface, contentColor = if (waiting) Ink.Muted else Ink.Text, shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth().panelMotion(index + 2)) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Avatar(if (waiting) "" else player.name, 36)
                    AnimatedContent(targetState = player.name, modifier = Modifier.weight(1f),
                        transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(120)) },
                        label = "lobby-name-$index") { name ->
                        Text(name, fontWeight = FontWeight.Bold, minLines = 1, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsStepper(label: String, value: Int, range: IntRange, onChange: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Ink.Raised)
        .heightIn(min = 60.dp).padding(start = 14.dp, end = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, modifier = Modifier.weight(1f), color = Ink.Text, style = MaterialTheme.typography.titleSmall)
        OutlinedIconButton(onClick = { onChange(value - 1) }, enabled = value > range.first,
            border = BorderStroke(1.dp, Ink.ControlOutline)) {
            TablerIcon(Tabler.Minus, "Zmniejsz: $label", Modifier.size(19.dp))
        }
        Text(value.toString(), Modifier.widthIn(min = 24.dp), textAlign = TextAlign.Center,
            style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"))
        OutlinedIconButton(onClick = { onChange(value + 1) }, enabled = value < range.last,
            border = BorderStroke(1.dp, Ink.ControlOutline)) {
            TablerIcon(Tabler.Plus, "Zwiększ: $label", Modifier.size(19.dp))
        }
    }
}

private fun roundNoun(count: Int): String = when (count) {
    1 -> "runda"
    in 2..4 -> "rundy"
    else -> "rund"
}

@Composable
fun CountdownScreen(round: Int, totalRounds: Int, count: Int, onLeave: (() -> Unit)? = null) {
    val fontScale = LocalDensity.current.fontScale
    Surface(color = Ink.Ground, modifier = Modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(24.dp)) {
            Column(Modifier.align(Alignment.Center).widthIn(max = 632.dp).fillMaxWidth().fillMaxHeight()) {
                RoundNumber(round, totalRounds)
                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().panelMotion(1), contentAlignment = Alignment.Center) {
                    val numberSize = (maxHeight.value * .55f / fontScale).coerceIn(24f, 144f)
                    AnimatedContent(targetState = count,
                        transitionSpec = { (fadeIn(tween(140)) + scaleIn(tween(180), initialScale = .9f)) togetherWith fadeOut(tween(100)) },
                        label = "countdown") { number ->
                        Text(if (number > 0) "$number" else "Start",
                            fontSize = (if (number > 0) numberSize else numberSize * .65f).sp,
                            lineHeight = (numberSize * 1.1f).sp, fontWeight = FontWeight.Black, color = Ink.Text)
                    }
                }
                LeaveButton(onLeave)
            }
        }
    }
}

@Composable
private fun LeaveButton(onLeave: (() -> Unit)?) {
    if (onLeave != null) TextButton(onClick = onLeave, modifier = Modifier.fillMaxWidth()) { Text("Opuść pokój") }
}

@Composable
fun RoundScreen(
    round: Int, totalRounds: Int, remainingMillis: Long, availablePoints: Int,
    players: List<UiPlayer>, selectedPlayerIds: Set<String>, submitted: Boolean,
    onToggle: (String) -> Unit, onSubmit: () -> Unit,
    audioLevels: List<Float> = emptyList(),
    acceptingAnswers: Boolean = true,
    ownerCountHint: Int? = null,
    question: String = "Czyj to utwór?",
    textAnswer: String? = null,
    onTextChange: (String) -> Unit = {},
    volume: Float = 1f,
    onVolumeChange: ((Float) -> Unit)? = null,
    onVolumeChangeFinished: () -> Unit = {},
    onLeave: (() -> Unit)? = null,
    roundDurationMs: Long = 15_000,
) {
    val seconds = ceil(remainingMillis.coerceAtLeast(0) / 1000.0).toInt()
    Screen(compact = true, footer = {
        PrimaryAction(if (submitted) "Zatwierdzono" else "Zatwierdź", onSubmit,
            (textAnswer?.isNotBlank() ?: selectedPlayerIds.isNotEmpty()) && !submitted && acceptingAnswers,
            reservedLabels = listOf("Zatwierdź", "Zatwierdzono"))
    }) {
        RoundNumber(round, totalRounds)
        Title(question, 1)
        if (ownerCountHint != null) {
            StableResultText("Na $ownerCountHint ${if (ownerCountHint == 1) "playliście" else "playlistach"}",
                listOf("Na 1 playliście", "Na 8 playlistach"), Ink.Muted,
                MaterialTheme.typography.bodyMedium.copy(textAlign = TextAlign.Center),
                Modifier.fillMaxWidth().panelMotion(1))
        }
        Row(Modifier.fillMaxWidth().panelMotion(1), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("$availablePoints pkt", maxLines = 1,
                style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"), color = Ink.Highlight, modifier = Modifier.weight(1f))
            Text("${seconds.toString().padStart(2, '0')} s", fontSize = 24.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.widthIn(min = 72.dp), textAlign = TextAlign.End, maxLines = 1,
                style = TextStyle(fontFeatureSettings = "tnum"), color = if (seconds <= 5) Ink.Red else Ink.Text)
        }
        LinearProgressIndicator(progress = { (remainingMillis / roundDurationMs.toFloat()).coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).panelMotion(1),
            color = if (seconds <= 5) Ink.Red else Ink.Highlight, trackColor = Ink.Raised)
        AudioWaveform(audioLevels, Modifier.fillMaxWidth().height(48.dp).panelMotion(2))
        if (onVolumeChange != null) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Głośność", color = Ink.Muted, style = MaterialTheme.typography.labelLarge)
                Slider(value = volume, onValueChange = onVolumeChange, onValueChangeFinished = onVolumeChangeFinished,
                    modifier = Modifier.weight(1f).semantics { contentDescription = "Głośność fragmentu" })
                Text("${(volume * 100).roundToInt()}%", color = Ink.Muted, textAlign = TextAlign.End,
                    modifier = Modifier.widthIn(min = 40.dp), style = MaterialTheme.typography.labelLarge)
            }
        }
        if (textAnswer != null) {
            val keyboard = LocalSoftwareKeyboardController.current
            val focus = LocalFocusManager.current
            OutlinedTextField(value = textAnswer, onValueChange = onTextChange,
                label = { Text("Twoja odpowiedź") }, singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = {
                    if (textAnswer.isNotBlank() && acceptingAnswers && !submitted) {
                        focus.clearFocus()
                        keyboard?.hide()
                        onSubmit()
                    }
                }),
                enabled = !submitted && acceptingAnswers, modifier = Modifier.fillMaxWidth())
        } else OwnerChoices(players, selectedPlayerIds, onToggle, !submitted && acceptingAnswers)
        Text("Odpowiedzi ${players.count { it.answered }}/${players.size}", color = Ink.Muted,
            textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().panelMotion(4))
        Row(Modifier.fillMaxWidth().panelMotion(4), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            players.forEach { player ->
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    TablerIcon(if (player.answered) Tabler.Check else Tabler.Dots,
                        if (player.answered) "Odpowiedź oddana" else "Oczekuje",
                        modifier = Modifier.size(20.dp), tint = if (player.answered) Ink.Highlight else Ink.Muted)
                    Text(player.name, color = Ink.Muted, style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        LeaveButton(onLeave)
    }
}

@Composable
internal fun SelectionTile(
    selected: Boolean,
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
    padding: PaddingValues = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
    content: @Composable () -> Unit,
) {
    val interactions = remember { MutableInteractionSource() }
    Row(Modifier.fillMaxWidth().actionSurface(interactions, RoundedCornerShape(14.dp),
        if (selected) Ink.Raised else Ink.Ground, if (selected) Ink.ControlOutline else Ink.Muted, enabled)
        .toggleable(selected, enabled = enabled, role = Role.Checkbox, interactionSource = interactions,
            indication = ripple(color = Ink.Highlight), onValueChange = onToggle)
        .heightIn(min = 52.dp).padding(padding),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { content() }
        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
            if (selected) TablerIcon(Tabler.Check, tint = Ink.Highlight)
        }
    }
}

@Composable
private fun OwnerChoices(players: List<UiPlayer>, selectedPlayerIds: Set<String>, onToggle: (String) -> Unit, enabled: Boolean) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        players.forEach { player ->
            val chosen = player.id in selectedPlayerIds
            SelectionTile(chosen, enabled, { onToggle(player.id) }) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Avatar(player.name, size = 30)
                    Text(player.name, color = if (enabled || chosen) Ink.Text else Ink.Muted,
                        style = MaterialTheme.typography.titleMedium)
                }
            }
        }
    }
}

@Composable
fun ResultsScreen(
    round: Int, totalRounds: Int, trackTitle: String, trackArtist: String, ownerNames: List<String>,
    players: List<UiPlayer>, remainingSeconds: Int, isReady: Boolean, onReady: () -> Unit,
    onReplay: () -> Unit, isFinal: Boolean = false,
    canReplay: Boolean = true,
    onLeave: (() -> Unit)? = null,
) {
    val previousScores = remember(round) { players.associate { it.id to (it.score - it.roundPoints) } }
    var revealScores by remember(round) { mutableStateOf(false) }
    LaunchedEffect(round) {
        delay(400)
        revealScores = true
    }
    val easeInOut = CubicBezierEasing(.42f, 0f, .58f, 1f)
    val ranking = if (players.all { it.place != null }) players.sortedBy { it.place }
        else players.sortedByDescending { if (revealScores) it.score else previousScores.getValue(it.id) }
    Screen(scrollable = false, footer = {
        if (isFinal) {
            PrimaryAction(if (canReplay) "Zagraj ponownie" else "Czekamy na gospodarza", onReplay, canReplay)
            if (onLeave != null) TextButton(onClick = onLeave, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text("Opuść pokój", color = Ink.Muted)
            }
        } else {
            Text("Gotowi ${players.count { it.ready }}/${players.size} · ${remainingSeconds.coerceAtLeast(0)} s",
                color = Ink.Muted, textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().panelMotion(3))
            PrimaryAction(if (isReady) "Gotowy" else "Dalej", onReady, !isReady)
        }
    }) {
        LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (!isFinal) item(key = "round") { RoundNumber(round, totalRounds) }
            item(key = "title") { Title(if (isFinal) "Ranking końcowy" else "Wyniki rundy", 1) }
            item(key = "track") {
                Surface(color = Ink.Surface, shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth().panelMotion(1)) {
                    Column(Modifier.fillMaxWidth().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(trackTitle, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
                        if (trackArtist.isNotBlank()) Text(trackArtist, color = Ink.Muted, textAlign = TextAlign.Center)
                        Text("Na liście: ${ownerNames.joinToString(", ")}", color = Ink.Highlight, textAlign = TextAlign.Center)
                    }
                }
            }
            itemsIndexed(ranking, key = { _, player -> player.id }) { index, player ->
                val score by animateIntAsState(
                    targetValue = if (revealScores) player.score else previousScores.getValue(player.id),
                    animationSpec = tween(700, easing = easeInOut), label = "score-${player.id}",
                )
                val targetScore = if (revealScores) player.score else previousScores.getValue(player.id)
                val rank = player.place?.minus(1) ?: ranking.indexOfFirst { (if (revealScores) it.score else previousScores.getValue(it.id)) == targetScore }
                ResultRow(player, rank, showAnswer = true, roster = players, displayedScore = score, showReadyStatus = !isFinal,
                    modifier = Modifier.animateItem(
                        fadeInSpec = null, placementSpec = tween(700, easing = easeInOut), fadeOutSpec = null,
                    ).panelMotion(index + 2))
            }
        }
    }
}

@Composable
private fun ResultRow(player: UiPlayer, rank: Int, showAnswer: Boolean, roster: List<UiPlayer>, modifier: Modifier = Modifier, displayedScore: Int = player.score, showReadyStatus: Boolean = true) {
    val result = when (player.outcome) {
        UiOutcome.CORRECT -> hitSummary(player) to Ink.Green
        UiOutcome.PARTIAL -> hitSummary(player) to Ink.Highlight
        UiOutcome.WRONG -> hitSummary(player) to Ink.Red
        UiOutcome.TIMEOUT -> "Brak odpowiedzi" to Ink.Muted
        UiOutcome.NONE -> "" to Ink.Muted
    }
    Surface(color = if (rank == 0 && !showReadyStatus) Ink.Raised else Ink.Surface,
        shape = RoundedCornerShape(16.dp), modifier = modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("${rank + 1}.", color = Ink.Muted, fontWeight = FontWeight.Bold)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                StableResultText(player.name, roster.map { it.name },
                    Ink.Text, MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Bold, fontSize = 18.sp))
                if (showAnswer) {
                    StableResultText(result.first, roster.map { hitSummary(it) } + "Brak odpowiedzi",
                        result.second, MaterialTheme.typography.bodyMedium)
                    StableResultText(player.answerName ?: " ", roster.mapNotNull { it.answerName }.ifEmpty { listOf(" ") },
                        Ink.Muted, MaterialTheme.typography.bodyMedium)
                    if (showReadyStatus) Text("Gotowy", color = Ink.Highlight, style = MaterialTheme.typography.bodyMedium,
                        modifier = if (player.ready) Modifier else Modifier.alpha(0f).clearAndSetSemantics { })
                }
            }
            Column(Modifier.width(72.dp * LocalDensity.current.fontScale), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("$displayedScore pkt", fontWeight = FontWeight.Bold, style = TextStyle(fontFeatureSettings = "tnum"))
                if (showAnswer) Text("+${player.roundPoints}", color = if (player.roundPoints > 0) Ink.Green else Ink.Muted)
            }
        }
    }
}

private fun hitSummary(player: UiPlayer): String {
    if (player.textAnswerMode) return if (player.outcome == UiOutcome.CORRECT) "Poprawna odpowiedź" else "Błędna odpowiedź"
    val hits = "${player.hitCount}/${player.totalOwners} trafień"
    val errors = when (player.wrongSelections) {
        1 -> "błąd"
        in 2..4 -> "błędy"
        else -> "błędów"
    }
    return if (player.wrongSelections > 0) "$hits · ${player.wrongSelections} $errors" else hits
}

/** Reserve the longest roster/status value, keeping rows stable as readiness changes. */
@Composable
private fun StableResultText(text: String, samples: List<String>, color: Color, style: TextStyle, modifier: Modifier = Modifier) {
    Box(modifier, contentAlignment = Alignment.CenterStart) {
        samples.forEach { sample ->
            Text(sample, style = style, modifier = Modifier.fillMaxWidth().alpha(0f).clearAndSetSemantics { })
        }
        Text(text, color = color, style = style, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
private fun PlayerGrid(players: List<UiPlayer>, tile: @Composable (UiPlayer, Int) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        players.chunked(2).forEachIndexed { row, pair ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                pair.forEachIndexed { column, player -> Box(Modifier.weight(1f)) { tile(player, row * 2 + column) } }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

internal expect fun avatarInitial(name: String): String

@Composable
private fun Avatar(name: String, size: Int = 44) {
    Box(Modifier.size(size.dp).background(Ink.Raised, RoundedCornerShape(16.dp)), contentAlignment = Alignment.Center) {
        if (name.isBlank()) TablerIcon(Tabler.Dots, modifier = Modifier.size((size * .55f).dp), tint = Ink.Muted)
        else Text(avatarInitial(name.trim()), color = Ink.Text, fontWeight = FontWeight.ExtraBold, fontSize = (size * .45f / LocalDensity.current.fontScale).sp)
    }
}

@Composable
internal fun AudioWaveform(levels: List<Float>, modifier: Modifier = Modifier) {
    val barCount = 24
    val scale = androidx.compose.runtime.rememberCoroutineScope().coroutineContext[androidx.compose.ui.MotionDurationScale]
    val heights = if (scale?.scaleFactor == 0f) List(barCount) { 0f } else (0 until barCount).map { index ->
        val target = if (levels.isEmpty()) 0f else levels[(index * levels.size / barCount).coerceAtMost(levels.lastIndex)].coerceIn(0f, 1f)
        val height by animateFloatAsState(targetValue = target, animationSpec = tween(100), label = "audio-bar-$index")
        height
    }
    Canvas(modifier) {
        val slot = size.width / barCount
        val width = slot * .45f
        heights.forEachIndexed { index, level ->
            val barHeight = (size.height * level).coerceAtLeast(3.dp.toPx())
            drawRoundRect(Ink.Highlight,
                Offset(index * slot + (slot - width) / 2f, (size.height - barHeight) / 2f),
                Size(width, barHeight), CornerRadius(width / 2f))
        }
    }
}
