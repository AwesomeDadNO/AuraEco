package no.aura.launcher

import androidx.compose.foundation.Canvas
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import kotlin.math.sin
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.*
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.random.Random

private val Lime = Color(0xFFC7EC86)
private val AmpPanel = Color(0xFF262524)
private val AmpBackdrop = Brush.verticalGradient(listOf(Color(0xFF0A322A), Color(0xFF0D1012)))

@Composable
internal fun AmpRing(player: AmpPlayer, modifier: Modifier = Modifier, large: Boolean = false) {
    val time = ampTime(player)
    val label = if (player.playing) "Pause" else "Spill av"
    var focused by remember { mutableStateOf(false) }
    Box(modifier.size(if (large) 64.dp else 41.dp).clip(CircleShape)
        .border(2.dp, if (focused) Color.White else Color.Transparent, CircleShape)
        .onFocusChanged { focused = it.isFocused }.clickable(onClickLabel = label) { player.toggle() },
        contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize().padding(5.dp)) {
            val stroke = Stroke(3.dp.toPx(), cap = StrokeCap.Round)
            drawArc(Color.White.copy(alpha = .22f), -90f, 360f, false, style = stroke)
            if (time.fraction > 0f) drawArc(Lime, -90f, 360f * time.fraction, false, style = stroke)
        }
        Icon(if (player.playing) Icons.Outlined.Pause else Icons.Outlined.PlayArrow, label, Modifier.size(if (large) 28.dp else 21.dp))
    }
}

private data class AmpTime(val position: Long, val duration: Long) {
    val fraction get() = if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
}

@Composable
private fun ampTime(player: AmpPlayer): AmpTime {
    var time by remember(player) { mutableStateOf(AmpTime(player.position(), player.duration())) }
    LaunchedEffect(player, player.request) {
        while (true) {
            time = AmpTime(player.position(), player.duration())
            // Smooth progress while playing; paused, the clock barely moves.
            delay(if (player.playing) 200 else 1_000)
        }
    }
    return time
}

@Composable
private fun AmpWaveform(player: AmpPlayer, track: AmpTrack, modifier: Modifier) {
    val time = ampTime(player)
    val currentSeek by rememberUpdatedState<(Float) -> Unit>({ player.seekToFraction(it) })
    val bars = remember(track.id) { Random(track.id.hashCode()).let { random -> List(44) { .22f + random.nextFloat() * .72f } } }
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(10.dp)
    val animation = if (player.playing) {
        rememberInfiniteTransition(label = "Waveform").animateFloat(0f, 6.2831855f,
            infiniteRepeatable(tween(1300, easing = LinearEasing)), label = "Waveform phase")
    } else null
    BoxWithConstraints(modifier.fillMaxWidth().height(86.dp)
        .semantics { contentDescription = "Spoling. Venstre eller høyre flytter avspillingen fem sekunder." }
        .border(1.dp, if (focused) Lime else Color.Transparent, shape)
        .onFocusChanged { focused = it.isFocused }
        .onPreviewKeyEvent {
            if (it.type != KeyEventType.KeyDown) false else when (it.key) {
                Key.DirectionLeft -> { player.seekBy(-5_000); true }
                Key.DirectionRight -> { player.seekBy(5_000); true }
                else -> false
            }
        }.focusable()
        .pointerInput(Unit) { detectTapGestures { currentSeek((it.x / size.width).coerceIn(0f, 1f)) } }
        .pointerInput(Unit) { detectHorizontalDragGestures { change, _ ->
            currentSeek((change.position.x / size.width).coerceIn(0f, 1f))
        } }) {
        val seconds = time.position / 1000
        Text(String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60),
            Modifier.offset(x = ((maxWidth - 49.dp) * time.fraction).coerceAtLeast(0.dp)).padding(4.dp)
                .background(Color(0xFFEDEAD8), RoundedCornerShape(8.dp)).padding(horizontal = 7.dp, vertical = 1.dp),
            color = Night, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        Canvas(Modifier.fillMaxWidth().height(49.dp).align(Alignment.BottomCenter).padding(horizontal = 6.dp)) {
            bars.forEachIndexed { index, height ->
                val w = 4.dp.toPx()
                val h = height * size.height * (.86f + .14f * sin((animation?.value ?: 0f) + index * .55f))
                val fraction = index.toFloat() / bars.lastIndex
                drawRoundRect(if (fraction <= time.fraction && time.position > 0) Lime else Color.White,
                    Offset((size.width - w) * fraction, (size.height - h) / 2), Size(w, h), CornerRadius(w / 2))
            }
        }
    }
}

