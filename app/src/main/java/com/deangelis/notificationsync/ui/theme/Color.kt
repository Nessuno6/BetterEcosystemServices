package com.deangelis.notificationsync.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

/** One UI palette: grey canvas, white rounded "cards", Samsung blue accent. */
@Immutable
data class OneUiColors(
    val background: Color,
    val surface: Color,
    val surfaceVariant: Color,
    val primary: Color,
    val onPrimary: Color,
    val text: Color,
    val textSecondary: Color,
    val divider: Color,
    val switchTrackOff: Color,
    val success: Color,
    val warning: Color,
    val error: Color,
)

val LightOneUi = OneUiColors(
    background = Color(0xFFF2F2F4),
    surface = Color(0xFFFCFCFC),
    surfaceVariant = Color(0xFFE6E6EA),
    primary = Color(0xFF3E7BFA),
    onPrimary = Color.White,
    text = Color(0xFF0A0A0A),
    textSecondary = Color(0xFF737378),
    divider = Color(0x14000000),
    switchTrackOff = Color(0xFFB9B9BE),
    success = Color(0xFF2FB36B),
    warning = Color(0xFFF19B2C),
    error = Color(0xFFE5484D),
)

val DarkOneUi = OneUiColors(
    background = Color(0xFF000000),
    surface = Color(0xFF17171A),
    surfaceVariant = Color(0xFF26262B),
    primary = Color(0xFF5B91FF),
    onPrimary = Color.White,
    text = Color(0xFFF5F5F7),
    textSecondary = Color(0xFF98989E),
    divider = Color(0x1FFFFFFF),
    switchTrackOff = Color(0xFF4A4A50),
    success = Color(0xFF3DC77C),
    warning = Color(0xFFF5A742),
    error = Color(0xFFFF6369),
)
