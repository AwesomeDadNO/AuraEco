package com.aura.amp.ui.screens

import com.aura.amp.i18n.tr

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aura.amp.data.UserPreferences
import com.aura.amp.data.DownloadManager
import com.aura.amp.player.AudioPlayerManager
import com.aura.amp.repository.PlexManager
import com.aura.amp.ui.model.Track
import com.aura.amp.ui.theme.*

@Composable
fun ServerDetailScreen(
    serverName: String, // "Plex", "Eclipse", "Emby", "Jellyfin"
    onClose: () -> Unit,
    onTrackSelect: (Track) -> Unit
) {
    val context = LocalContext.current
    var selectedServerTab by remember { mutableStateOf("Overview") }
    val serverTabs = listOf("Overview", "Songs", "Albums", "Artists")

    var serverTracks by remember { mutableStateOf<List<Track>>(emptyList()) }
    var isBusy by remember { mutableStateOf(true) }
    var refreshKey by remember { mutableIntStateOf(0) }

    val plexToken = remember { UserPreferences.getPlexAuthToken(context) }
    val plexUser = remember { UserPreferences.getPlexUserName(context) }

    LaunchedEffect(serverName, refreshKey) {
        isBusy = true
        if (serverName == "Plex") {
            DownloadManager.init(context)
            serverTracks = if (plexToken.isNotBlank()) PlexManager.fetchPlexTracks(plexToken) else emptyList()
        } else {
            serverTracks = fallbackServerTracks(serverName)
        }
        isBusy = false
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .auraBackground()
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        // Server Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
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

                Column {
                    Text(
                        text = tr("%s Media Server", serverName),
                        style = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary)
                    )
                    Text(
                        text = if (serverName == "Plex" && plexUser.isNotBlank()) "User: $plexUser • 🟢 Connected" else tr("🟢 Connected & Active"),
                        style = TextStyle(fontSize = 12.sp, color = AuraStatusGreen, fontWeight = FontWeight.Bold)
                    )
                }
            }

            IconButton(onClick = {
                refreshKey++
            }) {
                Icon(Icons.Default.Refresh, contentDescription = tr("Refresh"), tint = AuraTextPrimary)
            }
        }

        // Server Custom Sorter Filter Chips (Overview, Songs, Albums, Artists)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(serverTabs) { tab ->
                val isSelected = tab == selectedServerTab
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(24.dp))
                        .background(if (isSelected) AuraOrangeAccent else AuraPill) // #FE6800 when active
                        .border(1.dp, if (isSelected) AuraOrangeAccent else AuraBorderGlass, RoundedCornerShape(24.dp))
                        .clickable { selectedServerTab = tab }
                        .padding(horizontal = 20.dp, vertical = 10.dp)
                ) {
                    Text(
                        text = tab,
                        style = TextStyle(
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (isSelected) AuraOnAccent else AuraTextPrimary // dark on the orange active pill
                        )
                    )
                }
            }
        }

        if (isBusy) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = AuraOrangeAccent)
            }
        } else {
            // Render Server Content based on selected tab
            when (selectedServerTab) {
                "Overview" -> {
                    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        // Server Banner
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .border(1.dp, AuraBorderGlass, RoundedCornerShape(22.dp)),
                            shape = RoundedCornerShape(22.dp),
                            colors = CardDefaults.cardColors(containerColor = AuraCard)
                        ) {
                            Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(tr("%s Music Library", serverName), style = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary))
                                Text(tr("Full high-fidelity audio stream from your local %s media server.", serverName), style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary))
                                Text(tr("%s Tracks Indexed", serverTracks.size), style = TextStyle(fontSize = 12.sp, color = AuraOrangeAccent, fontWeight = FontWeight.Bold))
                            }
                        }

                        Text(tr("Server Track Highlights"), style = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary))
                        if (serverTracks.isEmpty()) {
                            Text(
                                if (serverName == "Plex" && plexToken.isBlank()) "Connect Plex in Settings to browse this library."
                                else tr("No music is available from this server right now."),
                                style = TextStyle(fontSize = 13.sp, color = AuraTextSecondary),
                            )
                        } else {
                            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 190.dp)) {
                                itemsIndexed(serverTracks) { index, track ->
                                    ChartTrackRow(
                                        index = index + 1,
                                        track = track,
                                        onClick = {
                                            AudioPlayerManager.playTrack(track, context)
                                            onTrackSelect(track)
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
                "Songs" -> {
                    if (serverTracks.isEmpty()) EmptyServerLibrary(serverName) else
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 190.dp)) {
                        itemsIndexed(serverTracks) { index, track ->
                            ChartTrackRow(index = index + 1, track = track) {
                                AudioPlayerManager.playTrack(track, context)
                                onTrackSelect(track)
                            }
                        }
                    }
                }
                "Albums" -> {
                    val serverAlbums = remember(serverTracks) {
                        serverTracks.distinctBy { it.album.ifBlank { it.title } }
                    }
                    if (serverAlbums.isEmpty()) EmptyServerLibrary(serverName) else LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 190.dp)) {
                        itemsIndexed(serverAlbums) { index, track ->
                            ChartTrackRow(
                                index = index + 1,
                                track = track.copy(title = track.album.ifBlank { track.title }),
                                onClick = {
                                    AudioPlayerManager.playTrack(track, context)
                                    onTrackSelect(track)
                                }
                            )
                        }
                    }
                }
                "Artists" -> {
                    val serverArtists = remember(serverTracks) {
                        serverTracks.distinctBy { it.artist }
                    }
                    if (serverArtists.isEmpty()) EmptyServerLibrary(serverName) else LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 190.dp)) {
                        itemsIndexed(serverArtists) { index, track ->
                            ChartTrackRow(
                                index = index + 1,
                                track = track.copy(title = track.artist, artist = "$serverName Artist"),
                                onClick = {
                                    AudioPlayerManager.playTrack(track, context)
                                    onTrackSelect(track)
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyServerLibrary(serverName: String) {
    Box(Modifier.fillMaxWidth().padding(vertical = 28.dp), contentAlignment = Alignment.Center) {
        Text(tr("No %s music is available right now.", serverName), style = TextStyle(fontSize = 13.sp, color = AuraTextSecondary))
    }
}

private fun fallbackServerTracks(serverName: String) = listOf(
    Track("srv_1", "$serverName Lossless Stream #1", "Master Artist", "$serverName Album A"),
    Track("srv_2", "$serverName Hi-Res Audio #2", "Audiophile Pro", "$serverName Album B"),
    Track("srv_3", "$serverName Midnight Track #3", "Studio Artist", "$serverName Album C"),
    Track("srv_4", "$serverName Acoustic Master #4", "AURA Server", "$serverName Album D")
)
