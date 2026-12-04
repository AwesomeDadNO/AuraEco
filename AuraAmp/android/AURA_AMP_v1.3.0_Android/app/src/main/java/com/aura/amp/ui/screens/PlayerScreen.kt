package com.aura.amp.ui.screens

import com.aura.amp.i18n.tr

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.QueueMusic
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.aura.amp.R
import com.aura.amp.AuraConnectManager
import com.aura.amp.player.AudioPlayerManager
import com.aura.amp.player.AuraEqualizerManager
import com.aura.amp.repository.EclipseManager
import com.aura.amp.ui.components.ContextMenuNavigator
import com.aura.amp.ui.components.EqualizerSheet
import com.aura.amp.ui.components.LyricsBottomSheet
import com.aura.amp.ui.components.QueueBottomSheet
import com.aura.amp.ui.model.Track
import com.aura.amp.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.aura.amp.data.AuraLyricsClient
import com.aura.amp.data.AuraLyricsLookup

@Composable
fun PlayerScreen(
    track: Track = Track("1", "Jack Wick", "Hony john x anuv jav"),
    onClose: () -> Unit = {}
) {
    val context = LocalContext.current
    val isPlaying by AudioPlayerManager.isPlaying.collectAsState()
    val progressFraction by AudioPlayerManager.progressFraction.collectAsState()
    val durationMs by AudioPlayerManager.durationMs.collectAsState()
    val currentTrack by AudioPlayerManager.currentTrack.collectAsState()
    val displayTrack = currentTrack ?: track
    val isShuffle by AudioPlayerManager.shuffle.collectAsState()
    val repeatMode by AudioPlayerManager.repeatMode.collectAsState()
    val queueTracks by AudioPlayerManager.queue.collectAsState()
    val eqState by AuraEqualizerManager.state.collectAsState()
    val resolvedQuality by EclipseManager.lastResolvedQuality.collectAsState()
    val liveAudioQuality by AudioPlayerManager.activeAudioQuality.collectAsState()
    val displayQuality = liveAudioQuality.ifBlank {
        if (displayTrack.origin == "deezer") resolvedQuality else ""
    }

    LaunchedEffect(Unit) { AuraEqualizerManager.init(context) }

    var showQueue by remember { mutableStateOf(false) }
    var showEqualizer by remember { mutableStateOf(false) }
    var showLyrics by remember(displayTrack.id) { mutableStateOf(false) }
    var lyricsLoading by remember(displayTrack.id) { mutableStateOf(false) }
    var lyricsResult by remember(displayTrack.id) { mutableStateOf<AuraLyricsLookup?>(null) }

    LaunchedEffect(showLyrics, displayTrack.id) {
        if (showLyrics && lyricsResult == null) {
            lyricsLoading = true
            val durationSeconds = displayTrack.durationSeconds.takeIf { it > 0 } ?: (durationMs / 1000L).toInt()
            // Lyrics written in the local-song editor win (the parser reads LRC timestamps or plain lines).
            val ownLyrics = com.aura.amp.data.LocalAudioManager.lyricsFor(displayTrack.id)
            lyricsResult = if (ownLyrics != null) AuraLyricsLookup.Found(false, ownLyrics, ownLyrics)
            else withContext(Dispatchers.IO) {
                AuraLyricsClient.fetch(displayTrack.title, displayTrack.artist, displayTrack.album, durationSeconds)
            }
            lyricsLoading = false
        }
    }

    val currentSeconds = (durationMs * progressFraction / 1000f).toInt()
    val formattedCurrentTime = String.format("%d:%02d", currentSeconds / 60, currentSeconds % 60)

    // Semi-Transparent Dark Glass Background overlay (90% Opacity - 10% less transparent)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .auraBackground()
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = 24.dp, top = 24.dp, end = 24.dp, bottom = 92.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // Top Bar
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(Color(0x33FFFFFF))
                        .border(1.dp, Color(0x33FFFFFF), CircleShape)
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

                Text(
                    text = tr("Your Music"),
                    style = TextStyle(
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        color = AuraTextPrimary
                    )
                )

                // Single MoreVert button at top right (duplicate Queue button removed)
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(Color(0x33FFFFFF))
                        .border(1.dp, Color(0x33FFFFFF), CircleShape)
                        .clickable { ContextMenuNavigator.open(displayTrack) },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.MoreVert, contentDescription = tr("Track options"), tint = AuraTextPrimary, modifier = Modifier.size(22.dp))
                }
            }

            // Square Album Art with 10.dp Rounded Corners (Spotify Style - No Wave)
            Box(
                modifier = Modifier
                    .size(260.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .border(1.dp, Color.White.copy(alpha = 0.2f), RoundedCornerShape(10.dp)),
                contentAlignment = Alignment.Center
            ) {
                if (displayTrack.coverUrl.isNotBlank()) {
                    AsyncImage(
                        model = displayTrack.coverUrl,
                        contentDescription = tr("Album Cover"),
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Image(
                        painter = painterResource(id = R.drawable.cover_headphones),
                        contentDescription = tr("Album Cover"),
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }

            // Track Details with Text Overflow protection
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.padding(horizontal = 16.dp)
            ) {
                Text(
                    text = displayTrack.title,
                    style = TextStyle(fontSize = 26.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = displayTrack.artist,
                    style = TextStyle(fontSize = 14.sp, color = AuraTextSecondary),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (displayQuality.isNotBlank()) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Surface(
                        shape = RoundedCornerShape(99.dp),
                        color = AuraOrangeAccent.copy(alpha = 0.16f)
                    ) {
                        Text(
                            text = displayQuality,
                            color = AuraOrangeAccent,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 11.dp, vertical = 3.dp)
                        )
                    }
                }
            }

            // Interactive Waveform Scrobbler with Floating Time Badge
            WaveformScrobbler(
                progressFraction = progressFraction,
                currentTimeLabel = formattedCurrentTime,
                onProgressChange = { AudioPlayerManager.seekToFraction(it.coerceIn(0f, 1f)) },
                isPlaying = isPlaying
            )

            // Action Row: Lyrics • Queue • Equalizer
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(onClick = { showLyrics = true }) {
                    Text(tr("Lyrics"), color = AuraLime, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                }
                TextButton(onClick = { showQueue = true }) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        Icon(
                            Icons.Default.QueueMusic,
                            contentDescription = tr("Queue"),
                            tint = AuraTextPrimary,
                            modifier = Modifier.size(17.dp)
                        )
                        Text(
                            text = if (queueTracks.isNotEmpty()) tr("Queue (%s)", queueTracks.size) else tr("Queue"),
                            color = AuraTextPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1
                        )
                    }
                }
                TextButton(onClick = { showEqualizer = true }) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        Icon(
                            Icons.Default.GraphicEq,
                            contentDescription = "Equalizer",
                            tint = if (eqState.enabled) AuraOrangeAccent else AuraTextPrimary,
                            modifier = Modifier.size(17.dp)
                        )
                        Text(
                            text = if (eqState.enabled) "EQ" else "Equalizer",
                            color = if (eqState.enabled) AuraOrangeAccent else AuraTextPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1
                        )
                    }
                }
            }

            // AuraPlay button cleanly above the bottom playback dock
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = { AuraConnectManager.openRemote() },
                    colors = ButtonDefaults.buttonColors(containerColor = AuraCard),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.height(38.dp)
                ) {
                    Icon(Icons.Default.Cast, contentDescription = null, tint = AuraTextPrimary, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(tr("AuraPlay"), fontSize = 12.sp, color = AuraTextPrimary)
                }
            }
        }
    }

    // Drawn last so the queue sheet sits ON TOP of the player (it used to be composed first and ended up hidden
    // behind the player's opaque background).
    if (showQueue) {
        QueueBottomSheet(
            onDismiss = { showQueue = false },
            onTrackSelect = { }
        )
    }
    if (showEqualizer) {
        EqualizerSheet(onDismiss = { showEqualizer = false })
    }
    if (showLyrics) {
        LyricsBottomSheet(
            trackTitle = displayTrack.title,
            artistName = displayTrack.artist,
            lookup = lyricsResult,
            loading = lyricsLoading,
            playbackPositionMs = (durationMs * progressFraction).toLong(),
            onDismiss = { showLyrics = false },
        )
    }
}

