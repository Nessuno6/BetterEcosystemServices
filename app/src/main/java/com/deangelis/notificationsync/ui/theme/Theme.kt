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

object OneUi {
    val colors: OneUiColors
        @Composable @ReadOnlyComposable get() = LocalOneUiColors.current
}

@Composable
fun NotificationSyncTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val c = if (darkTheme) DarkOneUi else LightOneUi
    // Material components we still use (text fields, ripples, selection) get the same fixed palette.
    val scheme = (if (darkTheme) darkColorScheme() else lightColorScheme()).copy(
        primary = c.primary,
        onPrimary = c.onPrimary,
        background = c.background,
        onBackground = c.text,
        surface = c.surface,
        onSurface = c.text,
        onSurfaceVariant = c.textSecondary,
        error = c.error,
    )
    CompositionLocalProvider(LocalOneUiColors provides c) {
        MaterialTheme(colorScheme = scheme, typography = Typography, content = content)
    }
}
