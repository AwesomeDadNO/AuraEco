package no.aura.amp.desktop.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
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
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.automirrored.rounded.VolumeDown
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.CastConnected
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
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
import no.aura.amp.desktop.i18n.t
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
    onToggleLikeCurrent: () -> Unit = {},
    onToggleEqualizer: () -> Unit = {},
    isEqualizerActive: Boolean = false,
    isEqualizerOpen: Boolean = false,
    onToggleQuickPlaylistPicker: () -> Unit = {},
    isPlaylistPickerOpen: Boolean = false,
    onToggleQueuePanel: () -> Unit = {},
    isQueueOpen: Boolean = false,
    volume: Float = 0.85f,
    isMuted: Boolean = false,
    onSetVolume: (Float) -> Unit = {},
    onToggleMute: () -> Unit = {},
    onClickArtist: (String) -> Unit = {},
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
            .height(if (isTvMode) 62.dp else 82.dp)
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
                .padding(horizontal = if (isTvMode) 14.dp else 20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Left: Square cover + track title & artist
            Row(
                modifier = Modifier.weight(if (isTvMode) 0.30f else 0.28f),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AuraArtworkImage(
                    imageUrl = track.coverUrl,
                    palette = track.artwork,
                    contentDescription = track.title,
                    modifier = Modifier
                        .size(if (isTvMode) 38.dp else 48.dp)
                        .clip(RoundedCornerShape(6.dp)),
                )
                Spacer(Modifier.width(if (isTvMode) 10.dp else 13.dp))
                Column(modifier = Modifier.weight(1f, fill = false)) {
                    Text(
                        text = track.title,
                        color = AuraColors.TextPrimary,
                        fontSize = if (isTvMode) 12.5.sp else 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(1.dp))
                    val subtitle = if (audioFormatLabel.isNotBlank()) {
                        "${track.artist}  •  $audioFormatLabel"
                    } else {
                        track.artist
                    }
                    Text(
                        text = subtitle,
                        color = AuraColors.TextSecondary,
                        fontSize = if (isTvMode) 10.5.sp else 12.sp,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        modifier = if (isTvMode) Modifier else Modifier.clickable { onClickArtist(track.artist) },
                    )
                }
                Spacer(Modifier.width(6.dp))
                // Like heart right beside track title & artist on the left side (non-D-pad focusable on TV)
                TransportIconButton(
                    icon = if (track.isLiked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                    contentDescription = if (track.isLiked) t("Remove from Favorites") else t("Add to Favorites"),
                    isActive = track.isLiked,
                    iconSize = if (isTvMode) 16.dp else 18.dp,
                    allowFocus = !isTvMode,
                    onClick = onToggleLikeCurrent,
                    modifier = Modifier.focusProperties { up = contentFocusRequester },
                )
            }

            // Center: Transport controls with circular ScrobblerPlayButton + seek bar
            // On TV: strictly 3 D-pad focus stops: [Previous] <-> [Play/Pause] <-> [Next]
            Column(
                modifier = Modifier.weight(if (isTvMode) 0.42f else 0.38f),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(if (isTvMode) 10.dp else 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (!isTvMode) {
                        TransportIconButton(
                            icon = Icons.Rounded.Shuffle,
                            contentDescription = t("Shuffle"),
                            isActive = isShuffle,
                            onClick = onToggleShuffle,
                            modifier = Modifier.focusProperties { up = contentFocusRequester },
                        )
                    }
                    TransportIconButton(
                        icon = Icons.Rounded.SkipPrevious,
                        contentDescription = t("Previous"),
                        isActive = false,
                        iconSize = if (isTvMode) 20.dp else 22.dp,
                        onClick = onPrevious,
                        modifier = Modifier.focusProperties {
                            up = contentFocusRequester
                            if (isTvMode) right = dockPlayFocusRequester
                        },
                    )
                    ScrobblerPlayButton(
                        isPlaying = isPlaying,
                        progress = progress,
                        onToggle = onTogglePlay,
                        size = if (isTvMode) 36.dp else 44.dp,
                        modifier = Modifier
                            .focusRequester(dockPlayFocusRequester)
                            .focusProperties { up = contentFocusRequester },
                    )
                    TransportIconButton(
                        icon = Icons.Rounded.SkipNext,
                        contentDescription = t("Next"),
                        isActive = false,
                        iconSize = if (isTvMode) 20.dp else 22.dp,
                        onClick = onNext,
                        modifier = Modifier.focusProperties {
                            up = contentFocusRequester
                            if (isTvMode) left = dockPlayFocusRequester
                        },
                    )
                    if (isTvMode) {
                        TransportIconButton(
                            icon = if (repeatMode == RepeatMode.ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                            contentDescription = t("Repeat"),
                            isActive = repeatMode != RepeatMode.OFF,
                            iconSize = 20.dp,
                            allowFocus = true,
                            onClick = onCycleRepeat,
                            modifier = Modifier.focusProperties {
                                up = contentFocusRequester
                                left = dockPlayFocusRequester
                            },
                        )
                        TransportIconButton(
                            icon = Icons.Rounded.Shuffle,
                            contentDescription = t("Shuffle"),
                            isActive = isShuffle,
                            iconSize = 20.dp,
                            allowFocus = true,
                            onClick = onToggleShuffle,
                            modifier = Modifier.focusProperties {
                                up = contentFocusRequester
                                right = dockPlayFocusRequester
                            },
                        )
                    } else {
                        TransportIconButton(
                            icon = if (repeatMode == RepeatMode.ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                            contentDescription = t("Repeat"),
                            isActive = repeatMode != RepeatMode.OFF,
                            onClick = onCycleRepeat,
                            modifier = Modifier.focusProperties { up = contentFocusRequester },
                        )
                    }
                }

                Spacer(Modifier.height(if (isTvMode) 3.dp else 6.dp))

                // Sleek interactive timeline synced with the circular scrobbler ring
                Row(
                    modifier = Modifier.fillMaxWidth(0.86f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = formatDuration(currentSec),
                        color = AuraColors.TextSecondary,
                        fontSize = if (isTvMode) 9.5.sp else 10.5.sp,
                        maxLines = 1,
                        softWrap = false,
                    )
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(if (isTvMode) 8.dp else 10.dp)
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
                        fontSize = if (isTvMode) 9.5.sp else 10.5.sp,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }

            // Right: Desktop Volume Rocker + Equalizer, Add to Playlist, Queue, and Output/Cast controls
            // On TV: non-focusable status icons so D-pad stays strictly locked to [Prev <-> Play <-> Next]
            Row(
                modifier = Modifier.weight(if (isTvMode) 0.28f else 0.34f),
                horizontalArrangement = Arrangement.spacedBy(if (isTvMode) 4.dp else 6.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!isTvMode) {
                    DesktopVolumeRocker(
                        volume = volume,
                        isMuted = isMuted,
                        onSetVolume = onSetVolume,
                        onToggleMute = onToggleMute,
                    )
                    Spacer(Modifier.width(4.dp))
                }
                TransportIconButton(
                    icon = Icons.Rounded.Equalizer,
                    contentDescription = "Equalizer (EQ)",
                    isActive = isEqualizerOpen || isEqualizerActive,
                    iconSize = if (isTvMode) 18.dp else 20.dp,
                    allowFocus = !isTvMode,
                    onClick = onToggleEqualizer,
                    modifier = Modifier.focusProperties { up = contentFocusRequester },
                )
                TransportIconButton(
                    icon = Icons.AutoMirrored.Rounded.PlaylistAdd,
                    contentDescription = t("Add to Playlist"),
                    isActive = isPlaylistPickerOpen,
                    iconSize = if (isTvMode) 18.dp else 21.dp,
                    allowFocus = !isTvMode,
                    onClick = onToggleQuickPlaylistPicker,
                    modifier = Modifier.focusProperties { up = contentFocusRequester },
                )
                TransportIconButton(
                    icon = Icons.AutoMirrored.Rounded.QueueMusic,
                    contentDescription = t("Queue"),
                    isActive = isQueueOpen,
                    iconSize = if (isTvMode) 18.dp else 21.dp,
                    allowFocus = !isTvMode,
                    onClick = onToggleQueuePanel,
                    modifier = Modifier.focusProperties { up = contentFocusRequester },
                )
                if (activeOutput.isRemoteAuraPlay) {
                    OutputChipButton(
                        icon = Icons.Rounded.CastConnected,
                        label = activeOutput.name,
                        isAccent = true,
                        allowFocus = !isTvMode,
                        onClick = onToggleOutputPicker,
                        modifier = Modifier.focusProperties { up = contentFocusRequester },
                    )
                } else {
                    TransportIconButton(
                        icon = Icons.Rounded.CastConnected,
                        contentDescription = "${t("Audio Output")} (${activeOutput.name})",
                        isActive = false,
                        iconSize = if (isTvMode) 18.dp else 20.dp,
                        allowFocus = !isTvMode,
                        onClick = onToggleOutputPicker,
                        modifier = Modifier.focusProperties { up = contentFocusRequester },
                    )
                }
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
    allowFocus: Boolean = true,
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
            .then(if (isFocused) Modifier.border(2.dp, AuraColors.Accent, CircleShape) else Modifier)
            .hoverable(interactionSource)
            .then(
                if (allowFocus) {
                    Modifier
                        .focusable(interactionSource = interactionSource)
                        .onKeyEvent { event ->
                            if (event.type == KeyEventType.KeyUp &&
                                (event.key == Key.Enter || event.key == Key.DirectionCenter || event.key == Key.NumPadEnter)
                            ) {
                                onClick()
                                true
                            } else {
                                false
                            }
                        }
                        .clickable(interactionSource = interactionSource, indication = null, onClick = onClick)
                } else {
                    Modifier.clickable(onClick = onClick)
                }
            ),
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
    allowFocus: Boolean = true,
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
                width = if (isFocused) 2.dp else 1.dp,
                color = if (isFocused) AuraColors.Accent else AuraColors.Hairline,
                shape = shape,
            )
            .hoverable(interactionSource)
            .then(
                if (allowFocus) {
                    Modifier
                        .focusable(interactionSource = interactionSource)
                        .onKeyEvent { event ->
                            if (event.type == KeyEventType.KeyUp &&
                                (event.key == Key.Enter || event.key == Key.DirectionCenter || event.key == Key.NumPadEnter)
                            ) {
                                onClick()
                                true
                            } else {
                                false
                            }
                        }
                        .clickable(interactionSource = interactionSource, indication = null, onClick = onClick)
                } else {
                    Modifier.clickable(onClick = onClick)
                }
            )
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
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun DesktopVolumeRocker(
    volume: Float,
    isMuted: Boolean,
    onSetVolume: (Float) -> Unit,
    onToggleMute: () -> Unit,
) {
    val effectiveVol = if (isMuted) 0f else volume.coerceIn(0f, 1f)
    val volIcon = when {
        effectiveVol <= 0.001f -> Icons.AutoMirrored.Rounded.VolumeOff
        effectiveVol < 0.5f -> Icons.AutoMirrored.Rounded.VolumeDown
        else -> Icons.AutoMirrored.Rounded.VolumeUp
    }
    val interactionSource = remember { MutableInteractionSource() }
    val isHovered by interactionSource.collectIsHoveredAsState()

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        modifier = Modifier.hoverable(interactionSource),
    ) {
        TransportIconButton(
            icon = volIcon,
            contentDescription = if (isMuted) t("Unmute") else t("Mute"),
            isActive = isMuted,
            iconSize = 19.dp,
            onClick = onToggleMute,
        )
        Box(
            modifier = Modifier
                .width(86.dp)
                .height(22.dp)
                .pointerInput(Unit) {
                    detectTapGestures { offset ->
                        if (size.width > 0) {
                            onSetVolume((offset.x / size.width.toFloat()).coerceIn(0f, 1f))
                        }
                    }
                }
                .pointerInput(Unit) {
                    detectHorizontalDragGestures { change, _ ->
                        change.consume()
                        if (size.width > 0) {
                            onSetVolume((change.position.x / size.width.toFloat()).coerceIn(0f, 1f))
                        }
                    }
                },
            contentAlignment = Alignment.CenterStart,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(if (isHovered) 5.dp else 4.dp)
                    .clip(RoundedCornerShape(99.dp))
                    .background(AuraColors.ProgressTrack)
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth(effectiveVol)
                    .height(if (isHovered) 5.dp else 4.dp)
                    .clip(RoundedCornerShape(99.dp))
                    .background(if (isMuted) AuraColors.TextMuted else AuraColors.Accent)
            )
        }
        Text(
            text = "${(effectiveVol * 100f).roundToInt()}%",
            color = if (isHovered) AuraColors.TextPrimary else AuraColors.TextMuted,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.width(30.dp),
        )
    }
}
