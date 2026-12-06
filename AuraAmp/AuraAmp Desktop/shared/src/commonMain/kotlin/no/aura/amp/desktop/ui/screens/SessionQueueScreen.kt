package no.aura.amp.desktop.ui.screens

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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import no.aura.amp.desktop.i18n.t
import no.aura.amp.desktop.model.ListenerAvatar
import no.aura.amp.desktop.model.TrackItem
import no.aura.amp.desktop.model.formatDuration
import no.aura.amp.desktop.theme.AuraColors
import no.aura.amp.desktop.ui.components.EqualizerBars
import no.aura.amp.desktop.ui.components.auraTrackContextTrigger

/**
 * Mode B – RemotePlay / Queue / Playlist Screen (faithful to reference image 2).
 *
 * - Frameless top header with large display title, live status line ("DIREKTE • SONOS & TAILSCALE"),
 *   connected device/listener avatars, and flat #FF7A00 CTA button on the right.
 * - Full-width frameless track table where the currently playing row displays its title & artist in #FF7A00
 *   and uses a horizontal #FF7A00 progress bar directly as the bottom row divider.
 */
@Composable
fun SessionQueueScreen(
    eyebrow: String,
    title: String,
    description: String,
    isLiveSession: Boolean,
    statusLabel: String,
    actionLabel: String,
    listeners: List<ListenerAvatar>,
    tracks: List<TrackItem>,
    currentTrackId: String,
    isPlaying: Boolean,
    progress: Float,
    onPrimaryAction: () -> Unit,
    onPlayTrack: (TrackItem) -> Unit,
    onToggleLike: (String) -> Unit,
    contentFocusRequester: FocusRequester,
    topCardsFocusRequester: FocusRequester,
    dockPlayFocusRequester: FocusRequester,
    railFocusRequester: FocusRequester,
    onClickArtist: (String) -> Unit = {},
    onRemoveFromQueue: ((Int) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(start = 24.dp, end = 34.dp, top = 22.dp),
    ) {
        // ---- Top Header (frameless) ----
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = eyebrow,
                    color = AuraColors.TextSecondary,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 1.0.sp,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = title,
                    style = TextStyle(
                        brush = Brush.horizontalGradient(
                            colors = listOf(
                                AuraColors.TextPrimary,
                                AuraColors.AccentSoft,
                                AuraColors.Accent,
                            )
                        ),
                        fontSize = 52.sp,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = (-1.4).sp,
                        lineHeight = 54.sp,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    text = description,
                    color = AuraColors.TextSecondary,
                    fontSize = 14.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Spacer(Modifier.width(24.dp))

            // Right side: Live status, overlapping listener/device badges, and flat #FF7A00 CTA button
            Column(
                horizontalAlignment = Alignment.End,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (isLiveSession) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(AuraColors.LiveDot)
                        )
                        Text(
                            text = t("LIVE"),
                            color = AuraColors.LiveDot,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.9.sp,
                        )
                        Text(
                            text = "•",
                            color = AuraColors.TextSecondary,
                            fontSize = 11.5.sp,
                        )
                    }
                    Text(
                        text = statusLabel,
                        color = AuraColors.TextSecondary,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.8.sp,
                    )
                }

                Spacer(Modifier.height(14.dp))

                // Overlapping avatars row
                if (listeners.isNotEmpty()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        listeners.forEachIndexed { idx, listener ->
                            Box(
                                modifier = Modifier
                                    .offset(x = (-6 * idx).dp)
                                    .size(30.dp)
                                    .clip(CircleShape)
                                    .background(listener.tint)
                                    .border(2.dp, AuraColors.BgBottom, CircleShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = listener.initials,
                                    color = AuraColors.TextPrimary,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                }

                // Flat #FF7A00 action button (zero shadow, matches reference)
                FlatAccentActionButton(
                    label = actionLabel,
                    onClick = onPrimaryAction,
                )
            }
        }

        Spacer(Modifier.height(26.dp))

        // ---- Full-width Frameless Track List ----
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 18.dp),
        ) {
            itemsIndexed(tracks, key = { _, t -> t.id }) { index, track ->
                val isCurrent = track.id == currentTrackId
                TrackRowItem(
                    indexNumber = track.number.takeIf { it > 0 } ?: (index + 1),
                    track = track,
                    isCurrent = isCurrent,
                    isPlaying = isCurrent && isPlaying,
                    progress = if (isCurrent) progress else 0f,
                    onPlay = { onPlayTrack(track) },
                    onToggleLike = { onToggleLike(track.id) },
                    onClickArtist = { onClickArtist(track.artist) },
                    onRemove = onRemoveFromQueue?.let { rm -> { rm(index) } },
                    modifier = Modifier
                        .then(if (index == 0) Modifier.focusRequester(contentFocusRequester) else Modifier)
                        .focusProperties {
                            if (index == 0) up = topCardsFocusRequester
                            if (index == tracks.lastIndex) down = dockPlayFocusRequester
                            left = railFocusRequester
                        },
                )
            }
        }
    }
}

