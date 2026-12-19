package com.deangelis.notificationsync.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import com.deangelis.notificationsync.ui.theme.OneUi
import kotlinx.coroutines.launch

/** One UI 9 motion curves [DECODED from Samsung resources]. */
object OneUiEasing {
    /** sesl_interpolator_22_25_0_1 — the One UI default. */
    val Default: Easing = CubicBezierEasing(0.22f, 0.25f, 0f, 1f)
    /** interpolator_022_05_0_1 — forward page push. */
    val Push: Easing = CubicBezierEasing(0.22f, 0.5f, 0f, 1f)
    /** sesl_list_popup_interpolator / dialog exit. */
    val Exit: Easing = CubicBezierEasing(0.4f, 0f, 1f, 1f)
    /** sem_easing_custom_0_365_0_483_0_000_1_215 — gentle ~21% overshoot. */
    val Overshoot: Easing = CubicBezierEasing(0.365f, 0.483f, 0f, 1.215f)
}

/** One UI 9 motion durations in ms [DECODED]. */
object OneUiDuration {
    const val PushEnter = 450
    const val PushExitFade = 150
    const val PopEnter = 400
    const val PopExit = 400
    const val PopupEnter = 350
    const val PopupExit = 200
    const val Dialog = 300
    const val RecoilPress = 100
    const val RecoilRelease = 350
    const val NavIconAnim = 350
    const val TabSwitch = 300
    const val Short = 150
    const val Default = 220
    const val Switch = 250
    const val GoToTop = 200
}

/** One UI press recoil scale factor [DECODED sesl_recoil_*]. */
enum class RecoilKind(val scale: Float) {
    Button(0.96f),
    Card(0.98f),
    List(0.99f),
}

/**
 * Clickable with One UI 9 press recoil: scale down in 100ms (linear), release in 350ms
 * with OneUiEasing.Default, plus a shape-clipped pressed overlay (#1A000000 light / #33FFFFFF dark).
 */
fun Modifier.recoilClickable(
    kind: RecoilKind = RecoilKind.Button,
    shape: Shape,
    enabled: Boolean = true,
    role: Role? = Role.Button,
    onClick: () -> Unit,
): Modifier = composed {
    val interaction = remember { MutableInteractionSource() }
    val scale = remember { Animatable(1f) }
    val overlay = remember { Animatable(0f) }
    val pressedColor = OneUi.colors.pressed
    LaunchedEffect(interaction) {
        interaction.interactions.collect { i ->
            when (i) {
                is PressInteraction.Press -> {
                    launch { scale.animateTo(kind.scale, tween(OneUiDuration.RecoilPress, easing = LinearEasing)) }
                    launch { overlay.animateTo(1f, tween(OneUiDuration.RecoilPress, easing = LinearEasing)) }
                }
                is PressInteraction.Release, is PressInteraction.Cancel -> {
                    launch { scale.animateTo(1f, tween(OneUiDuration.RecoilRelease, easing = OneUiEasing.Default)) }
                    launch { overlay.animateTo(0f, tween(OneUiDuration.RecoilRelease, easing = OneUiEasing.Default)) }
                }
            }
        }
    }
    this
        .graphicsLayer { scaleX = scale.value; scaleY = scale.value }
        .drawWithContent {
            drawContent()
            if (overlay.value > 0f) {
                val outline = shape.createOutline(size, layoutDirection, this)
                drawOutline(outline, pressedColor.copy(alpha = pressedColor.alpha * overlay.value))
            }
        }
        .clickable(interactionSource = interaction, indication = null, enabled = enabled, role = role, onClick = onClick)
}
