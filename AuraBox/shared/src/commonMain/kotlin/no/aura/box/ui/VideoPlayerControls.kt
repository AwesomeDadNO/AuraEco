package no.aura.box.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.PopupProperties
import no.aura.box.t

@Composable
internal fun Modifier.videoFocusRing(shape: Shape = CircleShape): Modifier {
    var focused by remember { mutableStateOf(false) }
    return onFocusChanged { focused = it.isFocused }
        .border(2.dp, if (focused) Color(0xFFFF7A26) else Color.Transparent, shape)
}

/** The same compact video bar is used by AuraBox's Android, desktop and iPad players. */
@Composable
fun VideoPlayerControls(
    title: String,
    subtitle: String?,
    artwork: String?,
    positionMs: Long,
    durationMs: Long,
    playing: Boolean,
    audioTracks: List<Pair<Int, String>>,
    selectedAudio: Int,
    selectAudio: (Int) -> Unit,
    subtitleTracks: List<Pair<Int, String>>,
    selectedSubtitle: Int,
    selectSubtitle: (Int) -> Unit,
    sources: List<String>,
    selectedSource: Int,
    selectSource: (Int) -> Unit,
    seekTo: (Long) -> Unit,
    skipBack: () -> Unit,
    togglePlay: () -> Unit,
    skipForward: () -> Unit,
    close: () -> Unit,
    nextEpisode: (() -> Unit)? = null,
    openQueue: (() -> Unit)? = null,
    toggleFullscreen: (() -> Unit)? = null,
    aspectRatioOptions: List<Pair<Int, String>> = emptyList(),
    selectedAspectRatio: Int = 0,
    onSelectAspectRatio: ((Int) -> Unit)? = null,
    playButtonModifier: Modifier = Modifier,
    onOptionsChanged: (Boolean) -> Unit = {},
) {
    val progress = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    var seeking by remember(title, subtitle) { mutableStateOf<Float?>(null) }
    val (playInteraction, playHighlighted) = rememberHighlight()
    Box(Modifier.fillMaxSize()) {
        Row(Modifier.align(Alignment.TopCenter).fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color(0xB5000000), Color.Transparent)))
            .padding(horizontal = 22.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, fontSize = 21.sp, color = Color.White, fontWeight = FontWeight.SemiBold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                subtitle?.takeIf(String::isNotBlank)?.let { Text(it, fontSize = 12.sp, color = Color.LightGray) }
            }
            if (openQueue != null) TextButton(onClick = openQueue, modifier = Modifier.videoFocusRing(RoundedCornerShape(12.dp))) {
                Text(t("Video queue"), color = Color.White)
            }
            IconButton(onClick = close, modifier = Modifier.videoFocusRing()) { Icon(Icons.Outlined.Close, t("Close"), tint = Color.White) }
        }
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xCC000000), Color(0xED000000))))
            .padding(horizontal = 20.dp, vertical = 15.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = skipBack, modifier = Modifier.videoFocusRing()) { Icon(Icons.Outlined.Replay10, t("Back 10 s"), tint = Color.White) }
                Column(Modifier.weight(1f)) {
                    Slider(value = seeking ?: progress, onValueChange = { seeking = it }, enabled = durationMs > 0,
                        onValueChangeFinished = { seeking?.let { seekTo((durationMs * it).toLong()) }; seeking = null },
                        modifier = Modifier.fillMaxWidth().height(30.dp).videoFocusRing(RoundedCornerShape(8.dp)),
                        colors = SliderDefaults.colors(thumbColor = Brand, activeTrackColor = Brand,
                            inactiveTrackColor = Color.White.copy(alpha = .3f)))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(videoClock(seeking?.let { (durationMs * it).toLong() } ?: positionMs), color = Color.LightGray, fontSize = 11.sp)
                        Text(videoClock(durationMs), color = Color.LightGray, fontSize = 11.sp)
                    }
                }
                IconButton(onClick = skipForward, modifier = Modifier.videoFocusRing()) { Icon(Icons.Outlined.Forward10, t("Forward 10 s"), tint = Color.White) }
            }
            Box(Modifier.fillMaxWidth().heightIn(min = 60.dp), contentAlignment = Alignment.Center) {
                Row(Modifier.align(Alignment.CenterStart), verticalAlignment = Alignment.CenterVertically) {
                    VideoOptionMenu(t("Audio and language"), Icons.AutoMirrored.Outlined.VolumeUp,
                        audioTracks, selectedAudio, t("Nothing to choose in this file."), selectAudio, onOptionsChanged)
                    VideoOptionMenu(t("Subtitles"), Icons.Outlined.ClosedCaption,
                        subtitleTracks, selectedSubtitle, t("Nothing to choose in this file."), selectSubtitle, onOptionsChanged)
                }
                Box(playButtonModifier.size(54.dp).videoFocusRing().clip(CircleShape)
                    .background(if (playHighlighted) Color.White.copy(alpha = .14f) else Color.Transparent)
                    .hoverable(playInteraction).clickable(interactionSource = playInteraction, indication = null,
                        onClickLabel = if (playing) t("Pause") else t("Play"), onClick = togglePlay),
                    contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(progress = { progress }, Modifier.fillMaxSize().padding(3.dp),
                        color = Brand, trackColor = Color.White.copy(alpha = .20f), strokeWidth = 3.dp)
                    Icon(if (playing) Icons.Outlined.Pause else Icons.Outlined.PlayArrow, null, Modifier.size(25.dp), tint = Color.White)
                }
                Row(Modifier.align(Alignment.CenterEnd), verticalAlignment = Alignment.CenterVertically) {
                    if (nextEpisode != null) TextButton(onClick = nextEpisode, modifier = Modifier.videoFocusRing(RoundedCornerShape(12.dp)), contentPadding = PaddingValues(horizontal = 6.dp)) {
                        Text(t("Next episode"), color = Color.White, fontSize = 12.sp, maxLines = 1)
                    }
                    VideoOptionMenu(t("Source"), Icons.Outlined.Settings,
                        sources.mapIndexed { i, label -> i to label }, selectedSource, t("No alternative sources."), selectSource, onOptionsChanged)
                    if (aspectRatioOptions.isNotEmpty() && onSelectAspectRatio != null) {
                        VideoOptionMenu(t("Aspect ratio"), Icons.Outlined.AspectRatio,
                            aspectRatioOptions, selectedAspectRatio, "", onSelectAspectRatio, onOptionsChanged)
                    }
                    if (toggleFullscreen != null) IconButton(onClick = toggleFullscreen, modifier = Modifier.size(38.dp).videoFocusRing()) {
                        Icon(Icons.Outlined.Fullscreen, t("Fullscreen"), tint = Color.White)
                    }
                }
            }
        }
    }
}

