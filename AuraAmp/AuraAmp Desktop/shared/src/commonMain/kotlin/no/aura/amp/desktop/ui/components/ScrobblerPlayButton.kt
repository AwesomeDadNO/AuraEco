package no.aura.amp.desktop.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import no.aura.amp.desktop.theme.AuraColors

/**
 * AuraAmp's signature circular scrobbler Play/Pause button:
 *  - Warm charcoal disc (#3A3531)
 *  - Subtle full track ring (#5E5854)
 *  - Crisp #FF7A00 progress arc starting at 12 o'clock based on [progress] (0f..1f)
 *  - Centered white Play / Pause glyph (#EEF3F5)
 *  - Full Desktop hover + TV D-pad focus halo and OK/Enter handling
 */
@Composable
fun ScrobblerPlayButton(
    isPlaying: Boolean,
    progress: Float,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 46.dp,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val isHovered by interactionSource.collectIsHoveredAsState()

    val scale by animateFloatAsState(
        targetValue = when {
            isFocused -> 1.10f
            isHovered -> 1.05f
            else -> 1.0f
        },
        animationSpec = tween(140),
        label = "scrobblerScale",
    )

    val clampedProgress = progress.coerceIn(0f, 1f)

    Box(
        modifier = modifier
            .size(size)
            .scale(scale)
            .clip(CircleShape)
            .hoverable(interactionSource)
            .focusable(interactionSource = interactionSource)
            .onKeyEvent { event ->
                if (event.type == KeyEventType.KeyDown &&
                    (event.key == Key.Enter || event.key == Key.DirectionCenter || event.key == Key.Spacebar)
                ) {
                    onToggle()
                    true
                } else {
                    false
                }
            }
            .clickable(interactionSource = interactionSource, indication = null, onClick = onToggle),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.size(size)) {
            val px = this.size.minDimension
            val cx = this.size.width / 2f
            val cy = this.size.height / 2f
            val activeStroke = (px * 0.088f).coerceAtLeast(3.2f)
            val trackStroke = activeStroke * 0.72f
            val radius = (px / 2f) - activeStroke * 0.85f
            val topLeft = Offset(cx - radius, cy - radius)
            val arcSize = Size(radius * 2f, radius * 2f)

            // Outer TV/keyboard focus glow ring
            if (isFocused) {
                drawCircle(
                    color = AuraColors.Accent.copy(alpha = 0.28f),
                    radius = px / 2f,
                    center = Offset(cx, cy),
                )
            }

            // Inner dark disc
            drawCircle(
                color = if (isFocused || isHovered) AuraColors.CardSurfaceHover else AuraColors.ScrobblerBg,
                radius = radius - activeStroke * 0.2f,
                center = Offset(cx, cy),
            )

            // Muted background track ring
            drawArc(
                color = AuraColors.ScrobblerTrack,
                startAngle = 0f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = trackStroke),
            )

            // Bold active #FF7A00 progress arc
            if (clampedProgress > 0.001f) {
                drawArc(
                    color = AuraColors.Accent,
                    startAngle = -90f,
                    sweepAngle = (clampedProgress * 360f).coerceAtLeast(5f),
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = activeStroke, cap = StrokeCap.Round),
                )
            }

            // Centered crisp white Play or Pause glyph
            if (isPlaying) {
                val barW = px * 0.095f
                val barH = px * 0.34f
                val gap = px * 0.095f
                val corner = CornerRadius(barW * 0.35f, barW * 0.35f)
                val top = cy - barH / 2f
                drawRoundRect(
                    color = AuraColors.TextPrimary,
                    topLeft = Offset(cx - gap / 2f - barW, top),
                    size = Size(barW, barH),
                    cornerRadius = corner,
                )
                drawRoundRect(
                    color = AuraColors.TextPrimary,
                    topLeft = Offset(cx + gap / 2f, top),
                    size = Size(barW, barH),
                    cornerRadius = corner,
                )
            } else {
                val triH = px * 0.35f
                val triW = px * 0.30f
                val opticalOffset = px * 0.03f
                val left = cx - triW / 2f + opticalOffset
                val right = cx + triW / 2f + opticalOffset
                val playPath = Path().apply {
                    moveTo(left, cy - triH / 2f)
                    lineTo(right, cy)
                    lineTo(left, cy + triH / 2f)
                    close()
                }
                drawPath(path = playPath, color = AuraColors.TextPrimary)
            }
        }
    }
}
