package com.aura.amp.ui.screens

import com.aura.amp.i18n.tr

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.aura.amp.data.AlbumInfo
import com.aura.amp.data.ArtistNavigator
import com.aura.amp.data.DownloadManager
import com.aura.amp.player.AudioPlayerManager
import com.aura.amp.repository.DeezerApi
import com.aura.amp.ui.components.OfflineSwitchCard
import com.aura.amp.ui.components.albumCollectionKey
import com.aura.amp.ui.model.Track
import com.aura.amp.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Album page: cover, title, artist (tap → artist page), year / type / length, play + shuffle, download switch and
 * the full tracklist — all in one scrollable list. Opening an album never starts playback by itself.
 */
@Composable
fun AlbumDetailScreen(
    albumTrack: Track,
    onClose: () -> Unit,
    onTrackSelect: (Track) -> Unit
) {
    val context = LocalContext.current
    var info by remember(albumTrack) { mutableStateOf<AlbumInfo?>(null) }
    val albumName = info?.title ?: albumTrack.album.ifBlank { albumTrack.title }
    val artistName = info?.artist?.ifBlank { null } ?: albumTrack.artist
    val offlineKey = remember(albumTrack) { albumCollectionKey(albumTrack.artist, albumTrack.album.ifBlank { albumTrack.title }) }

    // Start from the stored tracklist if the album is downloaded, so it opens (and plays) with no network.
    var albumTracks by remember(albumTrack) {
        mutableStateOf(DownloadManager.collectionTracks(offlineKey).ifEmpty { if (albumTrack.isAlbum) emptyList() else listOf(albumTrack) })
    }
    var tracksLoaded by remember(albumTrack) { mutableStateOf(DownloadManager.isCollectionOffline(offlineKey)) }
    var loading by remember(albumTrack) { mutableStateOf(true) }

    LaunchedEffect(albumTrack) {
        val (albumInfo, tracks) = withContext(Dispatchers.IO) {
            val albumId = when {
                albumTrack.isAlbum && albumTrack.id.isNotBlank() -> albumTrack.id
                albumTrack.origin == "deezer" && albumTrack.id.isNotBlank() -> DeezerApi.albumIdOfTrack(albumTrack.id)
                else -> null
            }
            if (albumId == null) null to emptyList()
            else DeezerApi.albumInfo(albumId) to DeezerApi.albumTracks(albumId, albumTrack.coverUrl)
        }
        info = albumInfo
        if (tracks.isNotEmpty()) {
            albumTracks = tracks
            tracksLoaded = true
            DownloadManager.syncCollection(context, offlineKey, albumName, tracks)
        } else if (!albumTrack.isAlbum) {
            tracksLoaded = true // single track with no album info: offer to download just that
        }
        loading = false
    }

    val cover = info?.cover?.ifBlank { null } ?: albumTrack.coverUrl
    val meta = listOfNotNull(
        info?.type?.let { typeLabel(it) },
        info?.releaseDate?.take(4)?.ifBlank { null },
        albumTracks.size.takeIf { it > 0 }?.let { "$it ${if (it == 1) "song" else "songs"}" },
        info?.durationSeconds?.takeIf { it > 0 }?.let { formatLength(it) }
    ).joinToString(" • ")

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .auraBackground(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 190.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item { DetailTopBar(title = tr("Album"), onClose = onClose) }

        // Cover
        item {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Box(
                    modifier = Modifier
                        .size(240.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .background(AuraCard)
                        .border(1.dp, AuraBorderGlass, RoundedCornerShape(20.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    if (cover.isNotBlank()) {
                        AsyncImage(model = cover, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    } else Text("🎵", fontSize = 60.sp)
                }
            }
        }

        // Title, artist (→ artist page), meta
        item {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = albumName,
                    style = TextStyle(fontSize = 24.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary),
                    maxLines = 2, overflow = TextOverflow.Ellipsis
                )
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(20.dp))
                        .clickable { ArtistNavigator.open(artistName, info?.artistPicture.orEmpty()) }
                        .padding(vertical = 4.dp, horizontal = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val pic = info?.artistPicture.orEmpty()
                    if (pic.isNotBlank()) {
                        AsyncImage(model = pic, contentDescription = null, contentScale = ContentScale.Crop,
                            modifier = Modifier.size(26.dp).clip(CircleShape))
                    }
                    Text(artistName, style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary))
                    Text("›", style = TextStyle(fontSize = 16.sp, color = AuraTextSecondary))
                }
                if (meta.isNotBlank()) Text(meta, style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary))
            }
        }

        // Play / shuffle
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(
                    onClick = {
                        if (albumTracks.isNotEmpty()) {
                            if (AudioPlayerManager.shuffle.value) AudioPlayerManager.toggleShuffle()
                            AudioPlayerManager.playQueue(albumTracks, 0, context)
                            onTrackSelect(albumTracks[0])
                        }
                    },
                    enabled = albumTracks.isNotEmpty(),
                    colors = ButtonDefaults.buttonColors(containerColor = AuraOrangeAccent),
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null, tint = AuraOnAccent)
                    Spacer(Modifier.width(6.dp))
                    Text(tr("Play"), fontWeight = FontWeight.Bold, color = AuraOnAccent)
                }
                IconButton(
                    onClick = {
                        if (albumTracks.isNotEmpty()) {
                            if (!AudioPlayerManager.shuffle.value) AudioPlayerManager.toggleShuffle()
                            AudioPlayerManager.playQueue(albumTracks, albumTracks.indices.random(), context)
                            onTrackSelect(albumTracks[0])
                        }
                    },
                    enabled = albumTracks.isNotEmpty()
                ) { Icon(Icons.Default.Shuffle, contentDescription = tr("Shuffle"), tint = AuraTextPrimary) }
            }
        }

        if (tracksLoaded && albumTracks.isNotEmpty()) {
            item { OfflineSwitchCard(collectionKey = offlineKey, name = albumName, tracks = albumTracks) }
        }

        if (loading && albumTracks.isEmpty()) {
            item {
                Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = AuraOrangeAccent)
                }
            }
        } else if (albumTracks.isEmpty()) {
            item {
                Text(tr("Couldn't load this album's songs."), style = TextStyle(fontSize = 13.sp, color = AuraTextSecondary),
                    textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
            }
        }

        itemsIndexed(albumTracks, key = { i, t -> "${t.id}_$i" }) { index, track ->
            ChartTrackRow(
                index = index + 1,
                track = track,
                onClick = {
                    AudioPlayerManager.playQueue(albumTracks, index, context)
                    onTrackSelect(track)
                }
            )
        }

        info?.let { i ->
            item {
                val parts = listOfNotNull(i.releaseDate.ifBlank { null }, i.label.ifBlank { null }?.let { "℗ $it" })
                if (parts.isNotEmpty()) {
                    Text(parts.joinToString("\n"), style = TextStyle(fontSize = 11.sp, color = AuraTextSecondary),
                        modifier = Modifier.padding(top = 6.dp))
                }
            }
        }
    }
}

/** Back button + title used by the album / artist sub-pages. */
@Composable
fun DetailTopBar(title: String, onClose: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(42.dp)
                .clip(CircleShape)
                .background(AuraCard)
                .border(1.dp, AuraBorderGlass, CircleShape)
                .clickable { onClose() },
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = tr("Back"), tint = AuraTextPrimary, modifier = Modifier.size(20.dp))
        }
        Spacer(Modifier.width(16.dp))
        Text(title, style = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary),
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

fun typeLabel(recordType: String) = when (recordType.lowercase()) {
    "single" -> "Single"; "ep" -> "EP"; "compile" -> "Compilation"; else -> "Album"
}

private fun formatLength(seconds: Int): String {
    val h = seconds / 3600; val m = (seconds % 3600) / 60
    return if (h > 0) tr("%s h %s min", h, m) else "$m min"
}
