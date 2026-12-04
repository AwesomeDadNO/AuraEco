package no.aura.amp.desktop.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import no.aura.amp.desktop.theme.AuraColors

/**
 * Unified 10-foot TV focus styling:
 *  - Crisp 2.5.dp focus ring drawn ON TOP of content (works regardless of background modifier order!)
 *  - Subtle 18% surface glow tint for immediate 10-foot visibility
 *  - Clear focus scale animation (default 1.06x) so the user always sees which button/device is active
 *  - Uses Compose's native single `clickable(interactionSource)` which cleanly supports D-pad focus + Center/Enter + mouse without double-triggering.
 */
fun Modifier.auraTvFocusable(
    isTvMode: Boolean,
    shape: Shape = RoundedCornerShape(10.dp),
    focusRequester: FocusRequester? = null,
    enabled: Boolean = true,
    focusScale: Float = 1.06f,
    focusTintAlpha: Float = 0.18f,
    focusBorderColor: Color = AuraColors.Accent,
    onClick: (() -> Unit)? = null,
): Modifier = composed {
    val interaction = remember { MutableInteractionSource() }
    val isFocused by interaction.collectIsFocusedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isTvMode && isFocused) focusScale else 1f,
        animationSpec = tween(durationMillis = 120),
    )

    this
        .scale(scale)
        .clip(shape)
        .drawWithContent {
            drawContent()
            if (isFocused) {
                val outline = shape.createOutline(size, layoutDirection, this)
                if (focusTintAlpha > 0f) {
                    drawOutline(
                        outline = outline,
                        color = focusBorderColor.copy(alpha = focusTintAlpha),
                    )
                }
                drawOutline(
                    outline = outline,
                    color = focusBorderColor,
                    style = Stroke(width = if (isTvMode) 2.5.dp.toPx() else 2.dp.toPx()),
                )
            }
        }
        .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
        .then(
            if (onClick != null) {
                Modifier.clickable(
                    enabled = enabled,
                    interactionSource = interaction,
                    indication = null,
                    onClick = onClick,
                )
            } else {
                Modifier.focusable(enabled = enabled, interactionSource = interaction)
            }
        )
}
