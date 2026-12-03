package no.aura.amp.desktop.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CastConnected
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Tv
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import no.aura.amp.desktop.model.OutputDevice
import no.aura.amp.desktop.model.RepeatMode
import no.aura.amp.desktop.model.TrackItem
import no.aura.amp.desktop.model.formatDuration
import no.aura.amp.desktop.theme.AuraColors
import kotlin.math.roundToInt

/**
 * Zone 3: Persistent Bottom Dock (82.dp tall, anchored flush to the bottom edge).
 *
 * Zero rounded corners and zero floating gap below — grounds the entire screen seamlessly.
 * - Left: square cover + track title (#EEF3F5) + artist (#8A9BA1)
 * - Center: Shuffle, Previous, circular ScrobblerPlayButton (#FF7A00 ring + white glyph), Next, Repeat
 *   + sleek interactive seek bar directly below
 * - Right: Output device picker button (Sonos / DAC) + Desktop/TV preview mode switch
 */
@Composable
fun PlayerBottomBar(
    track: TrackItem,
    isPlaying: Boolean,
    progress: Float,
    isShuffle: Boolean,
    repeatMode: RepeatMode,
    activeOutput: OutputDevice,
    isTvMode: Boolean,
    onTogglePlay: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onSeek: (Float) -> Unit,
    onToggleOutputPicker: () -> Unit,
    onToggleTvMode: () -> Unit,
    dockPlayFocusRequester: FocusRequester,
    contentFocusRequester: FocusRequester,
    positionMs: Long = 0L,
    durationMs: Long = 0L,
    audioFormatLabel: String = "",
    modifier: Modifier = Modifier,
) {
    val totalSec = if (durationMs > 0L) (durationMs / 1000L).toInt() else track.durationSec
    val currentSec = if (durationMs > 0L) {
        (positionMs.coerceIn(0L, durationMs) / 1000L).toInt()
    } else {
        (totalSec * progress.coerceIn(0f, 1f)).roundToInt()
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .height(82.dp)
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        AuraColors.DockSurfaceWarm.copy(alpha = 0.94f),
                        AuraColors.BgBottom,
                    )
                )
            ),
    ) {
        // Subtle 1dp top separator anchoring the dock cleanly
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(AuraColors.Hairline)
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Left: Square cover + track title & artist
            Row(
                modifier = Modifier.weight(0.30f),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AuraArtworkImage(
                    imageUrl = track.coverUrl,
                    palette = track.artwork,
                    contentDescription = track.title,
                    modifier = Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(6.dp)),
                )
                Spacer(Modifier.width(13.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = track.title,
                        color = AuraColors.TextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(2.dp))
                    val subtitle = if (audioFormatLabel.isNotBlank()) {
                        "${track.artist}  •  $audioFormatLabel"
                    } else {
                        track.artist
                    }
                    Text(
                        text = subtitle,
                        color = AuraColors.TextSecondary,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            // Center: Transport controls with circular ScrobblerPlayButton + seek bar
            Column(
                modifier = Modifier.weight(0.42f),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TransportIconButton(
                        icon = Icons.Rounded.Shuffle,
                        contentDescription = "Tilfeldig",
                        isActive = isShuffle,
                        onClick = onToggleShuffle,
                        modifier = Modifier.focusProperties { up = contentFocusRequester },
                    )
                    TransportIconButton(
                        icon = Icons.Rounded.SkipPrevious,
                        contentDescription = "Forrige spor",
                        isActive = false,
                        iconSize = 22.dp,
                        onClick = onPrevious,
                        modifier = Modifier.focusProperties { up = contentFocusRequester },
                    )
                    ScrobblerPlayButton(
                        isPlaying = isPlaying,
                        progress = progress,
                        onToggle = onTogglePlay,
                        size = 44.dp,
                        modifier = Modifier
                            .focusRequester(dockPlayFocusRequester)
                            .focusProperties { up = contentFocusRequester },
                    )
                    TransportIconButton(
                        icon = Icons.Rounded.SkipNext,
                        contentDescription = "Neste spor",
                        isActive = false,
                        iconSize = 22.dp,
                        onClick = onNext,
                        modifier = Modifier.focusProperties { up = contentFocusRequester },
                    )
                    TransportIconButton(
                        icon = if (repeatMode == RepeatMode.ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                        contentDescription = "Gjenta",
                        isActive = repeatMode != RepeatMode.OFF,
                        onClick = onCycleRepeat,
                        modifier = Modifier.focusProperties { up = contentFocusRequester },
                    )
                }

                Spacer(Modifier.height(6.dp))

                // Sleek interactive timeline synced with the circular scrobbler ring
                Row(
                    modifier = Modifier.fillMaxWidth(0.84f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = formatDuration(currentSec),
                        color = AuraColors.TextSecondary,
                        fontSize = 10.5.sp,
                    )
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(10.dp)
                            .pointerInput(Unit) {
                                detectTapGestures { offset ->
                                    if (size.width > 0) {
                                        onSeek((offset.x / size.width.toFloat()).coerceIn(0f, 1f))
                                    }
                                }
                            },
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(3.dp)
                                .clip(RoundedCornerShape(99.dp))
                                .background(AuraColors.ProgressTrack)
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(progress.coerceIn(0f, 1f))
                                .height(3.dp)
                                .clip(RoundedCornerShape(99.dp))
                                .background(AuraColors.Accent)
                        )
                    }
                    Text(
                        text = formatDuration(totalSec),
                        color = AuraColors.TextSecondary,
                        fontSize = 10.5.sp,
                    )
                }
            }

            // Right: Output device picker (Sonos / DAC) + Desktop/TV mode toggle
            Row(
                modifier = Modifier.weight(0.28f),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutputChipButton(
                    icon = if (isTvMode) Icons.Rounded.Tv else Icons.Rounded.DesktopWindows,
                    label = if (isTvMode) "TV" else "Desktop",
                    isAccent = isTvMode,
                    onClick = onToggleTvMode,
                    modifier = Modifier.focusProperties { up = contentFocusRequester },
                )
                Spacer(Modifier.width(8.dp))
                OutputChipButton(
                    icon = Icons.Rounded.CastConnected,
                    label = activeOutput.name,
                    isAccent = true,
                    onClick = onToggleOutputPicker,
                    modifier = Modifier.focusProperties { up = contentFocusRequester },
                )
            }
        }
    }
}

