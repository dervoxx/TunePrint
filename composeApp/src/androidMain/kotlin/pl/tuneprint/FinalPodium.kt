package pl.tuneprint

import android.animation.ValueAnimator
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import pl.tuneprint.net.NetPlayer
import pl.tuneprint.net.NetResult
import pl.tuneprint.ui.PodiumPlaces
import pl.tuneprint.ui.Ink
import pl.tuneprint.ui.UiPlayer

@Composable
internal fun FinalPodium(players: List<UiPlayer>, last: NetResult?, roster: List<NetPlayer>,
                        host: Boolean, replay: () -> Unit, leave: () -> Unit) {
    val animate = Build.VERSION.SDK_INT < 26 || ValueAnimator.areAnimatorsEnabled()
    Column(Modifier.fillMaxSize().background(Ink.Ground)
        .safeDrawingPadding().verticalScroll(rememberScrollState()).padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text("Podium", style = MaterialTheme.typography.displayMedium, color = Color.White)
        PodiumPlaces(players, animate)
        players.filter { (it.place ?: 0) > 3 }.forEach { player ->
            Text("${player.place}. ${player.name} · ${player.score} pkt", color = Color.White)
        }
        last?.let {
            Text("Ostatni utwór\n${it.title} · ${it.artist}\n${roster.filter { p -> p.id in it.ownerIds }.joinToString { p -> p.name }}",
                textAlign = TextAlign.Center, color = Color.White)
        }
        if (host) Button(onClick = replay, colors = ButtonDefaults.buttonColors(containerColor = Ink.Violet, contentColor = Color.White)) { Text("Zagraj ponownie") }
        OutlinedButton(onClick = leave) { Text("Opuść pokój") }
    }
}
