package no.aura.amp.desktop.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Wallpaper
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import no.aura.amp.desktop.model.TrackItem
import no.aura.amp.desktop.model.formatDuration
import no.aura.amp.desktop.theme.AuraColors
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

internal expect fun currentClockDisplay(): Pair<String, String>

enum class ScreensaverWallpaper(
    val id: String,
    val label: String,
    val assetPath: String?,
) {
    SUNSET_TRAIN("sunset_train", "Solnedgang", "wallpapers/orange-train-at-sunset.mp4"),
    CITYSCAPE("cityscape", "Byhorisont", "wallpapers/cityscape-silhouette.mp4"),
    AURORA_GLOW("aurora", "Fargeglød", null);

    fun next(): ScreensaverWallpaper {
        val list = entries
        return list[(list.indexOf(this) + 1) % list.size]
    }
}

/**
 * Full-window ambient Screensaver Mode:
 *  - Live looping MP4 wallpaper backdrop (Solnedgang / Byhorisont) or ambient aurora glow
 *  - AuraAmpIcon watermark, live digital clock, 15% more compact cover art + metadata + active lyric line,
 *    and minimal ScrobblerPlayButton transport controls.
 */
@Composable
fun ScreensaverOverlay(
    track: TrackItem,
    audioFormatLabel: String,
    activeLyricLine: String?,
    isPlaying: Boolean,
    progress: Float,
    positionMs: Long,
    durationMs: Long,
    onTogglePlay: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onDismiss: () -> Unit,
    selectedWallpaper: ScreensaverWallpaper = ScreensaverWallpaper.SUNSET_TRAIN,
    onCycleWallpaper: () -> Unit = {},
    wallpaperBackground: (@Composable (ScreensaverWallpaper) -> Unit)? = null,
    isTvMode: Boolean = false,
    modifier: Modifier = Modifier,
) {
    var clock by remember { mutableStateOf(currentClockDisplay()) }
    LaunchedEffect(Unit) {
        while (true) {
            clock = currentClockDisplay()
            delay(1_000L)
        }
    }

    val infinite = rememberInfiniteTransition(label = "screensaverAura")
    val phase by infinite.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(tween(24_000, easing = LinearEasing), RepeatMode.Restart),
        label = "auroraPhase",
    )

    val totalSec = if (durationMs > 0L) (durationMs / 1000L).toInt() else track.durationSec
    val currentSec = if (durationMs > 0L) (positionMs.coerceIn(0L, durationMs) / 1000L).toInt()
    else (totalSec * progress.coerceIn(0f, 1f)).roundToInt()

    val hasLiveVideo = wallpaperBackground != null && selectedWallpaper.assetPath != null

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF070A0A))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss,
            ),
    ) {
        if (hasLiveVideo) {
            // Live looping MP4 wallpaper behind a clean atmospheric scrim so text & cover pop
            Box(modifier = Modifier.fillMaxSize()) {
                wallpaperBackground?.invoke(selectedWallpaper)
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colorStops = arrayOf(
                                0.0f to Color(0xFF070A0A).copy(alpha = 0.44f),
                                0.42f to Color(0xFF070A0A).copy(alpha = 0.28f),
                                0.78f to Color(0xFF070A0A).copy(alpha = 0.56f),
                                1.0f to Color(0xFF070A0A).copy(alpha = 0.78f),
                            )
                        )
                    )
            )
        } else {
            // Subtle ambient full-bleed artwork wash + drifting aurora orbs
            AuraArtworkImage(
                imageUrl = track.coverUrl,
                palette = track.artwork,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .alpha(0.22f),
            )

            Canvas(modifier = Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height
                drawRect(
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            Color(0xFF062922).copy(alpha = 0.72f),
                            Color(0xFF0A0D0E).copy(alpha = 0.84f),
                            Color(0xFF0D0D0F).copy(alpha = 0.96f),
                        )
                    )
                )
                val orb1 = Offset(
                    x = w * (0.28f + 0.12f * cos(phase)),
                    y = h * (0.34f + 0.10f * sin(phase)),
                )
                val orb2 = Offset(
                    x = w * (0.72f + 0.14f * sin(phase * 0.8f)),
                    y = h * (0.62f + 0.10f * cos(phase * 0.8f)),
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(AuraColors.Accent.copy(alpha = 0.24f), Color.Transparent),
                        center = orb1,
                        radius = w * 0.45f,
                    ),
                    radius = w * 0.45f,
                    center = orb1,
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(track.artwork.secondary.copy(alpha = 0.30f), Color.Transparent),
                        center = orb2,
                        radius = w * 0.48f,
                    ),
                    radius = w * 0.48f,
                    center = orb2,
                )
            }
        }

        // Top Bar: Brand emblem + live clock + dismiss button
        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .padding(horizontal = 44.dp, vertical = 34.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                AuraAmpIcon(size = 40.dp, showBackground = false)
                Column {
                    Text(
                        text = "AURAAMP",
                        color = AuraColors.TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = 2.2.sp,
                    )
                    Text(
                        text = audioFormatLabel.ifBlank { track.qualityLabel }.uppercase(),
                        color = AuraColors.Accent,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 1.0.sp,
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                // Live Wallpaper switcher pill
                Row(
                    modifier = Modifier
                        .auraTvFocusable(
                            isTvMode = isTvMode,
                            shape = RoundedCornerShape(99.dp),
                            focusScale = 1.07f,
                            onClick = onCycleWallpaper,
                        )
                        .background(AuraColors.CardSurface.copy(alpha = 0.56f), RoundedCornerShape(99.dp))
                        .border(1.dp, AuraColors.Hairline, RoundedCornerShape(99.dp))
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Wallpaper,
                        contentDescription = "Bytt bakgrunn",
                        tint = AuraColors.Accent,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = selectedWallpaper.label,
                        color = Color.White,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        softWrap = false,
                    )
                }

                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = clock.first,
                        color = AuraColors.TextPrimary,
                        fontSize = 42.sp,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = (-1.2).sp,
                    )
                    Text(
                        text = clock.second.uppercase(),
                        color = AuraColors.TextSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 1.1.sp,
                    )
                }
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .auraTvFocusable(
                            isTvMode = isTvMode,
                            shape = CircleShape,
                            focusScale = 1.08f,
                            onClick = onDismiss,
                        )
                        .background(AuraColors.CardSurface.copy(alpha = 0.52f), CircleShape)
                        .border(1.dp, AuraColors.Hairline, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Lukk skjermsparer (Esc)",
                        tint = Color.White,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }

        // Center Showcase: 15% more compact Album Cover + "SPILLER NÅ" + Track Metadata + Active Synced Lyric
        Row(
            modifier = Modifier
                .align(Alignment.Center)
                .fillMaxWidth()
                .padding(horizontal = 76.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(40.dp),
        ) {
            AuraArtworkImage(
                imageUrl = track.coverUrl,
                palette = track.artwork,
                contentDescription = track.title,
                modifier = Modifier
                    .size(218.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .border(1.dp, Color(0x32FFFFFF), RoundedCornerShape(16.dp)),
            )

            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    EqualizerBars(isPlaying = isPlaying, color = AuraColors.Accent, height = 14.dp)
                    Text(
                        text = if (isPlaying) "SPILLER NÅ" else "PAUSET",
                        color = AuraColors.Accent,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.3.sp,
                    )
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    text = track.title,
                    color = AuraColors.TextPrimary,
                    fontSize = 39.sp,
                    fontWeight = FontWeight.ExtraBold,
                    lineHeight = 43.sp,
                    letterSpacing = (-1.2).sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = track.artist,
                    color = AuraColors.TextPrimary.copy(alpha = 0.88f),
                    fontSize = 18.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (track.album.isNotBlank()) {
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = track.album,
                        color = AuraColors.TextSecondary,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (!activeLyricLine.isNullOrBlank()) {
                    Spacer(Modifier.height(22.dp))
                    Text(
                        text = "«$activeLyricLine»",
                        color = AuraColors.AccentSoft,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                        lineHeight = 24.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        // Bottom minimal transport + progress bar (stops clicks from dismissing overlay)
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth(0.56f)
                .padding(bottom = 42.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                ),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(22.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onPrevious),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.SkipPrevious, contentDescription = "Forrige", tint = AuraColors.TextPrimary, modifier = Modifier.size(26.dp))
                }
                ScrobblerPlayButton(
                    isPlaying = isPlaying,
                    progress = progress,
                    onToggle = onTogglePlay,
                    size = 54.dp,
                )
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onNext),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.SkipNext, contentDescription = "Neste", tint = AuraColors.TextPrimary, modifier = Modifier.size(26.dp))
                }
            }

            Spacer(Modifier.height(14.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(formatDuration(currentSec), color = AuraColors.TextSecondary, fontSize = 11.5.sp)
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(3.dp)
                        .clip(RoundedCornerShape(99.dp))
                        .background(AuraColors.ProgressTrack.copy(alpha = 0.6f)),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(progress.coerceIn(0f, 1f))
                            .height(3.dp)
                            .clip(RoundedCornerShape(99.dp))
                            .background(AuraColors.Accent),
                    )
                }
                Text(formatDuration(totalSec), color = AuraColors.TextSecondary, fontSize = 11.5.sp)
            }
        }
    }
}
