package vn.delify.files.desktop

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

val DelifyBlue = Color(0xFF5B9CFF)
val DelifyTeal = Color(0xFF4FD1C5)
val DelifySurface = Color(0xFF141A23)
val DelifySurfaceAlt = Color(0xFF1B2330)
val DelifyBackground = Color(0xFF0D1117)
val DelifyOutline = Color(0xFF2B3646)
val DelifyText = Color(0xFFE9EEF7)
val DelifyMuted = Color(0xFF9AA7BA)
val DelifyDanger = Color(0xFFFF7A7A)
val DelifySuccess = Color(0xFF5AD49A)
val DelifyWarning = Color(0xFFFFC46B)

private val DelifyColors = darkColorScheme(
    primary = DelifyBlue,
    onPrimary = Color(0xFF061A33),
    primaryContainer = Color(0xFF17365F),
    onPrimaryContainer = Color(0xFFD8E7FF),
    secondary = DelifyTeal,
    onSecondary = Color(0xFF04201C),
    secondaryContainer = Color(0xFF123B35),
    onSecondaryContainer = Color(0xFFC7F5EE),
    tertiary = DelifyWarning,
    onTertiary = Color(0xFF2A1B00),
    background = DelifyBackground,
    onBackground = DelifyText,
    surface = if (GlassStyle.enabled) Color(0xC7141A23) else DelifySurface,
    onSurface = DelifyText,
    surfaceVariant = if (GlassStyle.enabled) Color(0xB81B2330) else DelifySurfaceAlt,
    onSurfaceVariant = DelifyMuted,
    surfaceContainerLowest = if (GlassStyle.enabled) Color(0xB3070A10) else Color(0xFF0A0E14),
    surfaceContainerLow = if (GlassStyle.enabled) Color(0xBF0C1219) else Color(0xFF101620),
    surfaceContainer = if (GlassStyle.enabled) Color(0xC7121922) else Color(0xFF141A23),
    surfaceContainerHigh = if (GlassStyle.enabled) Color(0xCC151E28) else Color(0xFF1A222D),
    surfaceContainerHighest = if (GlassStyle.enabled) Color(0xCC1A2430) else Color(0xFF202935),
    surfaceTint = Color.Transparent,
    outline = DelifyOutline,
    outlineVariant = Color(0xFF212B3A),
    error = DelifyDanger,
    onError = Color(0xFF350606),
    errorContainer = Color(0xFF4A1818),
    onErrorContainer = Color(0xFFFFDAD6),
    inverseSurface = Color(0xFFE9EEF7),
    inverseOnSurface = Color(0xFF131820),
    scrim = Color(0xCC000000),
)

private val DelifyTypography = Typography(
    titleLarge = TextStyle(fontSize = 21.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.2).sp),
    titleMedium = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
    titleSmall = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Medium),
    bodyLarge = TextStyle(fontSize = 14.sp),
    bodyMedium = TextStyle(fontSize = 13.sp),
    bodySmall = TextStyle(fontSize = 12.sp),
    labelLarge = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Medium),
    labelMedium = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium),
    labelSmall = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.2.sp),
)

private val DelifyShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(11.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(26.dp),
)

@Composable
fun DelifyTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DelifyColors,
        typography = DelifyTypography,
        shapes = DelifyShapes,
        content = content,
    )
}