@Composable
fun PlaybackProgressButton(
    isPlaying: Boolean,
    progressFraction: Float,
    size: Dp,
    onClick: () -> Unit
) {
    Box(modifier = Modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.fillMaxSize().padding(2.dp)) {
            val strokeWidth = this.size.minDimension * 0.065f
            drawCircle(
                color = AuraTextPrimary.copy(alpha = 0.2f),
                style = Stroke(width = strokeWidth)
            )
            drawArc(
                color = AuraLime,
                startAngle = -90f,
                sweepAngle = 360f * progressFraction.coerceIn(0f, 1f),
                useCenter = false,
                style = Stroke(width = strokeWidth, cap = StrokeCap.Round)
            )
        }
        IconButton(onClick = onClick, modifier = Modifier.size(size * 0.76f)) {
            Icon(
                imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                contentDescription = if (isPlaying) "Pause" else "Play",
                tint = AuraTextPrimary,
                modifier = Modifier.size(size * 0.38f)
            )
        }
    }
}

/**
 * Waveform Scrobbler with Floating Time Badge.
 */
@Composable
fun WaveformScrobbler(
    progressFraction: Float,
    currentTimeLabel: String,
    onProgressChange: (Float) -> Unit,
    isPlaying: Boolean
) {
    var componentWidthPx by remember { mutableFloatStateOf(1f) }
    val density = LocalDensity.current

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .onGloballyPositioned { componentWidthPx = it.size.width.toFloat().coerceAtLeast(1f) }
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(28.dp)
        ) {
            val badgeWidthDp = 42.dp
            val offsetDp: Dp = with(density) { (componentWidthPx * progressFraction).toDp() } - (badgeWidthDp / 2)

            Box(
                modifier = Modifier
                    .offset(x = if (offsetDp < 0.dp) 0.dp else offsetDp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFFEDEAD8))
                    .padding(horizontal = 8.dp, vertical = 2.dp)
            ) {
                Text(
                    text = currentTimeLabel,
                    style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Color(0xFF141621))
                )
            }
        }

        Spacer(modifier = Modifier.height(4.dp))

        val barsCount = 44
        val infiniteTransition = rememberInfiniteTransition(label = "waveformAnim")

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .pointerInput(Unit) {
                    detectTapGestures { offset ->
                        onProgressChange(offset.x / componentWidthPx)
                    }
                }
                .pointerInput(Unit) {
                    detectHorizontalDragGestures { change, _ ->
                        onProgressChange(change.position.x / componentWidthPx)
                    }
                },
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            for (i in 0 until barsCount) {
                val animatedHeight by infiniteTransition.animateFloat(
                    initialValue = 0.25f,
                    targetValue = 1.0f,
                    animationSpec = infiniteRepeatable(
                        animation = tween((350..750).random(), easing = FastOutSlowInEasing),
                        repeatMode = androidx.compose.animation.core.RepeatMode.Reverse
                    ),
                    label = "bar_$i"
                )

                val barProgressLimit = i.toFloat() / barsCount
                val isPlayed = barProgressLimit <= progressFraction

                val heightFraction = if (isPlaying) {
                    (animatedHeight * ((i % 5 + 3) / 8f)).coerceIn(0.2f, 1.0f)
                } else 0.3f

                Box(
                    modifier = Modifier
                        .width(3.5.dp)
                        .fillMaxHeight(heightFraction)
                        .clip(RoundedCornerShape(3.dp))
                        .background(if (isPlayed) AuraLime else Color.White)
                )
            }
        }
    }
}
