package vn.delify.files.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val AppBackground = Color(0xFF0F0D13)
val AppSurface = Color(0xFF1A1720)
val AppSurfaceHigh = Color(0xFF241F2E)
val AppPrimary = Color(0xFFB9A5E3)
val AppPrimaryDim = Color(0xFF8E7CC3)
val AppOnPrimary = Color(0xFF241A3A)
val AppSecondary = Color(0xFF8FD3C7)
val AppOutline = Color(0xFF4A4458)
val AppMuted = Color(0xFF9A93A8)
val AppError = Color(0xFFFFB4AB)

private val DarkColors = darkColorScheme(
    primary = AppPrimary,
    onPrimary = AppOnPrimary,
    primaryContainer = Color(0xFF3A2E52),
    onPrimaryContainer = Color(0xFFE9DDFF),
    secondary = AppSecondary,
    onSecondary = Color(0xFF003731),
    background = AppBackground,
    onBackground = Color(0xFFE7E1EC),
    surface = AppSurface,
    onSurface = Color(0xFFE7E1EC),
    surfaceVariant = AppSurfaceHigh,
    onSurfaceVariant = Color(0xFFCAC2D6),
    outline = AppOutline,
    outlineVariant = Color(0xFF3A3446),
    error = AppError,
    onError = Color(0xFF690005),
)

@Composable
fun DelifyFilesTheme(@Suppress("UNUSED_PARAMETER") darkTheme: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = DarkColors, content = content)
}
