package no.aura.amp.desktop.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MusicVideo
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import no.aura.amp.desktop.core.MusicVideoItem
import no.aura.amp.desktop.i18n.t
import no.aura.amp.desktop.model.formatDuration
import no.aura.amp.desktop.theme.AuraColors
import no.aura.amp.desktop.ui.components.AuraArtworkImage
import no.aura.amp.desktop.ui.components.auraTvFocusable

/**
 * AuraMediaEngine Music Videos tab (`RailSection.MUSIC_VIDEOS`):
 * Shown automatically when the connected AuraCore / AuraMediaEngine server indexes music videos.
 */
@Composable
fun MusicVideosScreen(
    videos: List<MusicVideoItem>,
    isTvMode: Boolean,
    onPlayVideo: (MusicVideoItem) -> Unit,
    contentFocusRequester: FocusRequester,
    topCardsFocusRequester: FocusRequester,
    dockPlayFocusRequester: FocusRequester,
    railFocusRequester: FocusRequester,
    modifier: Modifier = Modifier,
) {
    val columns = if (isTvMode) 3 else 4

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(
                start = if (isTvMode) 16.dp else 28.dp,
                end = if (isTvMode) 16.dp else 34.dp,
                top = if (isTvMode) 8.dp else 14.dp,
            ),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MusicVideo,
                        contentDescription = null,
                        tint = AuraColors.Accent,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = "AURAMEDIAENGINE • ${t("Music Videos").uppercase()}",
                        color = AuraColors.Accent,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.2.sp,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = "${t("Music Videos")} (${videos.size})",
                    color = AuraColors.TextPrimary,
                    fontSize = if (isTvMode) 24.sp else 32.sp,
                    fontWeight = FontWeight.Black,
                    letterSpacing = (-0.6).sp,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Spacer(Modifier.height(if (isTvMode) 12.dp else 18.dp))

        if (videos.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = t("No music videos found on AuraMediaEngine yet."),
                    color = AuraColors.TextSecondary,
                    fontSize = 14.sp,
                )
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(columns),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 18.dp),
                horizontalArrangement = Arrangement.spacedBy(if (isTvMode) 12.dp else 16.dp),
                verticalArrangement = Arrangement.spacedBy(if (isTvMode) 12.dp else 16.dp),
            ) {
                itemsIndexed(videos, key = { _, v -> v.id }) { index, video ->
                    val shape = RoundedCornerShape(12.dp)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .auraTvFocusable(
                                isTvMode = isTvMode,
                                shape = shape,
                                focusRequester = if (index == 0) contentFocusRequester else null,
                                onClick = { onPlayVideo(video) },
                            )
                            .background(AuraColors.CardSurface.copy(alpha = 0.50f), shape)
                            .border(1.dp, Color.White.copy(alpha = 0.08f), shape)
                            .focusProperties {
                                if (index < columns) up = topCardsFocusRequester
                                if (index % columns == 0) left = railFocusRequester
                                if (index >= videos.size - columns) down = dockPlayFocusRequester
                            }
                            .padding(8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(16f / 9f)
                                .clip(RoundedCornerShape(8.dp)),
                        ) {
                            AuraArtworkImage(
                                imageUrl = video.posterUrl,
                                palette = video.artwork,
                                contentDescription = video.title,
                                modifier = Modifier.fillMaxSize(),
                            )
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(
                                        Brush.verticalGradient(
                                            colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.55f)),
                                        )
                                    ),
                            )
                            Box(
                                modifier = Modifier
                                    .align(Alignment.Center)
                                    .size(if (isTvMode) 36.dp else 42.dp)
                                    .clip(CircleShape)
                                    .background(AuraColors.Accent.copy(alpha = 0.92f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.PlayArrow,
                                    contentDescription = "Spill musikkvideo",
                                    tint = Color.White,
                                    modifier = Modifier.size(if (isTvMode) 20.dp else 24.dp),
                                )
                            }
                            if (video.quality.isNotBlank()) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(6.dp)
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(Color.Black.copy(alpha = 0.72f))
                                        .padding(horizontal = 6.dp, vertical = 2.dp),
                                ) {
                                    Text(
                                        text = video.quality,
                                        color = AuraColors.Accent,
                                        fontSize = 9.5.sp,
                                        fontWeight = FontWeight.ExtraBold,
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                }
                            }
                            if (video.durationSec > 0) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.BottomEnd)
                                        .padding(6.dp)
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(Color.Black.copy(alpha = 0.72f))
                                        .padding(horizontal = 6.dp, vertical = 2.dp),
                                ) {
                                    Text(
                                        text = formatDuration(video.durationSec),
                                        color = AuraColors.TextPrimary,
                                        fontSize = 9.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = video.title,
                            color = AuraColors.TextPrimary,
                            fontSize = if (isTvMode) 12.5.sp else 13.5.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = video.artist,
                            color = AuraColors.TextSecondary,
                            fontSize = if (isTvMode) 11.sp else 12.sp,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}
