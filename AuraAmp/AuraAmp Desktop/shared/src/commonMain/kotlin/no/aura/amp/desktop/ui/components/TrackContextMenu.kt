package no.aura.amp.desktop.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import no.aura.amp.desktop.core.UserPlaylist
import no.aura.amp.desktop.i18n.t
import no.aura.amp.desktop.model.TrackItem
import no.aura.amp.desktop.theme.AuraColors

data class AuraTrackContextActions(
    val onAddToQueue: (TrackItem) -> Unit,
    val onToggleFavorite: (TrackItem) -> Unit,
    val playlists: List<UserPlaylist>,
    val onAddToPlaylist: (playlistId: String, track: TrackItem) -> Unit,
    val onCreatePlaylistAndAdd: (name: String, track: TrackItem) -> Unit,
    val onViewArtist: (String) -> Unit,
    val isArtistFollowed: (String) -> Boolean,
    val onToggleFollowArtist: (artistName: String, coverUrl: String) -> Unit,
    val onEditLocalMetadata: ((TrackItem) -> Unit)? = null,
)

val LocalAuraTrackContextActions = compositionLocalOf<AuraTrackContextActions?> { null }

/**
 * Attaches Desktop right-click (secondary mouse button) and TV Menu key trigger to any track row.
 */
fun Modifier.auraTrackContextTrigger(onOpenMenu: () -> Unit): Modifier = this
    .pointerInput(onOpenMenu) {
        awaitPointerEventScope {
            while (true) {
                val ev = awaitPointerEvent()
                if (ev.type == PointerEventType.Press && ev.buttons.isSecondaryPressed) {
                    ev.changes.forEach { it.consume() }
                    onOpenMenu()
                }
            }
        }
    }
    .onPreviewKeyEvent { ev ->
        if (ev.type == KeyEventType.KeyDown && ev.key == Key.Menu) {
            onOpenMenu()
            true
        } else {
            false
        }
    }

