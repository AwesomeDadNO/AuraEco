package com.aura.amp.ui.components

import com.aura.amp.i18n.tr

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.widget.Toast
import coil.compose.AsyncImage
import com.aura.amp.data.FollowManager
import com.aura.amp.data.DownloadManager
import com.aura.amp.data.PlaylistManager
import com.aura.amp.data.UserPreferences
import com.aura.amp.repository.AmcManager
import com.aura.amp.player.AudioPlayerManager
import kotlinx.coroutines.launch
import com.aura.amp.ui.model.Track
import com.aura.amp.ui.theme.*

@Composable
fun TrackContextMenuSheet(
    track: Track,
    onDismiss: () -> Unit,
    onOpenInfo: () -> Unit,
    onOpenArtist: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val isLiked = remember(track.id) { PlaylistManager.isLiked(track.id) }
    val followedArtists by FollowManager.followedArtists.collectAsState()
    val isFollowingArtist = followedArtists.any { it.name.equals(track.artist, ignoreCase = true) }
    val userPlaylists by PlaylistManager.userPlaylists.collectAsState()
    var showPlaylistPicker by remember { mutableStateOf(false) }
    val requestNotifications = rememberNotificationPermissionRequest()
    val downloadedIds by DownloadManager.downloaded.collectAsState()
    val downloadQueue by DownloadManager.queue.collectAsState()
    val downloadProgress by DownloadManager.progress.collectAsState()
    val singleIds by DownloadManager.singles.collectAsState()
    val offlineCollections by DownloadManager.collections.collectAsState()
    val isDownloaded = track.id in downloadedIds
    val isQueued = track.id in downloadQueue
    val viaCollections = offlineCollections.values.filter { track.id in it.trackIds }
    val scrollState = rememberScrollState()
    val fromPlaylistId by ContextMenuNavigator.playlistId.collectAsState()
    val fromPlaylist = userPlaylists.firstOrNull { it.id == fromPlaylistId }
    val isLocal = track.origin == "local" && track.id.startsWith("local:")
    var showEditor by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }

    if (showEditor) {
        LocalTrackEditorDialog(
            track = com.aura.amp.data.LocalAudioManager.track(track.id) ?: track,
            onDismiss = { showEditor = false },
            onSaved = { saved -> AudioPlayerManager.refreshTrack(saved); onDismiss() },
        )
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            containerColor = AuraCard,
            title = { Text(tr("Delete from device?"), color = AuraTextPrimary, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "\"${track.title}\" is removed from AURA AMP, all playlists and Liked Songs. " +
                        tr("The original file you imported it from is not touched."),
                    color = AuraTextSecondary,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    deleteLocalTrack(context, track)
                    confirmDelete = false
                    Toast.makeText(context, tr("Deleted \"%s\"", track.title), Toast.LENGTH_SHORT).show()
                    onDismiss()
                }) { Text(tr("Delete"), color = Color(0xFFE74C3C), fontWeight = FontWeight.Bold) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(tr("Cancel"), color = AuraTextSecondary) } },
        )
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0x80000000))
            .clickable { onDismiss() },
        contentAlignment = Alignment.BottomCenter
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.5f) // Halfway up the screen!
                .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                .border(1.dp, AuraBorderGlass, RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                .clickable(enabled = false) { },
            color = AuraCard // #242424
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(scrollState)
                    .padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Drag handle bar
                Box(
                    modifier = Modifier
                        .width(40.dp)
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(AuraTextSecondary)
                        .align(Alignment.CenterHorizontally)
                )

                Spacer(modifier = Modifier.height(4.dp))

                // Track header
                Row(
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (track.coverUrl.isNotBlank()) {
                        AsyncImage(
                            model = track.coverUrl,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(50.dp)
                                .clip(RoundedCornerShape(12.dp))
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .size(50.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(AuraOrangeAccent),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("🎵", fontSize = 22.sp)
                        }
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(track.title, style = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary), maxLines = 1)
                        Text(track.artist, style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary), maxLines = 1)
                    }
                }

                HorizontalDivider(color = AuraBorderGlass, thickness = 1.dp)

                if (fromPlaylist != null) {
                    ContextMenuItem(icon = Icons.Default.PlaylistRemove, label = tr("Remove from \"%s\"", fromPlaylist.name)) {
                        PlaylistManager.removeTrackFromPlaylist(context, fromPlaylist.id, track.id)
                        Toast.makeText(context, tr("Removed from %s", fromPlaylist.name), Toast.LENGTH_SHORT).show()
                        onDismiss()
                    }
                }
                if (isLocal) {
                    ContextMenuItem(icon = Icons.Default.Edit, label = tr("Edit song info, art & lyrics")) { showEditor = true }
                    ContextMenuItem(icon = Icons.Default.DeleteForever, label = tr("Delete from device")) { confirmDelete = true }
                }

                ContextMenuItem(
                    icon = if (isLiked) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                    label = if (isLiked) tr("Remove from Liked Songs") else tr("Add to Liked Songs")
                ) {
                    PlaylistManager.toggleLike(context, track)
                    onDismiss()
                }
                if (!track.isAlbum && track.origin != "local" && track.id.isNotBlank() &&
                    (track.origin == "deezer" || track.streamUrl.isNotBlank())) {
                    val pct = downloadProgress[track.id]?.let { " ${(it * 100).toInt()}%" } ?: ""
                    ContextMenuItem(
                        icon = when {
                            isDownloaded -> Icons.Default.DownloadDone
                            isQueued -> Icons.Default.Downloading
                            else -> Icons.Default.Download
                        },
                        label = when {
                            isQueued && track.id in singleIds -> tr("Downloading…%s (tap to cancel)", pct)
                            isQueued -> "Downloading…$pct"
                            isDownloaded && track.id in singleIds -> tr("Downloaded ✓ — Remove Download")
                            isDownloaded -> "Downloaded ✓ (via ${viaCollections.firstOrNull()?.name ?: "collection"})"
                            else -> tr("Download Song for Offline")
                        }
                    ) {
                        when {
                            track.id in singleIds -> {
                                // Cancel / remove a song downloaded on its own. Songs that are also part of an
                                // offline album/playlist stay, since that switch still wants them.
                                DownloadManager.removeSingle(context, track.id)
                                val kept = viaCollections.isNotEmpty()
                                Toast.makeText(
                                    context,
                                    if (kept) tr("Kept offline — it's part of \"%s\"", viaCollections.first().name)
                                    else if (isDownloaded) tr("Removed download") else tr("Download cancelled"),
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                            isDownloaded || isQueued -> Toast.makeText(
                                context,
                                "Part of \"${viaCollections.firstOrNull()?.name ?: tr("an offline collection")}\" — turn off its Download switch to remove",
                                Toast.LENGTH_LONG
                            ).show()
                            else -> {
                                requestNotifications()
                                DownloadManager.downloadSingle(context, track)
                                Toast.makeText(context, tr("Downloading \"%s\" in the background", track.title), Toast.LENGTH_SHORT).show()
                            }
                        }
                        onDismiss()
                    }
                }
                ContextMenuItem(icon = Icons.Default.PlaylistAdd, label = tr("Add to Playlist")) {
                    showPlaylistPicker = !showPlaylistPicker
                }
                if (showPlaylistPicker) {
                    userPlaylists.forEach { pl ->
                        ContextMenuItem(icon = Icons.Default.QueueMusic, label = "   ${pl.name}") {
                            PlaylistManager.addTrackToPlaylist(context, pl.id, track)
                            onDismiss()
                        }
                    }
                    ContextMenuItem(icon = Icons.Default.Add, label = tr("   New playlist")) {
                        val pl = PlaylistManager.createPlaylist(context, "New Playlist")
                        PlaylistManager.addTrackToPlaylist(context, pl.id, track)
                        onDismiss()
                    }
                    HorizontalDivider(color = AuraBorderGlass, thickness = 1.dp)
                }
                ContextMenuItem(icon = Icons.Default.QueueMusic, label = tr("Add to Queue")) {
                    AudioPlayerManager.addToQueue(track, context)
                    onDismiss()
                }
                ContextMenuItem(icon = Icons.Default.SkipNext, label = tr("Play Next")) {
                    AudioPlayerManager.playNext(track, context)
                    onDismiss()
                }
                ContextMenuItem(icon = Icons.Default.CloudDownload, label = tr("Add to AuraMusic Server")) {
                    if (UserPreferences.isAmcConnected(context)) {
                        Toast.makeText(context, tr("Looking up the release on AMC …"), Toast.LENGTH_SHORT).show()
                        scope.launch {
                            val q1 = if (track.album.isNotBlank()) "${track.artist} ${track.album}" else "${track.artist} ${track.title}"
                            var searchRes = AmcManager.searchMusic(context, q1)
                            var relId = searchRes.discoverItems.firstOrNull { it.releaseId.isNotBlank() }?.releaseId

                            if (relId == null && track.album.isNotBlank()) {
                                searchRes = AmcManager.searchMusic(context, "${track.artist} ${track.title}")
                                relId = searchRes.discoverItems.firstOrNull { it.releaseId.isNotBlank() }?.releaseId
                            }

                            if (relId == null) {
                                searchRes = AmcManager.searchMusic(context, track.title)
                                relId = searchRes.discoverItems.firstOrNull { it.releaseId.isNotBlank() }?.releaseId
                            }

                            if (relId != null) {
                                val dlRes = AmcManager.startDownload(context, relId)
                                if (dlRes.isSuccess) {
                                    Toast.makeText(context, tr("Added to downloads on AMC: %s", track.title), Toast.LENGTH_SHORT).show()
                                    com.aura.amp.data.AuraNotificationManager.postNotification(
                                        context = context,
                                        title = tr("Download started on AMC ☁️"),
                                        message = tr("Downloading “%s” by %s to the server.", track.title, track.artist),
                                        iconEmoji = "☁️"
                                    )
                                } else {
                                    Toast.makeText(context, dlRes.exceptionOrNull()?.message ?: tr("Download failed"), Toast.LENGTH_SHORT).show()
                                }
                            } else {
                                Toast.makeText(context, tr("Could not find the release for %s on AMC", track.title), Toast.LENGTH_SHORT).show()
                            }
                        }
                    } else {
                        Toast.makeText(context, tr("Connect AuraCore in Settings to download to the server"), Toast.LENGTH_LONG).show()
                    }
                    onDismiss()
                }
                ContextMenuItem(
                    icon = if (isFollowingArtist) Icons.Default.PersonRemove else Icons.Default.PersonAdd,
                    label = if (isFollowingArtist) "Unfollow ${track.artist}" else "Follow ${track.artist}"
                ) {
                    FollowManager.toggleFollow(context, track.artist, track.coverUrl)
                }
                ContextMenuItem(icon = Icons.Default.Person, label = tr("Go to Artist (%s)", track.artist)) {
                    onDismiss()
                    onOpenArtist()
                }
                ContextMenuItem(icon = Icons.Default.Info, label = tr("Track Information")) {
                    onDismiss()
                    onOpenInfo()
                }
            }
        }
    }
}

/**
 * Delete a local song everywhere. If it is playing, move on to the next song (or pause when there is none),
 * then take it out of the queue.
 */
fun deleteLocalTrack(context: android.content.Context, track: Track) {
    if (AudioPlayerManager.currentTrack.value?.id == track.id) {
        AudioPlayerManager.next()
        if (AudioPlayerManager.currentTrack.value?.id == track.id) AudioPlayerManager.pause()
    }
    AudioPlayerManager.dropTrack(track.id)
    com.aura.amp.data.LocalAudioManager.remove(context, track.id)
}

@Composable
fun ContextMenuItem(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable { onClick() }
            .padding(vertical = 12.dp, horizontal = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(imageVector = icon, contentDescription = null, tint = AuraOrangeAccent, modifier = Modifier.size(22.dp))
        Text(text = label, style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium, color = AuraTextPrimary))
    }
}
