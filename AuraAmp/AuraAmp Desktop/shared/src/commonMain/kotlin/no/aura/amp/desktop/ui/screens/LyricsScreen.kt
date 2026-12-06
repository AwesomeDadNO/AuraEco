package no.aura.amp.desktop.ui.screens

import androidx.compose.foundation.background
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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import no.aura.amp.desktop.core.LyricsResult
import no.aura.amp.desktop.i18n.t
import no.aura.amp.desktop.model.TrackItem
import no.aura.amp.desktop.theme.AuraColors
import no.aura.amp.desktop.ui.components.AuraArtworkImage
import no.aura.amp.desktop.ui.components.EqualizerBars

/**
 * Frameless Lyrics view (`RailSection.LYRICS`):
 *  - Left column: current track cover (Coil 3 with AuraArtworkCanvas fallback), title, artist, album, format badge.
 *  - Right column: synced LRC lyrics with `#FF7A00` active line highlight, auto-scroll, and click-to-seek.
 */
@Composable
fun LyricsScreen(
    track: TrackItem,
    audioFormatLabel: String,
    isPlaying: Boolean,
    positionMs: Long,
    lyricsResult: LyricsResult,
    onSeekToMs: (Long) -> Unit,
    contentFocusRequester: FocusRequester,
    topCardsFocusRequester: FocusRequester,
    dockPlayFocusRequester: FocusRequester,
    railFocusRequester: FocusRequester,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    val syncedLines = (lyricsResult as? LyricsResult.Found)?.synced.orEmpty()
    val activeLineIndex = if (syncedLines.isNotEmpty()) {
        syncedLines.indexOfLast { (it.timeMs ?: Long.MAX_VALUE) <= positionMs }
    } else {
        -1
    }

    LaunchedEffect(activeLineIndex) {
        if (activeLineIndex >= 0 && activeLineIndex < syncedLines.size) {
            listState.animateScrollToItem((activeLineIndex - 2).coerceAtLeast(0))
        }
    }

    Row(
        modifier = modifier
            .fillMaxSize()
            .padding(start = 24.dp, end = 34.dp, top = 22.dp, bottom = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(36.dp),
    ) {
        // Left column: Album artwork & live audio metadata
        Column(
            modifier = Modifier
                .weight(0.36f)
                .fillMaxHeight(),
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = t("Lyrics").uppercase(),
                color = AuraColors.TextSecondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 1.2.sp,
            )
            Spacer(Modifier.height(14.dp))

            AuraArtworkImage(
                imageUrl = track.coverUrl,
                palette = track.artwork,
                contentDescription = track.title,
                modifier = Modifier
                    .size(230.dp)
                    .clip(RoundedCornerShape(12.dp)),
            )

            Spacer(Modifier.height(20.dp))

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = track.title,
                    color = AuraColors.TextPrimary,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.ExtraBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (isPlaying) {
                    EqualizerBars(isPlaying = true, color = AuraColors.Accent, height = 16.dp)
                }
            }

            Spacer(Modifier.height(6.dp))
            Text(
                text = track.artist,
                color = AuraColors.Accent,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (track.album.isNotBlank()) {
                Spacer(Modifier.height(3.dp))
                Text(
                    text = track.album,
                    color = AuraColors.TextSecondary,
                    fontSize = 13.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            val formatText = audioFormatLabel.ifBlank { track.qualityLabel }
            if (formatText.isNotBlank()) {
                Spacer(Modifier.height(14.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(AuraColors.CardSurface)
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                ) {
                    Text(
                        text = formatText.uppercase(),
                        color = AuraColors.TextSecondary,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.8.sp,
                    )
                }
            }
        }

        // Right column: Frameless scrolling synced / plain lyrics
        Box(
            modifier = Modifier
                .weight(0.64f)
                .fillMaxHeight()
                .focusRequester(contentFocusRequester)
                .focusProperties {
                    up = topCardsFocusRequester
                    down = dockPlayFocusRequester
                    left = railFocusRequester
                },
            contentAlignment = Alignment.CenterStart,
        ) {
            when (lyricsResult) {
                LyricsResult.Loading -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        CircularProgressIndicator(
                            color = AuraColors.Accent,
                            strokeWidth = 2.5.dp,
                            modifier = Modifier.size(20.dp),
                        )
                        Text(
                            text = "${t("Fetching lyrics for")} «${track.title}»…",
                            color = AuraColors.TextSecondary,
                            fontSize = 16.sp,
                        )
                    }
                }

                is LyricsResult.Unavailable -> {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = t(lyricsResult.reason),
                            color = AuraColors.TextPrimary.copy(alpha = 0.85f),
                            fontSize = 20.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = t("Synced lyrics are fetched automatically from LRCLIB when a song plays."),
                            color = AuraColors.TextSecondary,
                            fontSize = 13.5.sp,
                        )
                    }
                }

                is LyricsResult.Found -> {
                    if (lyricsResult.instrumental) {
                        Text(
                            text = t("Instrumental track"),
                            color = AuraColors.Accent,
                            fontSize = 26.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    } else if (syncedLines.isNotEmpty()) {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(top = 28.dp, bottom = 120.dp),
                            verticalArrangement = Arrangement.spacedBy(18.dp),
                        ) {
                            itemsIndexed(syncedLines) { index, line ->
                                val isActive = index == activeLineIndex
                                val isPast = activeLineIndex >= 0 && index < activeLineIndex
                                Text(
                                    text = line.text,
                                    color = when {
                                        isActive -> AuraColors.Accent
                                        isPast -> AuraColors.TextSecondary.copy(alpha = 0.52f)
                                        else -> AuraColors.TextPrimary.copy(alpha = 0.72f)
                                    },
                                    fontSize = if (isActive) 26.sp else 21.sp,
                                    lineHeight = if (isActive) 34.sp else 28.sp,
                                    fontWeight = if (isActive) FontWeight.ExtraBold else FontWeight.SemiBold,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable(enabled = line.timeMs != null) {
                                            line.timeMs?.let(onSeekToMs)
                                        }
                                        .padding(vertical = 3.dp, horizontal = 4.dp),
                                )
                            }
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(top = 24.dp, bottom = 96.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            itemsIndexed(lyricsResult.plain) { _, line ->
                                Text(
                                    text = line,
                                    color = AuraColors.TextPrimary.copy(alpha = 0.86f),
                                    fontSize = 20.sp,
                                    lineHeight = 28.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
