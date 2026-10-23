package com.xyecoc.mail.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.xyecoc.mail.util.RemoteConfigManager

private val LightColors =
    lightColorScheme(
        primary = md_theme_light_primary,
        onPrimary = md_theme_light_onPrimary,
        primaryContainer = md_theme_light_primaryContainer,
        onPrimaryContainer = md_theme_light_onPrimaryContainer,
        secondary = md_theme_light_secondary,
        onSecondary = md_theme_light_onSecondary,
        secondaryContainer = md_theme_light_secondaryContainer,
        onSecondaryContainer = md_theme_light_onSecondaryContainer,
        tertiary = md_theme_light_tertiary,
        onTertiary = md_theme_light_onTertiary,
        tertiaryContainer = md_theme_light_tertiaryContainer,
        onTertiaryContainer = md_theme_light_onTertiaryContainer,
        inverseSurface = md_theme_light_inverseSurface,
        inverseOnSurface = md_theme_light_inverseOnSurface,
        background = md_theme_light_background,
        onBackground = md_theme_light_onBackground,
        surface = md_theme_light_surface,
        onSurface = md_theme_light_onSurface,
        surfaceVariant = md_theme_light_surfaceVariant,
        onSurfaceVariant = md_theme_light_onSurfaceVariant,
        surfaceContainerLowest = Color.White,
        surfaceContainerLow = Color(0xFFF0F5FD),
        surfaceContainer = Color(0xFFEBF1FB),
        surfaceContainerHigh = Color(0xFFE7EEF9),
        surfaceContainerHighest = Color(0xFFDFE8F6),
        outline = md_theme_light_outline,
        outlineVariant = md_theme_light_outlineVariant,
        error = md_theme_light_error,
        onError = md_theme_light_onError,
        errorContainer = md_theme_light_errorContainer,
        onErrorContainer = md_theme_light_onErrorContainer,
    )

private val DarkColors =
    darkColorScheme(
        primary = md_theme_dark_primary,
        onPrimary = md_theme_dark_onPrimary,
        primaryContainer = md_theme_dark_primaryContainer,
        onPrimaryContainer = md_theme_dark_onPrimaryContainer,
        secondary = md_theme_dark_secondary,
        onSecondary = md_theme_dark_onSecondary,
        secondaryContainer = md_theme_dark_secondaryContainer,
        onSecondaryContainer = md_theme_dark_onSecondaryContainer,
        tertiary = md_theme_dark_tertiary,
        onTertiary = md_theme_dark_onTertiary,
        tertiaryContainer = md_theme_dark_tertiaryContainer,
        onTertiaryContainer = md_theme_dark_onTertiaryContainer,
        inverseSurface = md_theme_dark_inverseSurface,
        inverseOnSurface = md_theme_dark_inverseOnSurface,
        background = md_theme_dark_background,
        onBackground = md_theme_dark_onBackground,
        surface = md_theme_dark_surface,
        onSurface = md_theme_dark_onSurface,
        surfaceVariant = md_theme_dark_surfaceVariant,
        onSurfaceVariant = md_theme_dark_onSurfaceVariant,
        surfaceContainerLowest = Color(0xFF09111F),
        surfaceContainerLow = Color(0xFF132034),
        surfaceContainer = Color(0xFF1B2A40),
        surfaceContainerHigh = Color(0xFF24344C),
        surfaceContainerHighest = Color(0xFF2D3E57),
        outline = md_theme_dark_outline,
        outlineVariant = md_theme_dark_outlineVariant,
        error = md_theme_dark_error,
        onError = md_theme_dark_onError,
        errorContainer = md_theme_dark_errorContainer,
        onErrorContainer = md_theme_dark_onErrorContainer,
    )

private val OledColors =
    DarkColors.copy(
        background = md_theme_oled_background,
        surface = md_theme_oled_surface,
        surfaceVariant = md_theme_oled_surfaceVariant,
        surfaceContainerLowest = Color.Black,
        surfaceContainerLow = md_theme_oled_surface,
        surfaceContainer = Color(0xFF132034),
        surfaceContainerHigh = md_theme_oled_surfaceVariant,
        surfaceContainerHighest = Color(0xFF26364E),
    )

private val AppShapes =
    Shapes(
        extraSmall = RoundedCornerShape(8.dp),
        small = RoundedCornerShape(12.dp),
        medium = RoundedCornerShape(16.dp),
        large = RoundedCornerShape(24.dp),
        extraLarge = RoundedCornerShape(28.dp),
    )

@Composable
fun XyecocMailTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    isOled: Boolean = false,
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val baseColorScheme =
        remember(context, darkTheme, isOled, dynamicColor) {
            when {
                isOled -> OledColors
                dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
                    if (darkTheme) dynamicDarkColorScheme(context)
                    else dynamicLightColorScheme(context)
                }
                darkTheme -> DarkColors
                else -> LightColors
            }
        }
    val configTick by RemoteConfigManager.configUpdates.collectAsStateWithLifecycle()
    val accentHex = remember(configTick) { RemoteConfigManager.accentColor }
    val colorScheme =
        remember(baseColorScheme, accentHex) {
            val accent = runCatching {
                accentHex
                    .takeIf { it.isNotBlank() }
                    ?.let { Color(android.graphics.Color.parseColor(it)) }
            }
                .getOrNull()
            if (accent == null) baseColorScheme
            else
                baseColorScheme.copy(
                    primary = accent,
                    onPrimary = if (accent.luminance() > 0.179f) Color.Black else Color.White,
                )
        }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        shapes = AppShapes,
        content = content,
    )
}
