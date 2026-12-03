package no.aura.amp.desktop.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.QueueMusic
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Radio
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import no.aura.amp.desktop.model.ContextCardModel
import no.aura.amp.desktop.model.ContextKind
import no.aura.amp.desktop.theme.AuraColors

/**
 * Zone 1: Top bar with flat #322D2A Context Cards (~56.dp tall).
 *
 * - Desktop shows minimal `< >` navigation arrows on the left (hidden on TV).
 * - Active context card displays a warm #FF7A00 wash + crisp 3.dp #FF7A00 bottom indicator bar
 *   (and animated equalizer or broadcast icon matching the reference design).
 */
@Composable
fun ContextHeaderRow(
    contexts: List<ContextCardModel>,
    activeContextId: String,
    activeOutputName: String,
    isPlaying: Boolean,
    isTvMode: Boolean,
    canGoBack: Boolean,
    canGoForward: Boolean,
    onBack: () -> Unit,
    onForward: () -> Unit,
    onSelectContext: (String) -> Unit,
    topCardsFocusRequester: FocusRequester,
    contentFocusRequester: FocusRequester,
    railFocusRequester: FocusRequester,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(74.dp)
            .padding(end = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Desktop-only `< >` history chevrons (hidden on TV since remote has its own Back key)
        if (!isTvMode) {
            Row(
                modifier = Modifier.padding(start = 6.dp, end = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                HistoryArrowButton(
                    icon = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                    contentDescription = "Tilbake",
                    enabled = canGoBack,
                    onClick = onBack,
                )
                HistoryArrowButton(
                    icon = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = "Frem",
                    enabled = canGoForward,
                    onClick = onForward,
                )
            }
        } else {
            Spacer(Modifier.width(8.dp))
        }

        LazyRow(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            itemsIndexed(contexts, key = { _, c -> c.id }) { index, card ->
                val isActive = card.id == activeContextId
                ContextCard(
                    card = card,
                    activeOutputName = activeOutputName,
                    isActive = isActive,
                    isPlaying = isPlaying,
                    onClick = { onSelectContext(card.id) },
                    modifier = Modifier
                        .then(if (index == 0) Modifier.focusRequester(topCardsFocusRequester) else Modifier)
                        .focusProperties {
                            down = contentFocusRequester
                            if (index == 0) left = railFocusRequester
                        },
                )
            }
        }
    }
}

@Composable
private fun HistoryArrowButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    Box(
        modifier = Modifier
            .size(32.dp)
            .clip(CircleShape)
            .hoverable(interactionSource)
            .background(if (hovered && enabled) Color(0x16FFFFFF) else Color.Transparent)
            .clickable(enabled = enabled, interactionSource = interactionSource, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (enabled) AuraColors.TextPrimary else AuraColors.TextSecondary.copy(alpha = 0.42f),
            modifier = Modifier.size(22.dp),
        )
    }
}

@Composable
private fun ContextCard(
    card: ContextCardModel,
    activeOutputName: String,
    isActive: Boolean,
    isPlaying: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val isHovered by interactionSource.collectIsHoveredAsState()
    val shape = RoundedCornerShape(8.dp)

    val borderColor = when {
        isFocused -> AuraColors.Accent
        isActive && card.kind == ContextKind.SESSION -> AuraColors.AccentBorder
        isActive -> Color(0x28FF7A00)
        isHovered -> Color(0x26FFFFFF)
        else -> Color(0x14FFFFFF)
    }

    Box(
        modifier = modifier
            .width(236.dp)
            .height(56.dp)
            .clip(shape)
            .background(if (isHovered || isFocused) AuraColors.CardSurfaceHover else AuraColors.CardSurface)
            .then(
                if (isActive) {
                    Modifier.background(
                        Brush.horizontalGradient(
                            colors = listOf(
                                AuraColors.Accent.copy(alpha = 0.16f),
                                AuraColors.Accent.copy(alpha = 0.06f),
                                AuraColors.Accent.copy(alpha = 0.18f),
                            )
                        )
                    )
                } else {
                    Modifier
                }
            )
            .border(
                width = if (isFocused) 1.75.dp else 1.dp,
                color = borderColor,
                shape = shape,
            )
            .hoverable(interactionSource)
            .focusable(interactionSource = interactionSource)
            .onKeyEvent { event ->
                if (event.type == KeyEventType.KeyDown &&
                    (event.key == Key.Enter || event.key == Key.DirectionCenter)
                ) {
                    onClick()
                    true
                } else {
                    false
                }
            }
            .clickable(interactionSource = interactionSource, indication = null, onClick = onClick),
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Optional leading icon for Playlist, Session, and Server cards (matches reference)
            when (card.kind) {
                ContextKind.ARTIST -> Unit
                ContextKind.PLAYLIST -> {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.QueueMusic,
                        contentDescription = null,
                        tint = if (isActive) AuraColors.Accent else AuraColors.TextSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(10.dp))
                }
                ContextKind.SESSION -> {
                    Icon(
                        imageVector = Icons.Outlined.Radio,
                        contentDescription = null,
                        tint = if (isActive) AuraColors.Accent else AuraColors.TextSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(10.dp))
                }
                ContextKind.SERVER -> {
                    Icon(
                        imageVector = Icons.Outlined.Dns,
                        contentDescription = null,
                        tint = if (isActive) AuraColors.Accent else AuraColors.TextSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(10.dp))
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = card.eyebrow,
                    color = AuraColors.TextSecondary,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.8.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(1.dp))
                Text(
                    text = if (card.kind == ContextKind.SERVER) activeOutputName else card.title,
                    color = AuraColors.TextPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            // Trailing live indicator
            when {
                card.hasLiveEqualizer -> {
                    Spacer(Modifier.width(8.dp))
                    EqualizerBars(isPlaying = isPlaying, color = AuraColors.Accent, height = 14.dp)
                }
                card.hasBroadcastIcon -> {
                    Spacer(Modifier.width(8.dp))
                    Icon(
                        imageVector = Icons.Rounded.Sensors,
                        contentDescription = "Direkte økt",
                        tint = AuraColors.Accent,
                        modifier = Modifier.size(19.dp),
                    )
                }
                card.kind == ContextKind.SERVER -> {
                    Spacer(Modifier.width(8.dp))
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(AuraColors.StatusOnline)
                    )
                }
            }
        }

        // Signature 3dp #FF7A00 bottom edge indicator on the active Context Card
        if (isActive) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(3.dp)
                    .background(AuraColors.Accent)
            )
        }
    }
}
