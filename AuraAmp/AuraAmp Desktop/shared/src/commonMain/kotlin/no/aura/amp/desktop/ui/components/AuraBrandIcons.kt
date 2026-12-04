package no.aura.amp.desktop.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import no.aura.amp.desktop.model.ArtworkMotif
import no.aura.amp.desktop.model.ArtworkPalette
import no.aura.amp.desktop.theme.AuraColors

/**
 * Official AuraAmp brand emblem: 5 asymmetrical #FF7A00 acoustic wave bars.
 * Background is transparent by default so the bars float cleanly over the frameless UI.
 */
@Composable
fun AuraAmpIcon(
    modifier: Modifier = Modifier,
    size: Dp = 48.dp,
    showBackground: Boolean = false,
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height

        if (showBackground) {
            drawRoundRect(
                brush = Brush.verticalGradient(
                    colors = listOf(
                        Color(0xFF232528),
                        Color(0xFF151719),
                    )
                ),
                size = Size(w, h),
                cornerRadius = CornerRadius(w * 0.22f, h * 0.22f),
            )
        }

        val barColor = Color(0xFFFF7A00)
        val barWidth = w * 0.088f
        val barCorner = CornerRadius(barWidth * 0.22f, barWidth * 0.22f)

        val bars = listOf(
            0.22f to 0.17f,
            0.36f to 0.44f,
            0.50f to 0.24f,
            0.64f to 0.50f,
            0.78f to 0.19f,
        )

        bars.forEach { (xRatio, heightRatio) ->
            val barHeight = h * heightRatio
            val left = (w * xRatio) - (barWidth / 2f)
            val top = (h - barHeight) / 2f

            drawRoundRect(
                color = barColor,
                topLeft = Offset(left, top),
                size = Size(barWidth, barHeight),
                cornerRadius = barCorner,
            )
        }
    }
}

@Composable
fun AuraAmpLogoBadge(
    modifier: Modifier = Modifier,
    size: Dp = 38.dp,
) {
    AuraAmpIcon(modifier = modifier, size = size, showBackground = false)
}

/**
 * Animated 3-bar equalizer in #FF7A00 (matches the active artist card and active track row).
 */
@Composable
fun EqualizerBars(
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
    color: Color = AuraColors.Accent,
    height: Dp = 14.dp,
) {
    val transition = rememberInfiniteTransition(label = "eq")
    val b1 by transition.animateFloat(
        initialValue = 0.25f,
        targetValue = 0.95f,
        animationSpec = infiniteRepeatable(tween(420, easing = LinearEasing), RepeatMode.Reverse),
        label = "b1",
    )
    val b2 by transition.animateFloat(
        initialValue = 0.85f,
        targetValue = 0.22f,
        animationSpec = infiniteRepeatable(tween(340, easing = LinearEasing), RepeatMode.Reverse),
        label = "b2",
    )
    val b3 by transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 0.78f,
        animationSpec = infiniteRepeatable(tween(510, easing = LinearEasing), RepeatMode.Reverse),
        label = "b3",
    )

    val levels = if (isPlaying) floatArrayOf(b1, b2, b3) else floatArrayOf(0.32f, 0.52f, 0.38f)

    Row(
        modifier = modifier.height(height),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        levels.forEach { lvl ->
            Canvas(modifier = Modifier.width(2.5.dp).height(height)) {
                val barH = (size.height * lvl).coerceAtLeast(3f)
                drawRoundRect(
                    color = color,
                    topLeft = Offset(0f, size.height - barH),
                    size = Size(size.width, barH),
                    cornerRadius = CornerRadius(size.width / 2f, size.width / 2f),
                )
            }
        }
    }
}

/**
 * High-craft procedural editorial artwork canvas for album covers and the frameless artist hero portrait.
 * Gives rich studio-lit visuals immediately offline while staying 100% vector/Skia native.
 */
