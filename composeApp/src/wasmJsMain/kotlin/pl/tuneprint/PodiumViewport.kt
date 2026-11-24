@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package pl.tuneprint

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.window.ComposeViewport
import org.khronos.webgl.Int32Array
import org.khronos.webgl.get
import org.w3c.dom.HTMLElement
import pl.tuneprint.ui.TunePrintTheme
import pl.tuneprint.ui.PodiumPlaces
import pl.tuneprint.ui.UiPlayer

@JsFun("(publish) => { window.tunePrintPodium = publish; window.dispatchEvent(new Event('tuneprint-podium-ready')); }")
private external fun installPodiumBridge(publish: (JsArray<JsString>, Int32Array, Int32Array, Boolean) -> Unit)

@JsFun("() => window.tunePrintPodiumHost")
private external fun viewportHost(): HTMLElement

@OptIn(ExperimentalComposeUiApi::class)
fun main() {
    val container = viewportHost()
    var winners by mutableStateOf(emptyList<UiPlayer>())
    var animate by mutableStateOf(true)
    ComposeViewport(viewportContainer = container) {
        if (winners.isNotEmpty()) {
            // Skiko clears its alpha-enabled framebuffer to white before composing a frame.
            Box(Modifier.fillMaxSize().drawBehind { drawRect(Color.Transparent, blendMode = BlendMode.Clear) },
                contentAlignment = Alignment.BottomCenter) {
                TunePrintTheme { PodiumPlaces(winners, animate) }
            }
            LaunchedEffect(Unit) {
                withFrameNanos { }
                withFrameNanos { }
                container.classList.add("rendered")
            }
        }
    }
    installPodiumBridge { names, points, places, motion ->
        animate = motion
        winners = List(minOf(names.length, places.length, points.length)) { i ->
            UiPlayer(id = i.toString(), name = names[i].toString(), score = points[i], place = places[i])
        }
    }
}
