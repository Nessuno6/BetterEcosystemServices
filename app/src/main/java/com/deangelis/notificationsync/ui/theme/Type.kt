package com.deangelis.notificationsync.ui.theme

import android.graphics.Typeface
import androidx.compose.material3.Typography
import androidx.compose.runtime.Immutable
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import java.io.File

/**
 * Samsung One UI 9 system font: loads on-device OneUISans-VF.ttf (variable weights 300–700)
 * with fallback to "sec" → FontFamily.Default, because Compose FontFamily.Default resolves
 * to Roboto on Galaxy devices. Never bundles Samsung font files.
 */
@OptIn(ExperimentalTextApi::class)
val SamsungOneUiSansFontFamily: FontFamily by lazy {
    val vfFile = File("/system/fonts/OneUISans-VF.ttf")
    if (vfFile.exists() && vfFile.canRead()) {
        runCatching {
            FontFamily(
                Font(vfFile, FontWeight.Light, variationSettings = FontVariation.Settings(FontVariation.weight(300))),
                Font(vfFile, FontWeight.Normal, variationSettings = FontVariation.Settings(FontVariation.weight(400))),
                Font(vfFile, FontWeight.Medium, variationSettings = FontVariation.Settings(FontVariation.weight(500))),
                Font(vfFile, FontWeight.SemiBold, variationSettings = FontVariation.Settings(FontVariation.weight(600))),
                Font(vfFile, FontWeight.Bold, variationSettings = FontVariation.Settings(FontVariation.weight(700))),
            )
        }.getOrElse {
            runCatching { FontFamily(Typeface.create("sec", Typeface.NORMAL)) }.getOrDefault(FontFamily.Default)
        }
    } else {
        runCatching { FontFamily(Typeface.create("sec", Typeface.NORMAL)) }.getOrDefault(FontFamily.Default)
    }
}

private fun ts(size: Int, weight: FontWeight, line: Int) = TextStyle(
    fontFamily = SamsungOneUiSansFontFamily,
    fontSize = size.sp,
    fontWeight = weight,
    lineHeight = line.sp,
    letterSpacing = 0.sp,
)

@Immutable
data class OneUiType(
    val hero: TextStyle,
    val heroSubtitle: TextStyle,
    val toolbarTitle: TextStyle,
    val subpageTitle: TextStyle,
    val sectionHeader: TextStyle,
    val sectionLabel: TextStyle,
    val listPrimary: TextStyle,
    val listSecondary: TextStyle,
    val body: TextStyle,
    val button: TextStyle,
    val chip: TextStyle,
    val navLabel: TextStyle,
    val caption: TextStyle,
    val displayLight: TextStyle,
    val displayBold: TextStyle,
)

val OneUiTypography = OneUiType(
    hero = ts(32, FontWeight.Bold, 38),
    heroSubtitle = ts(14, FontWeight.Normal, 20),
    toolbarTitle = ts(20, FontWeight.Bold, 26),
    subpageTitle = ts(19, FontWeight.SemiBold, 24),
    sectionHeader = ts(18, FontWeight.Bold, 24),
    sectionLabel = ts(13, FontWeight.Medium, 18),
    listPrimary = ts(17, FontWeight.Normal, 22),
    listSecondary = ts(13, FontWeight.Normal, 18),
    body = ts(15, FontWeight.Normal, 22),
    button = ts(15, FontWeight.SemiBold, 20),
    chip = ts(14, FontWeight.Medium, 18),
    navLabel = ts(10, FontWeight.Normal, 13),
    caption = ts(12, FontWeight.Normal, 16),
    displayLight = ts(44, FontWeight.Light, 48),
    displayBold = ts(40, FontWeight.Bold, 44),
)

val Typography = Typography(
    displaySmall = OneUiTypography.hero,
    titleLarge = OneUiTypography.toolbarTitle,
    titleMedium = OneUiTypography.subpageTitle,
    bodyLarge = OneUiTypography.listPrimary,
    bodyMedium = OneUiTypography.body,
    bodySmall = OneUiTypography.listSecondary,
    labelLarge = OneUiTypography.button,
    labelMedium = OneUiTypography.sectionLabel,
    labelSmall = OneUiTypography.caption,
)