@Composable
private fun FlatAccentActionButton(
    label: String,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val isHovered by interactionSource.collectIsHoveredAsState()
    val shape = RoundedCornerShape(99.dp)

    Box(
        modifier = Modifier
            .height(38.dp)
            .clip(shape)
            .background(if (isHovered || isFocused) Color(0xFFFF8C24) else AuraColors.Accent)
            .then(if (isFocused) Modifier.border(2.dp, AuraColors.TextPrimary, shape) else Modifier)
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
            .padding(horizontal = 22.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = Color.White,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

/**
 * Frameless track list row.
 * When [isCurrent] is true:
 *  - Title & artist are highlighted in #FF7A00
 *  - Animated #FF7A00 equalizer appears beside duration
 *  - A horizontal #FF7A00 progress bar acts directly as the row's bottom divider line!
 */
@Composable
fun TrackRowItem(
    indexNumber: Int,
    track: TrackItem,
    isCurrent: Boolean,
    isPlaying: Boolean,
    progress: Float,
    onPlay: () -> Unit,
    onToggleLike: () -> Unit,
    onClickArtist: (() -> Unit)? = null,
    onRemove: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val isHovered by interactionSource.collectIsHoveredAsState()
    var contextMenuOpen by remember { mutableStateOf(false) }

    val rowBg = when {
        isFocused -> AuraColors.AccentTint
        isHovered -> Color(0x0AFFFFFF)
        else -> Color.Transparent
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(rowBg)
            .then(if (isFocused) Modifier.border(1.5.dp, AuraColors.Accent, RoundedCornerShape(4.dp)) else Modifier)
            .auraTrackContextTrigger { contextMenuOpen = true }
            .hoverable(interactionSource)
            .focusable(interactionSource = interactionSource)
            .onKeyEvent { event ->
                if (event.type == KeyEventType.KeyDown &&
                    (event.key == Key.Enter || event.key == Key.DirectionCenter)
                ) {
                    onPlay()
                    true
                } else {
                    false
                }
            }
            .clickable(interactionSource = interactionSource, indication = null, onClick = onPlay),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(54.dp)
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Track number
            Text(
                text = indexNumber.toString(),
                color = if (isCurrent) AuraColors.Accent else AuraColors.TextSecondary,
                fontSize = 13.5.sp,
                fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal,
                modifier = Modifier.width(34.dp),
            )

            // Title
            Text(
                text = track.title,
                color = if (isCurrent) AuraColors.Accent else AuraColors.TextPrimary,
                fontSize = 15.sp,
                fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(0.38f),
            )

            // Artist (clickable to jump to ArtistShowcase)
            Text(
                text = track.artist,
                color = if (isCurrent) AuraColors.Accent.copy(alpha = 0.88f) else AuraColors.TextSecondary,
                fontSize = 14.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(0.36f)
                    .then(if (onClickArtist != null) Modifier.clickable(onClick = onClickArtist) else Modifier),
            )

            // Live equalizer on the active row
            Box(
                modifier = Modifier.width(36.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (isCurrent) {
                    EqualizerBars(isPlaying = isPlaying, color = AuraColors.Accent, height = 14.dp)
                }
            }

            // Duration
            Text(
                text = formatDuration(track.durationSec),
                color = if (isCurrent) AuraColors.TextPrimary else AuraColors.TextSecondary,
                fontSize = 13.5.sp,
                modifier = Modifier.width(64.dp),
            )

            // Heart + like count
            Row(
                modifier = Modifier
                    .width(66.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .clickable(onClick = onToggleLike)
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.End,
            ) {
                Icon(
                    imageVector = if (track.isLiked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                    contentDescription = "Lik spor",
                    tint = if (track.isLiked) AuraColors.Accent else AuraColors.TextSecondary.copy(alpha = 0.6f),
                    modifier = Modifier.size(15.dp),
                )
                if (track.likesCount > 0) {
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = track.likesCount.toString(),
                        color = if (track.isLiked) AuraColors.Accent else AuraColors.TextSecondary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }

            Spacer(Modifier.width(4.dp))
            no.aura.amp.desktop.ui.components.TrackContextMenuButton(
                track = track,
                expandedExternal = contextMenuOpen,
                onDismissExternal = { contextMenuOpen = false },
            )

            if (onRemove != null && isHovered) {
                Spacer(Modifier.width(6.dp))
                Box(
                    modifier = Modifier
                        .size(24.dp)
                        .clip(CircleShape)
                        .background(Color(0x1EFFFFFF))
                        .clickable(onClick = onRemove),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Fjern fra kø",
                        tint = AuraColors.TextSecondary,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
        }

        // Signature divider: horizontal #FF7A00 progress bar on the active row, subtle hairline on others
        if (isCurrent) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.5.dp)
                    .background(AuraColors.ProgressTrack.copy(alpha = 0.65f)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(progress.coerceIn(0f, 1f))
                        .height(2.5.dp)
                        .background(AuraColors.Accent)
                )
            }
        } else {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(AuraColors.Hairline)
            )
        }
    }
}