@Composable
internal fun AmpFullPlayer(player: AmpPlayer, openQueue: () -> Unit, close: () -> Unit) {
    val track = player.queue.getOrNull(player.index) ?: return
    val focus = remember { FocusRequester() }
    val waveform = remember { FocusRequester() }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(AmpBackdrop).padding(horizontal = 38.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(15.dp)) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Pill("Tilbake", Icons.AutoMirrored.Outlined.ArrowBack, modifier = Modifier.align(Alignment.CenterStart), onClick = close)
                Text("Din musikk", fontSize = 22.sp, fontWeight = FontWeight.ExtraBold)
                Pill("Kø", Icons.AutoMirrored.Outlined.QueueMusic, modifier = Modifier.align(Alignment.CenterEnd), onClick = openQueue)
            }
            Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(36.dp), verticalAlignment = Alignment.CenterVertically) {
                BoxWithConstraints(Modifier.weight(.85f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                    AmpArt(track, Modifier.size(minOf(maxHeight, maxWidth, 300.dp)), 12)
                }
                Column(Modifier.weight(1.15f), verticalArrangement = Arrangement.spacedBy(15.dp)) {
                    Text(track.title, fontSize = 39.sp, lineHeight = 43.sp, fontWeight = FontWeight.ExtraBold,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(track.artist, color = Color(0xFFB4BBC5), fontSize = 18.sp)
                    AmpWaveform(player, track, Modifier.focusRequester(waveform).focusProperties { down = focus })
                    player.message?.let { Text(it, color = Color.LightGray, fontSize = 13.sp) }
                }
            }
            Row(Modifier.fillMaxWidth().height(76.dp).background(Color(0xFF302B27), RoundedCornerShape(10.dp)),
                horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                AmpTransportControls(player, Modifier.focusRequester(focus).focusProperties { up = waveform }, large = true)
            }
        }
        LaunchedEffect(Unit) { focus.requestFocus() }
    }
}

@Composable
internal fun AmpTransportControls(player: AmpPlayer, ringModifier: Modifier = Modifier, large: Boolean = false) {
    Row(horizontalArrangement = Arrangement.spacedBy(if (large) 36.dp else 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        AmpTransport("Tilfeldig", Icons.Outlined.Shuffle, active = player.shuffle, large = large) { player.shuffle = !player.shuffle }
        AmpTransport("Forrige", Icons.Outlined.SkipPrevious, large = large) { player.previous() }
        AmpRing(player, ringModifier, large)
        AmpTransport("Neste", Icons.Outlined.SkipNext, large = large) { player.next() }
        AmpTransport("Gjenta", Icons.Outlined.Repeat, active = player.repeat, large = large) { player.repeat = !player.repeat }
    }
}

@Composable
internal fun AmpTransport(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector,
    active: Boolean = false, large: Boolean = false, action: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Box(Modifier.size(if (large) 52.dp else 32.dp).clip(CircleShape)
        .border(2.dp, if (focused) Color.White else Color.Transparent, CircleShape)
        .onFocusChanged { focused = it.isFocused }.clickable(onClickLabel = label, onClick = action),
        contentAlignment = Alignment.Center) {
        Icon(icon, label, Modifier.size(if (large) 25.dp else 19.dp), tint = if (active) Lime else Color.White)
    }
}

@Composable
internal fun AmpTrackList(title: String, tracks: List<AmpTrack>?, current: Int = -1, play: (Int) -> Unit, close: () -> Unit) {
    val first = remember { FocusRequester() }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(AmpBackdrop).padding(30.dp),
            verticalArrangement = Arrangement.spacedBy(11.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(title, fontSize = 31.sp, lineHeight = 35.sp, fontWeight = FontWeight.ExtraBold)
                Pill("Lukk", modifier = if (tracks.isNullOrEmpty()) Modifier.focusRequester(first) else Modifier, onClick = close)
            }
            if (tracks.isNullOrEmpty()) Text(if (tracks == null) "Henter spor …" else "Ingen spor.", color = Color.LightGray)
            else LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                itemsIndexed(tracks) { index, track ->
                    var focused by remember { mutableStateOf(false) }
                    val shape = RoundedCornerShape(10.dp)
                    Row(Modifier.fillMaxWidth().height(67.dp).background(AmpPanel, shape)
                        .border(2.dp, if (focused || current == index) Orange else Color(0x25FFFFFF), shape)
                        .then(if (index == 0) Modifier.focusRequester(first) else Modifier)
                        .onFocusChanged { focused = it.isFocused }.clickable(onClickLabel = "Spill av ${track.title}") { play(index) }
                        .padding(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text((index + 1).toString().padStart(2, '0'), color = Orange, modifier = Modifier.width(32.dp),
                            fontSize = 18.sp, fontWeight = FontWeight.Bold)
                        AmpArt(track, Modifier.size(46.dp), 9)
                        Column(Modifier.weight(1f)) {
                            Text(track.title, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Bold)
                            Text(track.artist, color = Color(0xFFB4BBC5), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Box(Modifier.size(36.dp).background(Orange, CircleShape), contentAlignment = Alignment.Center) {
                            Icon(Icons.Outlined.PlayArrow, null)
                        }
                    }
                }
            }
        }
        LaunchedEffect(tracks.isNullOrEmpty()) { withFrameNanos { }; runCatching { first.requestFocus() } }
    }
}

@Composable
internal fun AmpArt(track: AmpTrack, modifier: Modifier, corner: Int) {
    Box(modifier.clip(RoundedCornerShape(corner.dp)).background(SurfaceColor), contentAlignment = Alignment.Center) {
        if (track.cover == null) Icon(Icons.Outlined.GraphicEq, null, tint = Orange)
        else AsyncImage(track.cover, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    }
}
