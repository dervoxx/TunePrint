package pl.tuneprint.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

@Composable
internal fun PodiumPlaces(players: List<UiPlayer>, animate: Boolean) {
    val groups = players.groupBy { it.place }
    val places = listOf(2, 1, 3).filter { it in groups }
    val count = places.size
    var revealed by rememberSaveable { mutableIntStateOf(if (animate) 0 else count) }
    LaunchedEffect(count) {
        while (revealed < count) {
            delay(550)
            revealed++
        }
    }
    Row(Modifier.fillMaxWidth().heightIn(min = 210.dp), verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (rank in places) {
            val winners = groups.getValue(rank)
            val metal = when (rank) { 1 -> Color(0xffffd477); 2 -> Color(0xffd2daed); else -> Color(0xffe9aa83) }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                AnimatedVisibility(visible = revealed > places.count { it > rank }, enter = fadeIn() + slideInVertically { it / 2 }) {
                    Text(winners.joinToString("\n") { it.name } + "\n${winners.first().score} pkt", textAlign = TextAlign.Center, color = Color.White,
                        style = MaterialTheme.typography.titleMedium)
                }
                Spacer(Modifier.height(8.dp))
                Box(Modifier.fillMaxWidth().height((152 - 30 * rank).dp)
                    .background(metal, RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp)),
                    contentAlignment = Alignment.Center) {
                    Text(rank.toString(), color = Color(0xff21172d), style = MaterialTheme.typography.displaySmall)
                }
            }
        }
    }
}