@Composable
fun TrackContextMenuButton(
    track: TrackItem,
    expandedExternal: Boolean = false,
    onDismissExternal: () -> Unit = {},
    isTvMode: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val actions = LocalAuraTrackContextActions.current ?: return
    var buttonExpanded by remember { mutableStateOf(false) }
    var showPlaylists by remember { mutableStateOf(false) }
    val expanded = buttonExpanded || expandedExternal

    fun closeAll() {
        buttonExpanded = false
        showPlaylists = false
        onDismissExternal()
    }

    Box(modifier = modifier) {
        Box(
            modifier = Modifier
                .size(28.dp)
                .auraTvFocusable(
                    isTvMode = isTvMode,
                    shape = CircleShape,
                    focusScale = 1.12f,
                    onClick = { buttonExpanded = true },
                )
                .clip(CircleShape)
                .clickable { buttonExpanded = true },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.MoreVert,
                contentDescription = t("More options"),
                tint = AuraColors.TextSecondary,
                modifier = Modifier.size(18.dp),
            )
        }

        DropdownMenu(
            expanded = expanded,
            onDismissRequest = ::closeAll,
            modifier = Modifier
                .background(Color(0xF515191A))
                .border(1.dp, AuraColors.Hairline, RoundedCornerShape(10.dp)),
        ) {
            if (!showPlaylists) {
                ContextItem(
                    icon = Icons.AutoMirrored.Rounded.PlaylistAdd,
                    label = t("Add to Queue"),
                    onClick = {
                        actions.onAddToQueue(track)
                        closeAll()
                    },
                )
                ContextItem(
                    icon = if (track.isLiked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                    label = if (track.isLiked) t("Remove from Favorites") else t("Add to Favorites"),
                    accent = track.isLiked,
                    onClick = {
                        actions.onToggleFavorite(track)
                        closeAll()
                    },
                )
                ContextItem(
                    icon = Icons.Rounded.QueueMusic,
                    label = t("Add to Playlist"),
                    onClick = { showPlaylists = true },
                )
                if (track.artist.isNotBlank()) {
                    val followed = actions.isArtistFollowed(track.artist)
                    ContextItem(
                        icon = Icons.Rounded.Person,
                        label = t("View Artist"),
                        onClick = {
                            actions.onViewArtist(track.artist)
                            closeAll()
                        },
                    )
                    ContextItem(
                        icon = if (followed) Icons.Rounded.Check else Icons.Rounded.PersonAdd,
                        label = if (followed) t("Unfollow Artist") else t("Follow Artist"),
                        accent = followed,
                        onClick = {
                            actions.onToggleFollowArtist(track.artist, track.coverUrl)
                            closeAll()
                        },
                    )
                }
                val isLocal = track.origin == "local" || track.localPath.isNotBlank() || track.id.startsWith("local:")
                if (isLocal && actions.onEditLocalMetadata != null) {
                    HorizontalDivider(color = AuraColors.Hairline)
                    ContextItem(
                        icon = Icons.Rounded.Edit,
                        label = t("Edit Metadata"),
                        onClick = {
                            val openEditor = actions.onEditLocalMetadata
                            closeAll()
                            openEditor(track)
                        },
                    )
                }
            } else {
                DropdownMenuItem(
                    text = { Text("← ${t("Back")}", color = AuraColors.TextSecondary, fontSize = 12.5.sp) },
                    onClick = { showPlaylists = false },
                )
                HorizontalDivider(color = AuraColors.Hairline)
                if (actions.playlists.isEmpty()) {
                    ContextItem(
                        icon = Icons.Rounded.QueueMusic,
                        label = "+ ${t("Create Playlist & Add")}",
                        accent = true,
                        onClick = {
                            actions.onCreatePlaylistAndAdd(t("My Playlist"), track)
                            closeAll()
                        },
                    )
                } else {
                    actions.playlists.forEach { pl ->
                        ContextItem(
                            icon = Icons.Rounded.QueueMusic,
                            label = pl.name,
                            onClick = {
                                actions.onAddToPlaylist(pl.id, track)
                                closeAll()
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ContextItem(
    icon: ImageVector,
    label: String,
    accent: Boolean = false,
    onClick: () -> Unit,
) {
    DropdownMenuItem(
        leadingIcon = {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (accent) AuraColors.Accent else AuraColors.TextSecondary,
                modifier = Modifier.size(18.dp),
            )
        },
        text = {
            Text(
                text = label,
                color = if (accent) AuraColors.Accent else AuraColors.TextPrimary,
                fontSize = 13.5.sp,
                fontWeight = if (accent) FontWeight.SemiBold else FontWeight.Normal,
            )
        },
        onClick = onClick,
    )
}

@Composable
fun LocalMetadataEditorDialog(
    track: TrackItem,
    onSave: (title: String, artist: String, album: String) -> Unit,
    onDismiss: () -> Unit,
) {
    var title by remember(track.id) { mutableStateOf(track.title) }
    var artist by remember(track.id) { mutableStateOf(track.artist) }
    var album by remember(track.id) { mutableStateOf(track.album) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.72f))
            .clickable(onClick = onDismiss),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .width(420.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0xFF141819))
                .border(1.dp, AuraColors.AccentBorder, RoundedCornerShape(16.dp))
                .clickable(enabled = false) {}
                .padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = t("Edit Metadata"),
                color = AuraColors.TextPrimary,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
            )
            if (track.localPath.isNotBlank()) {
                Text(
                    text = track.localPath.substringAfterLast('/'),
                    color = AuraColors.TextMuted,
                    fontSize = 11.5.sp,
                    maxLines = 1,
                )
            }
            MetadataField(label = t("Title"), value = title, onValueChange = { title = it })
            MetadataField(label = t("Artist"), value = artist, onValueChange = { artist = it })
            MetadataField(label = t("Album"), value = album, onValueChange = { album = it })

            Spacer(Modifier.height(4.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color.White.copy(alpha = 0.08f))
                        .clickable(onClick = onDismiss)
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                ) {
                    Text(t("Cancel"), color = AuraColors.TextSecondary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                }
                Spacer(Modifier.width(10.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(AuraColors.Accent)
                        .clickable {
                            onSave(title.trim().ifBlank { track.title }, artist.trim().ifBlank { track.artist }, album.trim())
                        }
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    Text(t("Save"), color = Color(0xFF140902), fontSize = 13.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
private fun MetadataField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, color = AuraColors.TextSecondary, fontSize = 12.sp, fontWeight = FontWeight.Medium)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(38.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(Color.White.copy(alpha = 0.06f))
                .border(1.dp, AuraColors.Hairline, RoundedCornerShape(8.dp))
                .padding(horizontal = 12.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            BasicTextField(
                value = value,
                onValueChange = { onValueChange(it.take(200)) },
                singleLine = true,
                textStyle = TextStyle(color = AuraColors.TextPrimary, fontSize = 14.sp),
                cursorBrush = SolidColor(AuraColors.Accent),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
