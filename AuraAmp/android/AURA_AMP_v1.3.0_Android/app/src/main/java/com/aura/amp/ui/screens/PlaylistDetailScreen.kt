package com.aura.amp.ui.screens

import com.aura.amp.i18n.tr

import android.net.Uri
import java.io.File
import java.util.UUID
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shuffle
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.aura.amp.data.DownloadManager
import com.aura.amp.data.PlaylistManager
import com.aura.amp.player.AudioPlayerManager
import com.aura.amp.ui.components.OfflineSwitchCard
import com.aura.amp.ui.components.playlistCollectionKey
import com.aura.amp.ui.model.Playlist
import com.aura.amp.ui.model.Track
import com.aura.amp.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun PlaylistDetailScreen(
    playlist: Playlist,
    onClose: () -> Unit,
    onTrackSelect: (Track) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val userPlaylists by PlaylistManager.userPlaylists.collectAsState()
    val displayPlaylist = userPlaylists.firstOrNull { it.id == playlist.id } ?: playlist
    var showEditDialog by remember { mutableStateOf(false) }
    var editPlaylistName by remember(playlist.id, displayPlaylist.name) { mutableStateOf(displayPlaylist.name) }
    var selectedCoverUri by remember { mutableStateOf<Uri?>(null) }
    var removeCover by remember { mutableStateOf(false) }
    var savingEdit by remember { mutableStateOf(false) }
    var editError by remember { mutableStateOf("") }
    val coverPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            savingEdit = true
            val previousCover = displayPlaylist.coverUrl
            val savedCover = copyPlaylistCover(context, playlist.id, uri)
            if (savedCover == null) {
                editError = "Could not save this image. Choose another image and try again."
            } else {
                PlaylistManager.updatePlaylist(context, displayPlaylist.copy(coverUrl = savedCover.toString()))
                deletePlaylistCover(context, previousCover)
                selectedCoverUri = null
                removeCover = false
                editError = "Cover art saved."
            }
            savingEdit = false
        }
    }

    val allPlaylistTracks by PlaylistManager.playlistTracks.collectAsState()
    val storedTracks = allPlaylistTracks[playlist.id] ?: emptyList()
    // Songs added to / removed from an offline playlist are downloaded / removed automatically (DownloadManager
    // watches PlaylistManager).
    val playlistTracks = storedTracks

    if (showEditDialog) {
        AlertDialog(
            onDismissRequest = { if (!savingEdit) showEditDialog = false },
            title = { Text(tr("Edit Playlist"), color = AuraTextPrimary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = editPlaylistName,
                        onValueChange = { editPlaylistName = it },
                        label = { Text(tr("Playlist name")) },
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White)
                    )
                    val preview = when {
                        removeCover -> null
                        selectedCoverUri != null -> selectedCoverUri
                        displayPlaylist.coverUrl.isNotBlank() -> displayPlaylist.coverUrl
                        else -> null
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(64.dp).clip(RoundedCornerShape(12.dp)).background(AuraCard), contentAlignment = Alignment.Center) {
                            if (preview != null) AsyncImage(model = preview, contentDescription = tr("Playlist cover preview"), contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                            else Text("♫", color = AuraOrangeAccent, fontSize = 26.sp)
                        }
                        Column {
                            TextButton(onClick = { coverPicker.launch(arrayOf("image/*")) }, enabled = !savingEdit) {
                                Text(tr("Upload cover image"), color = AuraOrangeAccent)
                            }
                            if (displayPlaylist.coverUrl.isNotBlank() || selectedCoverUri != null) {
                                TextButton(onClick = { selectedCoverUri = null; removeCover = true }, enabled = !savingEdit) {
                                    Text(tr("Remove cover"), color = AuraTextSecondary)
                                }
                            }
                        }
                    }
                    if (editError.isNotBlank()) Text(
                        editError,
                        color = if (editError.startsWith("Could not")) Color(0xFFFF7A70) else Color(0xFF55D98B),
                        style = TextStyle(fontSize = 12.sp)
                    )
                }
            },
            confirmButton = {
                Button(enabled = !savingEdit && editPlaylistName.isNotBlank(), onClick = {
                    scope.launch {
                        savingEdit = true
                        val oldCover = displayPlaylist.coverUrl
                        val newCover = when {
                            removeCover -> ""
                            selectedCoverUri != null -> copyPlaylistCover(context, playlist.id, selectedCoverUri!!)?.toString()
                            else -> oldCover
                        }
                        if (newCover == null) {
                            editError = "Could not save this image. Choose another image and try again."
                        } else {
                            PlaylistManager.updatePlaylist(context, displayPlaylist.copy(name = editPlaylistName.trim(), coverUrl = newCover))
                            if (newCover != oldCover) deletePlaylistCover(context, oldCover)
                            showEditDialog = false
                            selectedCoverUri = null
                            removeCover = false
                        }
                        savingEdit = false
                    }
                }) {
                    Text(if (savingEdit) "Saving…" else "Save")
                }
            },
            dismissButton = { TextButton(onClick = { showEditDialog = false }, enabled = !savingEdit) { Text(tr("Cancel"), color = AuraTextPrimary) } },
            containerColor = AuraCard
        )
    }

    var showDeleteConfirmDialog by remember { mutableStateOf(false) }

    if (showDeleteConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirmDialog = false },
            title = { Text(tr("Delete playlist"), color = AuraTextPrimary, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    tr("Delete “%s”?", displayPlaylist.name),
                    color = AuraTextSecondary,
                    fontSize = 14.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showDeleteConfirmDialog = false
                        DownloadManager.setCollectionOffline(context, playlistCollectionKey(playlist.id), playlist.name, emptyList(), false)
                        PlaylistManager.deletePlaylist(context, playlist.id)
                        onClose()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFE74C3C))
                ) {
                    Text(tr("Delete"), fontWeight = FontWeight.Bold, color = AuraTextPrimary)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirmDialog = false }) {
                    Text(tr("Cancel"), color = AuraTextPrimary)
                }
            },
            containerColor = AuraCard
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .auraBackground()
            .verticalScroll(rememberScrollState())
            .padding(start = 20.dp, top = 20.dp, end = 20.dp, bottom = 190.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Top Bar
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .clip(CircleShape)
                        .background(AuraCard)
                        .border(1.dp, AuraBorderGlass, CircleShape)
                        .clickable { onClose() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = tr("Back"),
                        tint = AuraTextPrimary,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Spacer(modifier = Modifier.width(16.dp))
                Text(tr("Playlist Details"), style = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary))
            }

            Row {
                IconButton(onClick = {
                    editPlaylistName = displayPlaylist.name
                    selectedCoverUri = null
                    removeCover = false
                    editError = ""
                    showEditDialog = true
                }) {
                    Icon(Icons.Default.Edit, contentDescription = tr("Edit playlist"), tint = AuraTextPrimary)
                }
                IconButton(onClick = {
                    showDeleteConfirmDialog = true
                }) {
                    Icon(Icons.Default.Delete, contentDescription = tr("Delete"), tint = Color(0xFFE74C3C))
                }
            }
        }

        // Playlist Artwork Hero Header
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(180.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(AuraCard)
                .border(1.dp, AuraBorderGlass, RoundedCornerShape(24.dp))
                .clickable { coverPicker.launch(arrayOf("image/*")) },
            contentAlignment = Alignment.Center
        ) {
            if (displayPlaylist.coverUrl.isNotBlank()) {
                AsyncImage(model = displayPlaylist.coverUrl, contentDescription = tr("%s cover", displayPlaylist.name), contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                if (displayPlaylist.coverUrl.isBlank()) Text("🎵", fontSize = 52.sp)
                Text(displayPlaylist.name, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary))
                Text(tr("%s Songs • Tap to change cover", playlistTracks.size), style = TextStyle(fontSize = 12.sp, color = AuraOrangeAccent))
            }
        }

        // Play / Shuffle Actions (Plays FULL QUEUE)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Button(
                onClick = {
                    if (playlistTracks.isNotEmpty()) {
                        AudioPlayerManager.playQueue(playlistTracks, 0, context, playlistTitle = displayPlaylist.name)
                        onTrackSelect(playlistTracks[0])
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = AuraOrangeAccent),
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Default.PlayArrow, contentDescription = tr("Play"), tint = AuraOnAccent)
                Spacer(modifier = Modifier.width(6.dp))
                Text(tr("Play Playlist"), fontWeight = FontWeight.Bold, color = AuraOnAccent)
            }

            IconButton(onClick = {
                if (playlistTracks.isNotEmpty()) {
                    val randIdx = playlistTracks.indices.random()
                    AudioPlayerManager.playQueue(playlistTracks, randIdx, context, playlistTitle = displayPlaylist.name)
                    onTrackSelect(playlistTracks[randIdx])
                }
            }) {
                Icon(Icons.Default.Shuffle, contentDescription = tr("Shuffle"), tint = AuraTextPrimary)
            }
        }

        // Available offline: on/off switch. Only real stored songs (never the placeholder rows) are downloaded.
        if (storedTracks.isNotEmpty()) {
            OfflineSwitchCard(
                collectionKey = playlistCollectionKey(playlist.id),
                name = playlist.name,
                tracks = storedTracks
            )
        }

        // Tracklist
        Text(tr("Songs (%s)", playlistTracks.size), style = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary))

        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (playlistTracks.isEmpty()) {
                Text(
                    tr("No songs yet. Add songs with ⋮ → Add to Playlist."),
                    style = TextStyle(fontSize = 13.sp, color = AuraTextSecondary)
                )
            }
            playlistTracks.forEachIndexed { index, track ->
                ChartTrackRow(
                    index = index + 1,
                    track = track,
                    playlistId = playlist.id,
                    onClick = {
                        AudioPlayerManager.playQueue(playlistTracks, index, context, playlistTitle = displayPlaylist.name)
                        onTrackSelect(track)
                    }
                )
            }
        }
    }
}

