package com.aura.amp.ui.components

import com.aura.amp.i18n.tr

import androidx.compose.foundation.background
import com.aura.amp.ui.theme.*
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aura.amp.data.AuraLyricsLookup

private data class LyricsLine(val startMs: Long?, val text: String)

@Composable
fun LyricsBottomSheet(
    trackTitle: String,
    artistName: String,
    lookup: AuraLyricsLookup?,
    loading: Boolean,
    playbackPositionMs: Long,
    onDismiss: () -> Unit,
) {
    val lyricsLines = remember(lookup) { linesFor(lookup) }
    val activeLine = lyricsLines.indexOfLast { it.startMs != null && it.startMs <= playbackPositionMs }
    val listState = rememberLazyListState()
    LaunchedEffect(activeLine) {
        if (activeLine >= 0 && activeLine < lyricsLines.size) listState.animateScrollToItem(activeLine)
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier.fillMaxSize().background(Color(0x99000000)).clickable { onDismiss() },
        )
        Surface(
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(0.78f)
                .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)),
            color = Color(0xFF17201E),
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(start = 22.dp, end = 10.dp, top = 18.dp, bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(tr("Lyrics"), color = AuraTextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                        Text("$trackTitle • $artistName", color = AuraTextPrimary.copy(alpha = 0.64f), fontSize = 12.sp, maxLines = 1)
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = tr("Close lyrics"), tint = AuraTextPrimary)
                    }
                }
                Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    when {
                        loading -> CircularProgressIndicator(color = Color(0xFFC4E879))
                        lookup is AuraLyricsLookup.Found && lookup.instrumental ->
                            Message("This track is instrumental.")
                        lyricsLines.isNotEmpty() -> LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 22.dp, bottom = 140.dp),
                            verticalArrangement = Arrangement.spacedBy(18.dp),
                        ) {
                            itemsIndexed(lyricsLines) { index, line ->
                                Text(
                                    text = line.text,
                                    modifier = Modifier.fillMaxWidth(),
                                    style = TextStyle(
                                        color = if (index == activeLine) Color(0xFFC4E879) else Color.White.copy(alpha = 0.66f),
                                        fontSize = if (index == activeLine) 21.sp else 18.sp,
                                        lineHeight = 27.sp,
                                        fontWeight = if (index == activeLine) FontWeight.Bold else FontWeight.Medium,
                                        textAlign = TextAlign.Center,
                                    ),
                                )
                            }
                        }
                        lookup is AuraLyricsLookup.RateLimited ->
                            Message("Lyrics are temporarily rate limited. Try again in about ${lookup.retryAfterSeconds} seconds.")
                        lookup is AuraLyricsLookup.Failed -> Message(lookup.message)
                        else -> Message("Lyrics could not be found for this track.")
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
        }
    }
}

@Composable
private fun Message(text: String) {
    Text(
        text = text,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 28.dp),
        style = TextStyle(color = AuraTextPrimary.copy(alpha = 0.72f), fontSize = 15.sp, textAlign = TextAlign.Center),
    )
}

private fun linesFor(result: AuraLyricsLookup?): List<LyricsLine> {
    if (result !is AuraLyricsLookup.Found) return emptyList()
    val synced = result.syncedLyrics.lineSequence().mapNotNull(::parseSyncedLine).toList()
    if (synced.isNotEmpty()) return synced
    return result.plainLyrics.lines().map { LyricsLine(null, it) }.filter { it.text.isNotBlank() }
}

private val timestampRegex = Regex("\\[(\\d{1,2}):(\\d{2})(?:[.:](\\d{1,3}))?]")

private fun parseSyncedLine(rawLine: String): LyricsLine? {
    val text = timestampRegex.replace(rawLine, "").trim()
    if (text.isBlank()) return null
    val match = timestampRegex.find(rawLine) ?: return LyricsLine(null, text)
    val minutes = match.groupValues[1].toLongOrNull() ?: return null
    val seconds = match.groupValues[2].toLongOrNull() ?: return null
    val fraction = match.groupValues[3].padEnd(3, '0').take(3).toLongOrNull() ?: 0L
    return LyricsLine((minutes * 60 + seconds) * 1000 + fraction, text)
}
