package com.deangelis.notificationsync.ui.theme

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** Samsung gray scale [DECODED basic_token_gray_*]. */
object OneUiGray {
    val G01 = Color(0xFFFCFCFF)
    val G05 = Color(0xFFF3F3F5)
    val G10 = Color(0xFFE9E9EC)
    val G15 = Color(0xFFE4E4E7)
    val G20 = Color(0xFFCCCCCE)
    val G30 = Color(0xFFB7B7BB)
    val G40 = Color(0xFFA3A3A7)
    val G50 = Color(0xFF848487)
    val G60 = Color(0xFF636368)
    val G70 = Color(0xFF4D4D52)
    val G80 = Color(0xFF3A3A3D)
    val G90 = Color(0xFF252528)
    val G95 = Color(0xFF17171A)
    val G100 = Color(0xFF010102)
}

/** One UI 9 palette: neutral Samsung gray scale, glass surfaces, and One UI blue accent. */
@Immutable
data class OneUiColors(
    val isDark: Boolean,
    val background: Color,
    val surface: Color,
    val surfaceVariant: Color,
    val surfaceContainerHigh: Color,
    val primary: Color,
    val onPrimary: Color,
    val text: Color,
    val textSecondary: Color,
    val textTertiary: Color,
    val divider: Color,
    val glass: Color,
    val glassTint: Color,
    val glassRim: Color,
    val pressed: Color,
    val selectedCapsule: Color,
    val scrim: Color,
    val switchTrackOff: Color,
    val success: Color,
    val warning: Color,
    val error: Color,
)

val LightOneUi = OneUiColors(
    isDark = false,
    background = OneUiGray.G05,
    surface = OneUiGray.G01,
    surfaceVariant = OneUiGray.G15,
    surfaceContainerHigh = OneUiGray.G20,
    primary = Color(0xFF387AFF),
    onPrimary = OneUiGray.G01,
    text = OneUiGray.G100,
    textSecondary = OneUiGray.G60,
    textTertiary = OneUiGray.G50,
    divider = Color(0x14000000),
    glass = Color(0xCCFCFCFF),
    glassTint = Color.Transparent,
    glassRim = Color(0x0D000000),
    pressed = Color(0x1A000000),
    selectedCapsule = Color(0x21000000),
    scrim = Color(0x0D000000),
    switchTrackOff = OneUiGray.G30,
    success = Color(0xFF25B871),
    warning = Color(0xFFF59E1B),
    error = Color(0xFFE8453C),
)

val DarkOneUi = OneUiColors(
    isDark = true,
    background = OneUiGray.G100,
    surface = OneUiGray.G95,
    surfaceVariant = OneUiGray.G90,
    surfaceContainerHigh = OneUiGray.G80,
    primary = Color(0xFF528BFF),
    onPrimary = OneUiGray.G01,
    text = OneUiGray.G01,
    textSecondary = OneUiGray.G40,
    textTertiary = OneUiGray.G50,
    divider = Color(0x1AFFFFFF),
    glass = Color(0xCC3A3A3D),
    glassTint = Color(0x1AFFFFFF),
    glassRim = Color(0x1FFFFFFF),
    pressed = Color(0x33FFFFFF),
    selectedCapsule = Color(0x3DFFFFFF),
    scrim = Color(0x0D000000),
    switchTrackOff = OneUiGray.G70,
    success = Color(0xFF197E70),
    warning = Color(0xFFFFB547),
    error = Color(0xFFFF6B61),
)

/** Radii [DECODED]: capsule = CircleShape (999dp), card 26dp, panel 28dp. */
object OneUiShapes {
    val Capsule = CircleShape
    val Card = RoundedCornerShape(26.dp)
    val Panel = RoundedCornerShape(28.dp)
    val TileSmall = RoundedCornerShape(16.dp)
    val Thumb = RoundedCornerShape(12.dp)
    val Mini = RoundedCornerShape(8.dp)
}

/** Layout constants [DECODED/MEASURED]; see One UI 9 spec. */
object OneUiDimens {
    val PageMargin = 10.dp
    val ToolbarHeight = 64.dp
    const val HeroFraction = 0.348f
    val ShortWindowHeight = 480.dp
    val BottomNavHeight = 56.dp
    val BottomNavOffset = 8.dp
    val BottomNavPadding = 4.dp
    val BottomNavItemMin = 56.dp
    val BottomNavItemMax = 96.dp
    val BottomNavItemTypical = 75.dp
    val BottomNavMaxWidth = 430.dp
    val SelectedInset = 4.dp
    val TopPillHeight = 48.dp
    val TopPillTopOffset = 10.dp
    val TopPillEndMargin = 12.dp
    val ActionSlot = 40.dp
    val InputPillHeight = 46.dp
    val GoToTop = 40.dp
    val EdgeVeilBottom = 117.dp
    val EdgeVeilTopExtra = 35.dp
    val ElevationSm = 2.dp
    val ElevationMd = 4.dp
    val ElevationLg = 8.dp
    val ElevationXl = 16.dp
    val IconSize = 24.dp
    val ListRowSingle = 56.dp
    val ListRowDouble = 68.dp
    val DrawerWidth = 280.dp
    val RailWidth = 72.dp
}
