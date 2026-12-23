package com.deangelis.notificationsync.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf

private val LocalOneUiColors = staticCompositionLocalOf { LightOneUi }
private val LocalOneUiType = staticCompositionLocalOf { OneUiTypography }

object OneUi {
    val colors: OneUiColors
        @Composable @ReadOnlyComposable get() = LocalOneUiColors.current
    val type: OneUiType
        @Composable @ReadOnlyComposable get() = LocalOneUiType.current
}

@Composable
fun NotificationSyncTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val c = if (darkTheme) DarkOneUi else LightOneUi
    val scheme = (if (darkTheme) darkColorScheme() else lightColorScheme()).copy(
        primary = c.primary,
        onPrimary = c.onPrimary,
        background = c.background,
        onBackground = c.text,
        surface = c.surface,
        surfaceContainer = c.surfaceVariant,
        onSurface = c.text,
        onSurfaceVariant = c.textSecondary,
        outlineVariant = c.divider,
        error = c.error,
    )
    CompositionLocalProvider(
        LocalOneUiColors provides c,
        LocalOneUiType provides OneUiTypography,
    ) {
        MaterialTheme(colorScheme = scheme, typography = Typography, content = content)
    }
}
