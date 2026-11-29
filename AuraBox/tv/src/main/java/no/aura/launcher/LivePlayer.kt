package no.aura.launcher

import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import no.aura.box.t
import no.aura.plugins.iptv.IptvChannelWithEpg

internal val IptvOrange = Color(0xFFFF7A00)
internal val IptvSurface = Color(0xFF161B22)
internal val IptvNight = Color(0xFF0B0D12)

internal val LocalLiveChannelLauncher = staticCompositionLocalOf<(IptvChannelWithEpg) -> Unit> { {} }

@OptIn(UnstableApi::class)
@Composable
internal fun LiveChannelPlayer(
    initialChannel: IptvChannelWithEpg,
    channelList: List<IptvChannelWithEpg>,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    var currentIndex by remember { mutableIntStateOf(channelList.indexOf(initialChannel).coerceAtLeast(0)) }
    val currentItem = channelList.getOrNull(currentIndex) ?: initialChannel
    var showOsd by remember { mutableStateOf(true) }
    val focusRequester = remember { FocusRequester() }

    val player = remember {
        ExoPlayer.Builder(context).build().apply {
            playWhenReady = true
        }
    }

    LaunchedEffect(currentItem.channel.streamUrl) {
        player.setMediaItem(MediaItem.fromUri(currentItem.channel.streamUrl))
        player.prepare()
        showOsd = true
    }

    LaunchedEffect(showOsd, currentItem) {
        if (showOsd) {
            delay(5000)
            showOsd = false
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            player.release()
        }
    }

    BackHandler {
        if (showOsd) {
            showOsd = false
        } else {
            onClose()
        }
    }

    LaunchedEffect(Unit) {
        focusRequester.requestFocus()
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .focusRequester(focusRequester)
            .focusable()
            .onPreviewKeyEvent { event ->
                if (event.type == KeyEventType.KeyDown) {
                    when (event.key) {
                        Key.DirectionUp -> {
                            if (channelList.isNotEmpty()) {
                                currentIndex = if (currentIndex > 0) currentIndex - 1 else channelList.size - 1
                            }
                            true
                        }
                        Key.DirectionDown -> {
                            if (channelList.isNotEmpty()) {
                                currentIndex = if (currentIndex < channelList.size - 1) currentIndex + 1 else 0
                            }
                            true
                        }
                        Key.DirectionCenter, Key.Enter -> {
                            showOsd = !showOsd
                            true
                        }
                        Key.Back, Key.Escape -> {
                            onClose()
                            true
                        }
                        else -> false
                    }
                } else false
            }
    ) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    this.player = player
                    useController = false
                }
            },
            modifier = Modifier.fillMaxSize()
        )

        // OSD Banner at bottom
        AnimatedVisibility(
            visible = showOsd,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(32.dp)
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0xDD161B22))
                    .border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(16.dp))
                    .padding(20.dp),
                horizontalArrangement = Arrangement.spacedBy(20.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Channel Logo or Placeholder
                val logo = currentItem.channel.logoUrl
                Box(
                    Modifier
                        .size(64.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFF0B0D12)),
                    contentAlignment = Alignment.Center
                ) {
                    if (!logo.isNullOrBlank()) {
                        AsyncImage(
                            model = logo,
                            contentDescription = currentItem.channel.name,
                            modifier = Modifier.fillMaxSize().padding(6.dp),
                            contentScale = ContentScale.Fit
                        )
                    } else {
                        Text(
                            text = currentItem.channel.name.take(3).uppercase(),
                            color = IptvOrange,
                            fontWeight = FontWeight.Bold,
                            fontSize = 18.sp
                        )
                    }
                }

                // Channel Info & EPG
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (currentItem.channel.channelNumber > 0) {
                            Text(
                                text = "${currentItem.channel.channelNumber}",
                                color = IptvOrange,
                                fontWeight = FontWeight.Bold,
                                fontSize = 16.sp
                            )
                        }
                        Text(
                            text = currentItem.channel.name,
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            fontSize = 20.sp
                        )
                        Box(
                            Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(Color(0xFF21262D))
                                .padding(horizontal = 8.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = currentItem.channel.group,
                                color = Color.LightGray,
                                fontSize = 12.sp
                            )
                        }
                    }

                    // EPG Now
                    val nowProg = currentItem.currentProgram
                    if (nowProg != null) {
                        Text(
                            text = "Nå: ${nowProg.title}",
                            color = Color.White,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        if (nowProg.progressFraction > 0f) {
                            LinearProgressIndicator(
                                progress = { nowProg.progressFraction },
                                modifier = Modifier
                                    .fillMaxWidth(0.5f)
                                    .height(4.dp)
                                    .clip(RoundedCornerShape(2.dp)),
                                color = IptvOrange,
                                trackColor = Color.DarkGray
                            )
                        }
                    } else {
                        Text(
                            text = "Direktesending",
                            color = Color.LightGray,
                            fontSize = 14.sp
                        )
                    }

                    // EPG Next
                    val nextProg = currentItem.nextProgram
                    if (nextProg != null) {
                        Text(
                            text = "Neste: ${nextProg.title}",
                            color = Color.Gray,
                            fontSize = 13.sp
                        )
                    }
                }

                // Remote Hints
                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("▲/▼ Bytt kanal", color = Color.LightGray, fontSize = 12.sp)
                    Text("OK Skjul info", color = Color.LightGray, fontSize = 12.sp)
                }
            }
        }
    }
}