@Composable
private fun TransportIconButton(
    icon: ImageVector,
    contentDescription: String,
    isActive: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    iconSize: androidx.compose.ui.unit.Dp = 19.dp,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val isHovered by interactionSource.collectIsHoveredAsState()

    val tint = when {
        isActive || isFocused -> AuraColors.Accent
        isHovered -> AuraColors.TextPrimary
        else -> AuraColors.TextSecondary
    }

    Box(
        modifier = modifier
            .size(34.dp)
            .clip(CircleShape)
            .background(if (isFocused) AuraColors.AccentTint else if (isHovered) Color(0x14FFFFFF) else Color.Transparent)
            .then(if (isFocused) Modifier.border(1.5.dp, AuraColors.Accent, CircleShape) else Modifier)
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
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier.size(iconSize),
        )
    }
}

@Composable
private fun OutputChipButton(
    icon: ImageVector,
    label: String,
    isAccent: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val isHovered by interactionSource.collectIsHoveredAsState()
    val shape = RoundedCornerShape(8.dp)

    Row(
        modifier = modifier
            .height(34.dp)
            .clip(shape)
            .background(
                when {
                    isFocused -> AuraColors.AccentTint
                    isHovered -> AuraColors.CardSurfaceHover
                    else -> AuraColors.CardSurface.copy(alpha = 0.78f)
                }
            )
            .border(
                width = if (isFocused) 1.5.dp else 1.dp,
                color = if (isFocused) AuraColors.Accent else AuraColors.Hairline,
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
            .clickable(interactionSource = interactionSource, indication = null, onClick = onClick)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (isAccent || isFocused) AuraColors.Accent else AuraColors.TextSecondary,
            modifier = Modifier.size(16.dp),
        )
        Text(
            text = label,
            color = AuraColors.TextPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
