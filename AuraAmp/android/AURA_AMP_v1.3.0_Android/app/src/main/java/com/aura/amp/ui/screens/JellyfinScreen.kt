package com.aura.amp.ui.screens

import com.aura.amp.i18n.tr

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aura.amp.data.UserPreferences
import com.aura.amp.player.AudioPlayerManager
import com.aura.amp.repository.JellyfinManager
import com.aura.amp.ui.model.Track
import com.aura.amp.ui.theme.*

@Composable
fun JellyfinScreen(onClose: () -> Unit, onTrackSelect: (Track) -> Unit) {
    val context = LocalContext.current
    var tracks by remember { mutableStateOf<List<Track>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var refreshKey by remember { mutableIntStateOf(0) }
    var message by remember { mutableStateOf("") }
    val serverUrl = remember { UserPreferences.getJellyfinServerUrl(context) }
    val token = remember { UserPreferences.getJellyfinAccessToken(context) }
    val userId = remember { UserPreferences.getJellyfinUserId(context) }
    val username = remember { UserPreferences.getJellyfinUserName(context) }

    LaunchedEffect(refreshKey, serverUrl, token, userId) {
        loading = true
        if (serverUrl.isBlank() || token.isBlank() || userId.isBlank()) {
            tracks = emptyList()
            message = tr("Connect a Jellyfin account in Settings to browse music.")
        } else {
            tracks = JellyfinManager.fetchMusic(serverUrl, userId, token)
            message = if (tracks.isEmpty()) "No music is available, or this Jellyfin account could not access its library." else ""
        }
        loading = false
    }

    Column(modifier = Modifier.fillMaxSize().auraBackground().padding(start = 16.dp, top = 12.dp, end = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = AuraTextPrimary) }
            Column(modifier = Modifier.weight(1f)) {
                Text(tr("Jellyfin Music"), style = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary))
                Text(tr("%s • Connected", username.ifBlank { "Jellyfin" }), style = TextStyle(fontSize = 12.sp, color = AuraStatusGreen))
            }
            IconButton(onClick = { refreshKey++ }) {
                Icon(Icons.Default.Refresh, "Refresh Jellyfin library", tint = AuraTextPrimary)
            }
        }
        Spacer(Modifier.height(12.dp))
        when {
            loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = AuraOrangeAccent)
            }
            tracks.isEmpty() -> Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                Text(message, style = TextStyle(fontSize = 14.sp, color = AuraTextSecondary))
            }
            else -> LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(bottom = 190.dp)) {
                itemsIndexed(tracks, key = { _, track -> track.id }) { index, track ->
                    ChartTrackRow(index = index + 1, track = track) {
                        AudioPlayerManager.playQueue(tracks, index, context)
                        onTrackSelect(track)
                    }
                }
            }
        }
    }
}
