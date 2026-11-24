package pl.tuneprint.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.unit.dp

@Composable
internal fun Modifier.actionSurface(source: MutableInteractionSource, shape: Shape, background: Color,
    outline: Color, enabled: Boolean = true): Modifier {
    val focused by source.collectIsFocusedAsState()
    val hovered by source.collectIsHoveredAsState()
    val pressed by source.collectIsPressedAsState()
    val fill = when {
        !enabled -> Ink.Surface
        pressed -> Ink.Highlight.copy(alpha = .22f).compositeOver(background)
        hovered -> Ink.Highlight.copy(alpha = .10f).compositeOver(background)
        else -> background
    }
    val stroke = when {
        !enabled -> Ink.ControlOutline
        focused -> Ink.Text
        hovered || pressed -> Ink.Highlight
        else -> outline
    }
    return clip(shape).background(fill).border(if (focused && enabled) 3.dp else 1.dp, stroke, shape)
}
