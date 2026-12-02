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
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.QueueMusic
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aura.amp.player.AudioPlayerManager
import com.aura.amp.ui.model.Track
import com.aura.amp.ui.theme.*

@Composable
fun QueueBottomSheet(
    onDismiss: () -> Unit,
    onTrackSelect: (Track) -> Unit
) {
    val context = LocalContext.current
    val queueTracks by AudioPlayerManager.queue.collectAsState()
    val currentTrack by AudioPlayerManager.currentTrack.collectAsState()
    val scrollState = rememberScrollState()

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

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(tr("Playback Queue (%s)", queueTracks.size), style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary))
                    Text(tr("Clear"), style = TextStyle(fontSize = 13.sp, color = AuraOrangeAccent), modifier = Modifier.clickable { AudioPlayerManager.clearQueue() })
                }

                HorizontalDivider(color = AuraBorderGlass, thickness = 1.dp)

                if (queueTracks.isEmpty()) {
                    Box(modifier = Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                        Text(tr("Queue is empty"), style = TextStyle(color = AuraTextSecondary))
                    }
                } else {
                    queueTracks.forEachIndexed { index, track ->
                        val isPlaying = currentTrack?.id == track.id
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (isPlaying) AuraSurfaceVariant else Color.Transparent)
                                .clickable {
                                    AudioPlayerManager.jumpTo(index)
                                    onTrackSelect(track)
                                }
                                .padding(10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                Text("${index + 1}", style = TextStyle(fontSize = 13.sp, color = if (isPlaying) AuraOrangeAccent else AuraTextSecondary, fontWeight = FontWeight.Bold))
                                Column {
                                    Text(track.title, style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary), maxLines = 1)
                                    Text(track.artist, style = TextStyle(fontSize = 11.sp, color = AuraTextSecondary), maxLines = 1)
                                }
                            }
                            if (isPlaying) {
                                Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(AuraOrangeAccent))
                            }
                            // Track options (like / download / add to playlist / go to artist …) — the global
                            // context menu is drawn above the player and this sheet.
                            IconButton(onClick = { ContextMenuNavigator.open(track) }, modifier = Modifier.size(36.dp)) {
                                Icon(Icons.Default.MoreVert, contentDescription = tr("Options"), tint = AuraTextPrimary)
                            }
                        }
                    }
                }
            }
        }
    }
}
