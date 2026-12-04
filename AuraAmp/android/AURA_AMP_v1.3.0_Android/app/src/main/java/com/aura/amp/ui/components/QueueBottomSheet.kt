package com.aura.amp.ui.components

import com.aura.amp.i18n.tr

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aura.amp.player.AudioPlayerManager
import com.aura.amp.ui.model.Track
import com.aura.amp.ui.theme.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QueueBottomSheet(
    onDismiss: () -> Unit,
    onTrackSelect: (Track) -> Unit
) {
    val queueTracks by AudioPlayerManager.queue.collectAsState()
    val currentTrack by AudioPlayerManager.currentTrack.collectAsState()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = AuraCard,
        contentColor = AuraTextPrimary,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        dragHandle = {
            Box(
                modifier = Modifier
                    .padding(top = 12.dp, bottom = 6.dp)
                    .width(42.dp)
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(AuraTextSecondary.copy(alpha = 0.6f))
            )
        }
    ) {
        // Fill almost full height so dragging up expands the sheet all the way to the top before scrolling
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.95f)
                .padding(horizontal = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    tr("Playback Queue (%s)", queueTracks.size),
                    style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary)
                )
                Text(
                    tr("Clear"),
                    style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Bold, color = AuraOrangeAccent),
                    modifier = Modifier.clickable { AudioPlayerManager.clearQueue() }
                )
            }

            HorizontalDivider(color = AuraBorderGlass, thickness = 1.dp)

            if (queueTracks.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(tr("Queue is empty"), style = TextStyle(color = AuraTextSecondary))
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    contentPadding = PaddingValues(bottom = 32.dp)
                ) {
                    itemsIndexed(queueTracks, key = { idx, t -> "${idx}_${t.id}" }) { index, track ->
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
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(
                                    "${index + 1}",
                                    style = TextStyle(
                                        fontSize = 13.sp,
                                        color = if (isPlaying) AuraOrangeAccent else AuraTextSecondary,
                                        fontWeight = FontWeight.Bold
                                    )
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        track.title,
                                        style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        track.artist,
                                        style = TextStyle(fontSize = 11.sp, color = AuraTextSecondary),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            if (isPlaying) {
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(AuraOrangeAccent)
                                )
                            }
                            IconButton(
                                onClick = {
                                    onDismiss()
                                    ContextMenuNavigator.open(track)
                                },
                                modifier = Modifier.size(36.dp)
                            ) {
                                Icon(Icons.Default.MoreVert, contentDescription = tr("Options"), tint = AuraTextPrimary)
                            }
                        }
                    }
                }
            }
        }
    }
}
