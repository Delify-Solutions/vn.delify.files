package vn.delify.files.desktop

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Liquid-glass surfaces, the Apple way: a translucent tint over a colourful backdrop, a
 * thin specular rim and a soft drop shadow. Compose Desktop cannot blur what is behind a
 * composable, so the illusion comes from [GlassBackdrop] blobs showing through the tint —
 * keep glass layers on top of it and never over a flat black window.
 */
/** macOS gets the glass treatment; Windows keeps the flat, high-contrast theme. */
object GlassStyle {
    val enabled: Boolean = System.getProperty("os.name").orEmpty().lowercase().contains("mac")
}

fun Modifier.liquidGlass(
    corner: Dp = 18.dp,
    strong: Boolean = false,
): Modifier = composed {
    val shape = RoundedCornerShape(corner)
    val tint = MaterialTheme.colorScheme.surface
    if (!GlassStyle.enabled) {
        return@composed clip(shape)
            .background(tint, shape)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape)
    }
    val sheen = Brush.linearGradient(
        colors = listOf(
            Color.White.copy(alpha = if (strong) 0.09f else 0.06f),
            Color.White.copy(alpha = 0.012f),
        ),
    )
    val rim = Brush.linearGradient(
        colors = listOf(
            Color.White.copy(alpha = if (strong) 0.24f else 0.18f),
            Color.White.copy(alpha = 0.03f),
            Color.White.copy(alpha = 0.10f),
        ),
    )
    this
        .shadow(
            elevation = if (strong) 24.dp else 12.dp,
            shape = shape,
            ambientColor = Color.Black.copy(alpha = 0.55f),
            spotColor = Color.Black.copy(alpha = 0.35f),
        )
        .clip(shape)
        .background(tint.copy(alpha = if (strong) 0.86f else 0.74f), shape)
        .background(sheen, shape)
        .border(1.dp, rim, shape)
}

/** Colour blobs the glass layers refract. Sits behind every screen. */
@Composable
fun GlassBackdrop(modifier: Modifier = Modifier) {
    if (!GlassStyle.enabled) {
        androidx.compose.foundation.layout.Box(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background))
        return
    }
    Canvas(modifier.fillMaxSize()) {
        drawRect(
            Brush.verticalGradient(
                listOf(Color(0xFF070A10), Color(0xFF0A0F18), Color(0xFF080B11)),
            ),
        )
        val width = size.width
        val height = size.height
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(Color(0x405B9CFF), Color(0x145B9CFF), Color.Transparent),
                center = Offset(width * 0.82f, height * 0.06f),
                radius = size.maxDimension * 0.55f,
            ),
            radius = size.maxDimension * 0.55f,
            center = Offset(width * 0.82f, height * 0.06f),
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(Color(0x2E4FD1C5), Color(0x0F4FD1C5), Color.Transparent),
                center = Offset(width * 0.06f, height * 0.92f),
                radius = size.maxDimension * 0.5f,
            ),
            radius = size.maxDimension * 0.5f,
            center = Offset(width * 0.06f, height * 0.92f),
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(Color(0x26B48CFF), Color(0x0AB48CFF), Color.Transparent),
                center = Offset(width * 0.35f, height * 0.45f),
                radius = size.maxDimension * 0.42f,
            ),
            radius = size.maxDimension * 0.42f,
            center = Offset(width * 0.35f, height * 0.45f),
        )
    }
}

/**
 * Glass panel with its own backdrop. Dialog windows are opaque, so the app-level blobs are
 * not visible through them; this paints the same colour field inside the panel.
 */
@Composable
fun GlassPanel(
    modifier: Modifier = Modifier,
    corner: Dp = 20.dp,
    strong: Boolean = true,
    content: @Composable BoxScope.() -> Unit,
) {
    val shape = RoundedCornerShape(corner)
    val tint = MaterialTheme.colorScheme.surface
    if (!GlassStyle.enabled) {
        Box(
            modifier
                .clip(shape)
                .background(tint, shape)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape),
        ) {
            content()
        }
        return
    }
    val sheen = Brush.linearGradient(
        listOf(Color.White.copy(alpha = if (strong) 0.08f else 0.05f), Color.White.copy(alpha = 0.012f)),
    )
    val rim = Brush.linearGradient(
        listOf(Color.White.copy(alpha = 0.22f), Color.White.copy(alpha = 0.04f), Color.White.copy(alpha = 0.10f)),
    )
    Box(
        modifier
            .shadow(
                elevation = if (strong) 32.dp else 16.dp,
                shape = shape,
                ambientColor = Color.Black.copy(alpha = 0.6f),
                spotColor = Color.Black.copy(alpha = 0.4f),
            )
            .clip(shape),
    ) {
        GlassBackdrop(Modifier.matchParentSize())
        Box(
            Modifier
                .matchParentSize()
                .background(tint.copy(alpha = if (strong) 0.90f else 0.80f), shape)
                .background(sheen, shape)
                .border(1.dp, rim, shape),
        )
        content()
    }
}