@Composable
fun AuraArtworkCanvas(
    palette: ArtworkPalette,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height

        // Deep base atmospheric wash
        drawRect(
            brush = Brush.linearGradient(
                colors = listOf(palette.primary, palette.secondary.copy(alpha = 0.72f), palette.primary),
                start = Offset(0f, 0f),
                end = Offset(w, h),
            )
        )

        when (palette.motif) {
            ArtworkMotif.PORTRAIT -> {
                // Clean studio atmospheric lighting fallback (no distracting silhouette circles)
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            palette.secondary.copy(alpha = 0.78f),
                            palette.highlight.copy(alpha = 0.28f),
                            Color.Transparent,
                        ),
                        center = Offset(w * 0.42f, h * 0.34f),
                        radius = w * 0.68f,
                    ),
                    radius = w * 0.68f,
                    center = Offset(w * 0.42f, h * 0.34f),
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            palette.accent.copy(alpha = 0.28f),
                            palette.highlight.copy(alpha = 0.14f),
                            Color.Transparent,
                        ),
                        center = Offset(w * 0.72f, h * 0.68f),
                        radius = w * 0.52f,
                    ),
                    radius = w * 0.52f,
                    center = Offset(w * 0.72f, h * 0.68f),
                )
            }

            ArtworkMotif.NEON_SUN -> {
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(palette.highlight.copy(alpha = 0.65f), palette.secondary.copy(alpha = 0.45f), Color.Transparent),
                        center = Offset(w * 0.50f, h * 0.46f),
                        radius = w * 0.60f,
                    ),
                    radius = w * 0.60f,
                    center = Offset(w * 0.50f, h * 0.46f),
                )
            }

            ArtworkMotif.MONOCHROME_VINYL -> {
                // High-contrast monochrome diagonal reflection (echoes "A little piece • Kiyomi")
                drawRect(
                    brush = Brush.linearGradient(
                        colors = listOf(Color(0xFF0E0F11), Color(0xFF5A5E64), Color(0xFF1A1C1E)),
                        start = Offset(0f, 0f),
                        end = Offset(w, h),
                    )
                )
                for (i in 1..4) {
                    drawCircle(
                        color = Color.White.copy(alpha = 0.08f * i),
                        radius = w * (0.14f * i),
                        center = Offset(w * 0.5f, h * 0.5f),
                        style = Stroke(width = 1.5f),
                    )
                }
                drawLine(
                    brush = Brush.linearGradient(
                        colors = listOf(Color.Transparent, Color.White.copy(alpha = 0.85f), Color.Transparent),
                        start = Offset(w * 0.1f, h * 0.9f),
                        end = Offset(w * 0.9f, h * 0.1f),
                    ),
                    start = Offset(w * 0.1f, h * 0.9f),
                    end = Offset(w * 0.9f, h * 0.1f),
                    strokeWidth = w * 0.04f,
                    cap = StrokeCap.Round,
                )
            }

            ArtworkMotif.CRIMSON_STAGE -> {
                drawRect(
                    brush = Brush.verticalGradient(
                        colors = listOf(palette.primary, Color(0xFF420812), palette.secondary),
                    )
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(palette.highlight.copy(alpha = 0.85f), Color.Transparent),
                        center = Offset(w * 0.5f, h * 0.32f),
                        radius = w * 0.45f,
                    ),
                    radius = w * 0.45f,
                    center = Offset(w * 0.5f, h * 0.32f),
                )
                drawRect(
                    color = palette.highlight.copy(alpha = 0.9f),
                    topLeft = Offset(w * 0.14f, h * 0.16f),
                    size = Size(w * 0.72f, h * 0.09f),
                )
            }

            ArtworkMotif.AMBER_HORIZON -> {
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(palette.accent.copy(alpha = 0.8f), palette.secondary, Color.Transparent),
                        center = Offset(w * 0.65f, h * 0.35f),
                        radius = w * 0.6f,
                    ),
                    radius = w * 0.6f,
                    center = Offset(w * 0.65f, h * 0.35f),
                )
                drawOval(
                    color = Color(0xFF140D0B).copy(alpha = 0.78f),
                    topLeft = Offset(w * 0.18f, h * 0.56f),
                    size = Size(w * 0.64f, h * 0.52f),
                )
            }

            ArtworkMotif.MIDNIGHT_WAVE -> {
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(palette.highlight.copy(alpha = 0.75f), palette.secondary, Color.Transparent),
                        center = Offset(w * 0.35f, h * 0.32f),
                        radius = w * 0.58f,
                    ),
                    radius = w * 0.58f,
                    center = Offset(w * 0.35f, h * 0.32f),
                )
                val wave = Path().apply {
                    moveTo(0f, h * 0.68f)
                    cubicTo(w * 0.3f, h * 0.48f, w * 0.65f, h * 0.86f, w, h * 0.62f)
                    lineTo(w, h)
                    lineTo(0f, h)
                    close()
                }
                drawPath(wave, color = Color(0xFF0A141D).copy(alpha = 0.78f))
            }
        }
    }
}