@Composable
private fun VideoOptionMenu(
    title: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    options: List<Pair<Int, String>>,
    selected: Int,
    emptyLabel: String,
    choose: (Int) -> Unit,
    onOptionsChanged: (Boolean) -> Unit,
) {
    var open by remember(title) { mutableStateOf(false) }
    fun setOpen(value: Boolean) { open = value; onOptionsChanged(value) }
    Box {
        IconButton(onClick = { setOpen(true) }, modifier = Modifier.size(38.dp).videoFocusRing()) {
            Icon(icon, title, Modifier.size(23.dp), tint = Color.White)
        }
        DropdownMenu(open, { setOpen(false) }, properties = PopupProperties(focusable = true)) {
            Text(title, Modifier.padding(horizontal = 14.dp, vertical = 7.dp), color = Color.Gray, fontSize = 12.sp)
            if (options.isEmpty()) {
                DropdownMenuItem(text = { Text(emptyLabel) }, modifier = Modifier.videoFocusRing(RoundedCornerShape(8.dp)), onClick = { setOpen(false) })
            } else options.forEach { (id, label) ->
                DropdownMenuItem(
                    text = { Text((if (id == selected) "✓ " else "") + label.ifBlank { "#$id" }) },
                    modifier = Modifier.videoFocusRing(RoundedCornerShape(8.dp)),
                    onClick = { setOpen(false); choose(id) },
                )
            }
        }
    }
}

private fun videoClock(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    fun two(n: Long) = n.toString().padStart(2, '0')
    return if (s >= 3600) "${s / 3600}:${two(s / 60 % 60)}:${two(s % 60)}" else "${s / 60}:${two(s % 60)}"
}

/** Display only descriptors supplied with the selected regional rating. */
@Composable
fun VideoCertification(certification: String?, descriptors: List<String>, positionMs: Long, modifier: Modifier = Modifier) {
    if (certification.isNullOrBlank()) return
    var expired by remember(certification, descriptors) { mutableStateOf(false) }
    LaunchedEffect(positionMs >= 20_000L) { if (positionMs >= 20_000L) expired = true }
    if (expired || positionMs !in 1L until 20_000L) return
    Row(modifier.height(IntrinsicSize.Min).widthIn(max = 410.dp)
        .background(Color.Black.copy(alpha = .60f)), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(4.dp).fillMaxHeight().background(Brand))
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(certification, color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            descriptors.forEach { Text(it, color = Color.White, fontSize = 12.sp) }
        }
    }
}
