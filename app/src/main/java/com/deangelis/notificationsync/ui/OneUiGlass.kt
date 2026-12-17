package com.deangelis.notificationsync.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.deangelis.notificationsync.ui.theme.OneUi
import com.deangelis.notificationsync.ui.theme.OneUiDimens
import dev.chrisbanes.haze.HazeProgressive
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect

/** Shared HazeState so floating bottom/top glass pills blur the scrolling screen underneath. */
val LocalHazeState = compositionLocalOf<HazeState?> { null }

/** Blur radius for in-app glass (MEASURED 20–30dp). */
val OneUiGlassBlur: Dp = 24.dp

@Composable
fun oneUiGlassStyle(): HazeStyle {
    val c = OneUi.colors
    return HazeStyle(
        backgroundColor = c.background,
        tints = listOfNotNull(
            HazeTint(c.glass),
            if (c.isDark) HazeTint(c.glassTint) else null,
        ),
        blurRadius = OneUiGlassBlur,
        noiseFactor = 0f,
        fallbackTint = HazeTint(c.surface.copy(alpha = 0.92f)),
    )
}

/**
 * One UI 9 frosted glass for floating pills (bottom nav, top action pill, go-to-top, floating back).
 * Falls back cleanly to 92% translucent surface if no HazeState is active.
 */
@Composable
fun Modifier.oneUiGlass(
    hazeState: HazeState?,
    shape: Shape,
    elevation: Dp = OneUiDimens.ElevationMd,
): Modifier {
    val c = OneUi.colors
    val rimBrush = if (c.isDark) {
        Brush.verticalGradient(listOf(c.glassRim, Color.Transparent))
    } else {
        Brush.linearGradient(listOf(c.glassRim, c.glassRim))
    }
    val base = this
        .shadow(
            elevation = if (c.isDark) 0.dp else elevation,
            shape = shape,
            clip = false,
            ambientColor = Color.Black.copy(alpha = 0.06f),
            spotColor = Color.Black.copy(alpha = 0.10f),
        )
        .clip(shape)
    return if (hazeState != null) {
        base
            .hazeEffect(state = hazeState, style = oneUiGlassStyle())
            .border(1.dp, rimBrush, shape)
    } else {
        base
            .background(c.surface.copy(alpha = 0.92f))
            .border(1.dp, rimBrush, shape)
    }
}

/** Bottom progressive veil (~117dp): blur + background scrim ramping to the edge. */
@Composable
fun OneUiBottomEdgeVeil(
    hazeState: HazeState?,
    modifier: Modifier = Modifier,
    height: Dp = OneUiDimens.EdgeVeilBottom,
) {
    val bg = OneUi.colors.background
    Box(
        modifier
            .fillMaxWidth()
            .height(height)
            .then(
                if (hazeState != null) {
                    Modifier.hazeEffect(state = hazeState) {
                        blurRadius = OneUiGlassBlur
                        backgroundColor = bg
                        progressive = HazeProgressive.verticalGradient(startIntensity = 0f, endIntensity = 1f)
                    }
                } else {
                    Modifier
                }
            )
            .background(
                Brush.verticalGradient(
                    0f to bg.copy(alpha = 0f),
                    0.6f to bg.copy(alpha = 0.55f),
                    1f to bg.copy(alpha = 0.92f),
                )
            )
    )
}

/** Top progressive veil: status bar + 35dp. */
@Composable
fun OneUiTopEdgeVeil(hazeState: HazeState?, modifier: Modifier = Modifier) {
    val bg = OneUi.colors.background
    Column(
        modifier
            .fillMaxWidth()
            .then(
                if (hazeState != null) {
                    Modifier.hazeEffect(state = hazeState) {
                        blurRadius = OneUiGlassBlur
                        backgroundColor = bg
                        progressive = HazeProgressive.verticalGradient(startIntensity = 1f, endIntensity = 0f)
                    }
                } else {
                    Modifier
                }
            )
            .background(
                Brush.verticalGradient(
                    0f to bg.copy(alpha = 0.9f),
                    0.5f to bg.copy(alpha = 0.6f),
                    1f to bg.copy(alpha = 0f),
                )
            )
    ) {
        Box(Modifier.windowInsetsTopHeight(WindowInsets.statusBars))
        Box(Modifier.height(OneUiDimens.EdgeVeilTopExtra))
    }
}
