package com.healthexport.sync.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** One colour per kind of data, used the same way on every screen, plus the good and warning colours. */
data class HealthColors(
    val activity: Color, val sleep: Color, val heart: Color, val body: Color, val other: Color,
    val good: Color, val warn: Color, val bad: Color
)

private val LightHealth = HealthColors(
    activity = Color(0xFF0B7A5B), sleep = Color(0xFF5457C5), heart = Color(0xFFC93A52), body = Color(0xFF9A5B00),
    other = Color(0xFF52606D), good = Color(0xFF1E7B4B), warn = Color(0xFF9A5B00), bad = Color(0xFFBA1A1A)
)
private val DarkHealth = HealthColors(
    activity = Color(0xFF5FD3AC), sleep = Color(0xFFABAEFF), heart = Color(0xFFFF8FA0), body = Color(0xFFF2BC6B),
    other = Color(0xFFAEBAC6), good = Color(0xFF7BD8A4), warn = Color(0xFFF2BC6B), bad = Color(0xFFFFB4AB)
)
val LocalHealthColors = staticCompositionLocalOf { LightHealth }

private val Light = lightColorScheme(
    primary = Color(0xFF0B6B57), onPrimary = Color.White, primaryContainer = Color(0xFFCDEBE1), onPrimaryContainer = Color(0xFF00382C),
    secondaryContainer = Color(0xFFD5E8E1), onSecondaryContainer = Color(0xFF12332A),
    background = Color(0xFFF4F6F5), onBackground = Color(0xFF161D1A), surface = Color(0xFFF4F6F5), onSurface = Color(0xFF161D1A),
    onSurfaceVariant = Color(0xFF55615C), surfaceVariant = Color(0xFFE4E9E7), outline = Color(0xFF7A8782), outlineVariant = Color(0xFFDDE3E0),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color.White, surfaceContainer = Color.White,
    surfaceContainerHigh = Color(0xFFEDF1EF), surfaceContainerHighest = Color(0xFFE4E9E7), error = Color(0xFFBA1A1A)
)
private val Dark = darkColorScheme(
    primary = Color(0xFF7FD6BC), onPrimary = Color(0xFF00382C), primaryContainer = Color(0xFF12503F), onPrimaryContainer = Color(0xFFCDEBE1),
    secondaryContainer = Color(0xFF25443A), onSecondaryContainer = Color(0xFFD5E8E1),
    background = Color(0xFF0F1412), onBackground = Color(0xFFE2E8E5), surface = Color(0xFF0F1412), onSurface = Color(0xFFE2E8E5),
    onSurfaceVariant = Color(0xFFA5B1AC), surfaceVariant = Color(0xFF2B3330), outline = Color(0xFF7F8C87), outlineVariant = Color(0xFF2F3835),
    surfaceContainerLowest = Color(0xFF0B0F0D), surfaceContainerLow = Color(0xFF1A211E), surfaceContainer = Color(0xFF1A211E),
    surfaceContainerHigh = Color(0xFF232B28), surfaceContainerHighest = Color(0xFF2E3733), error = Color(0xFFFFB4AB)
)

@Composable
fun AppTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalHealthColors provides if (dark) DarkHealth else LightHealth) {
        MaterialTheme(
            colorScheme = if (dark) Dark else Light,
            shapes = Shapes(medium = RoundedCornerShape(20.dp), large = RoundedCornerShape(24.dp)),
            content = content
        )
    }
}