private suspend fun copyPlaylistCover(context: android.content.Context, playlistId: String, source: Uri): Uri? =
    withContext(Dispatchers.IO) {
        val extension = when (context.contentResolver.getType(source)?.lowercase()) {
            "image/png" -> "png"
            "image/webp" -> "webp"
            "image/gif" -> "gif"
            else -> "jpg"
        }
        val directory = File(context.filesDir, "playlist_covers").apply { mkdirs() }
        val safeId = playlistId.replace(Regex("[^A-Za-z0-9_-]"), "_")
        val target = File(directory, "$safeId-${UUID.randomUUID()}.$extension")
        val temporary = File(directory, "${target.name}.part")
        try {
            context.contentResolver.openInputStream(source)?.use { input ->
                temporary.outputStream().buffered().use { output -> input.copyTo(output) }
            } ?: return@withContext null
            if (temporary.length() !in 1..(20L * 1024L * 1024L) || !temporary.renameTo(target)) {
                temporary.delete()
                return@withContext null
            }
            Uri.fromFile(target)
        } catch (_: Exception) {
            temporary.delete()
            null
        }
    }

private fun deletePlaylistCover(context: android.content.Context, coverUrl: String) {
    if (!coverUrl.startsWith("file://")) return
    val oldFile = runCatching { File(Uri.parse(coverUrl).path.orEmpty()).canonicalFile }.getOrNull() ?: return
    val coverDirectory = runCatching { File(context.filesDir, "playlist_covers").canonicalFile }.getOrNull() ?: return
    if (oldFile.parentFile == coverDirectory) oldFile.delete()
}
