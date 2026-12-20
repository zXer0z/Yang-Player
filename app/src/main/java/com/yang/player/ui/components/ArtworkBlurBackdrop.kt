package com.yang.player.ui.components

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.IntSize
import com.yang.player.data.ThemeMode
import com.yang.player.ui.theme.ArtworkPalette
import com.yang.player.ui.theme.BackgroundDark
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** Draws the cached, pre-blurred cover behind the controls, with optional slow liquid-glass drift. */
@Composable
internal fun ArtworkBlurBackdrop(
    palette: ArtworkPalette,
    themeMode: ThemeMode,
    accent: Color,
    modifier: Modifier = Modifier,
    dim: Float = .14f,
    animateMotion: Boolean = false
) {
    if (themeMode == ThemeMode.OLED_BLACK) {
        Box(modifier.background(Color.Black))
        return
    }

    val scrim = remember(dim) {
        Brush.verticalGradient(
            0f to Color.Black.copy(alpha = dim),
            .46f to Color.Black.copy(alpha = dim + .12f),
            1f to BackgroundDark.copy(alpha = (dim + .58f).coerceAtMost(.96f))
        )
    }

    val phase = if (animateMotion) {
        val transition = rememberInfiniteTransition(label = "liquidBackdrop")
        val value by transition.animateFloat(
            initialValue = 0f,
            targetValue = (PI * 2.0).toFloat(),
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 16_000, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "liquidPhase"
        )
        value
    } else 0f

    val dynamic = themeMode == ThemeMode.DYNAMIC
    Crossfade(
        targetState = palette.takeIf { dynamic },
        modifier = modifier,
        animationSpec = tween(450, easing = FastOutSlowInEasing),
        label = "artworkBackdrop"
    ) { colors ->
        val fallback = remember(colors, accent, dynamic) {
            Brush.verticalGradient(
                listOf(
                    lerp(BackgroundDark, colors?.topColor ?: accent, if (dynamic) .86f else .32f),
                    lerp(BackgroundDark, colors?.midColor ?: accent, if (dynamic) .58f else .15f),
                    BackgroundDark
                )
            )
        }
        val glowA = if (dynamic) (colors?.accentColor ?: accent) else accent
        val glowB = if (dynamic) (colors?.topColor ?: accent) else lerp(accent, Color.White, 0.15f)
        Canvas(Modifier.fillMaxSize()) {
            val mesh = colors?.ambientMesh
            if (mesh != null) {
                drawImage(
                    image = mesh,
                    dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
                    filterQuality = FilterQuality.Low
                )
            } else {
                drawRect(fallback)
            }
            if (animateMotion) {
                val r1 = size.maxDimension * 0.62f
                val c1 = Offset(
                    x = size.width * (0.28f + 0.18f * cos(phase)),
                    y = size.height * (0.24f + 0.12f * sin(phase))
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(glowA.copy(alpha = if (dynamic) 0.28f else 0.16f), Color.Transparent),
                        center = c1,
                        radius = r1
                    ),
                    radius = r1,
                    center = c1
                )

                val r2 = size.maxDimension * 0.56f
                val c2 = Offset(
                    x = size.width * (0.72f + 0.16f * sin(phase + 1.2f)),
                    y = size.height * (0.62f + 0.14f * cos(phase + 0.8f))
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(glowB.copy(alpha = if (dynamic) 0.22f else 0.12f), Color.Transparent),
                        center = c2,
                        radius = r2
                    ),
                    radius = r2,
                    center = c2
                )
            }
            drawRect(scrim)
        }
    }
}
