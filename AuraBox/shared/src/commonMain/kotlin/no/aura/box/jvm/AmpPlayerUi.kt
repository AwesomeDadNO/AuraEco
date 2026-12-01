package no.aura.box.jvm

import kotlinx.datetime.toLocalDateTime
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.IconButton
import no.aura.box.Device
import no.aura.box.LocalPlatform
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay
import no.aura.box.t
import no.aura.box.ui.Brand
import no.aura.box.ui.FilterButton
import no.aura.box.ui.PillDark
import no.aura.compat.URLEncoder

internal enum class AmpPlayerMode { Fullscreen, Lyrics, Screensaver }

@Composable
internal fun AmpFullscreenPlayer(player: AmpPlayer, mode: AmpPlayerMode, env: JvmEnv,
    settings: AmpScreensaverSettings, onModeChange: (AmpPlayerMode?) -> Unit) {
    val track = player.queue.getOrNull(player.index)
    val (position, duration) = rememberProgress(player)
    val ambient = mode == AmpPlayerMode.Screensaver
    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black).pointerInput(Unit) {
        awaitPointerEventScope { while (true) awaitPointerEvent() }
    }) {
        val compact = maxWidth < 600.dp
        val inset = if (compact) 14.dp else 36.dp
        if (ambient) {
            AmpScreensaver(player, env, settings, inset)
            val device = LocalPlatform.current.device
            if (device != Device.TV) {
                val closeFocus = remember { FocusRequester() }
                LaunchedEffect(device) { if (device == Device.DESKTOP) closeFocus.requestFocus() }
                IconButton({ onModeChange(null) }, Modifier.align(Alignment.TopStart).padding(inset).size(44.dp)
                    .focusRequester(closeFocus)
                    .clip(CircleShape).background(Brush.linearGradient(listOf(Color.White.copy(alpha = .26f), Color.Black.copy(alpha = .38f))))
                    .border(1.dp, Color.White.copy(alpha = .46f), CircleShape)) {
                    Icon(Icons.Rounded.Close, t("Exit screensaver mode"), tint = Color.White)
                }
            }
            return@BoxWithConstraints
        }
        if (track?.cover != null) {
            AsyncImage(track.cover, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop,
                alpha = if (mode == AmpPlayerMode.Lyrics) .22f else .72f)
        }
        Box(Modifier.matchParentSize().background(Brush.verticalGradient(
            0f to Color.Transparent, .48f to Color.Black.copy(alpha = .2f), 1f to Color.Black.copy(alpha = .94f)
        )))

        Column(Modifier.fillMaxSize().padding(horizontal = inset, vertical = if (compact) 12.dp else 22.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (mode == AmpPlayerMode.Lyrics) {
                Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(inset),
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(if (compact) .38f else .4f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        AmpArtwork(track, Modifier.widthIn(max = 260.dp).fillMaxWidth().aspectRatio(1f))
                        AmpTrackCaption(track, large = !compact)
                    }
                    AmpLyricsPanel(track, position, Modifier.weight(if (compact) .62f else .6f).fillMaxHeight())
                }
            } else {
                Spacer(Modifier.weight(1f))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    AmpArtwork(track, Modifier.size(if (compact) 56.dp else 80.dp))
                    AmpTrackCaption(track, large = !compact)
                }
            }

            AmpFullscreenTimeline(player, track, position, duration)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween) {
                AmpSideButton(Icons.Rounded.FullscreenExit, t("Exit fullscreen")) { onModeChange(null) }
                Row(horizontalArrangement = Arrangement.spacedBy(if (compact) 2.dp else 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    AmpSideButton(Icons.Rounded.Shuffle, t("Shuffle"), player.shuffle) { player.shuffle = !player.shuffle }
                    AmpSideButton(Icons.Rounded.SkipPrevious, t("Previous")) { player.previous() }
                    AmpSideButton(if (player.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        if (player.playing) t("Pause") else t("Play")) { player.toggle() }
                    AmpSideButton(Icons.Rounded.SkipNext, t("Next")) { player.next() }
                    val repeatIcon = if (player.repeatMode == no.aura.cortex.AuraRepeatMode.ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat
                    val repeatLabel = when (player.repeatMode) {
                        no.aura.cortex.AuraRepeatMode.ONE -> t("Repeat 1")
                        no.aura.cortex.AuraRepeatMode.ALL -> t("Repeat all")
                        else -> t("Repeat")
                    }
                    AmpSideButton(repeatIcon, repeatLabel, player.repeat) { player.cycleRepeat() }
                }
                AmpSideButton(Icons.Rounded.Lyrics, t("Lyrics"), mode == AmpPlayerMode.Lyrics) {
                    onModeChange(if (mode == AmpPlayerMode.Lyrics) AmpPlayerMode.Fullscreen else AmpPlayerMode.Lyrics)
                }
            }
        }
    }
}

@Composable
private fun AmpArtwork(track: AmpTrack?, modifier: Modifier, dimmed: Boolean = false) {
    Box(modifier.clip(RoundedCornerShape(12.dp)).background(PillDark), contentAlignment = Alignment.Center) {
        val cover = track?.cover
        if (cover != null) {
            AsyncImage(cover, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, alpha = if (dimmed) .66f else 1f)
        } else {
            Icon(Icons.Rounded.GraphicEq, null, tint = Color.White.copy(alpha = if (dimmed) .25f else .5f))
        }
    }
}

@Composable
private fun AmpTrackCaption(track: AmpTrack?, large: Boolean, dimmed: Boolean = false) {
    val brightness = if (dimmed) .64f else 1f
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(track?.title ?: t("Nothing playing"), color = Color.White.copy(alpha = brightness),
            fontSize = if (large) 28.sp else 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        track?.artist?.takeIf(String::isNotBlank)?.let {
            Text(it, color = Color.White.copy(alpha = .72f * brightness),
                fontSize = if (large) 17.sp else 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun AmpFullscreenTimeline(player: AmpPlayer, track: AmpTrack?, position: Long, duration: Long) {
    var seeking by remember(track?.id) { mutableStateOf<Float?>(null) }
    val progress = if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(clockText(seeking?.let { (it * duration).toLong() } ?: position), color = Color.White, fontSize = 12.sp)
        Slider(value = seeking ?: progress, onValueChange = { seeking = it },
            onValueChangeFinished = { seeking?.let(player::seekToFraction); seeking = null },
            enabled = player.inApp && duration > 0, modifier = Modifier.weight(1f).height(32.dp),
            colors = SliderDefaults.colors(thumbColor = Brand, activeTrackColor = Brand,
                inactiveTrackColor = Color.White.copy(alpha = .24f)))
        Text(clockText(duration), color = Color.White, fontSize = 12.sp)
    }
}

private data class AmpLyricLine(val timeMs: Long, val text: String)
private data class AmpLyrics(val synced: List<AmpLyricLine> = emptyList(), val plain: List<String> = emptyList())
private val lrcTimestamp = Regex("""\[(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?]""")

private suspend fun loadAmpLyrics(track: AmpTrack): AmpLyrics {
    if (track.artist.isBlank() || track.title.isBlank()) return AmpLyrics()
    val query = buildList {
        add("artist_name=${URLEncoder.encode(track.artist, "UTF-8")}")
        add("track_name=${URLEncoder.encode(track.title, "UTF-8")}")
        track.album?.takeIf(String::isNotBlank)?.let { add("album_name=${URLEncoder.encode(it, "UTF-8")}") }
        track.durationSec?.let { add("duration=$it") }
    }.joinToString("&")
    val reply = ampJson("https://lrclib.net/api/get?$query") ?: return AmpLyrics()
    val synced = reply.optString("syncedLyrics").lineSequence().flatMap { row ->
        val text = row.replace(lrcTimestamp, "").trim()
        lrcTimestamp.findAll(row).map { tag ->
            val minutes = tag.groupValues[1].toLong()
            val seconds = tag.groupValues[2].toLong()
            val fraction = tag.groupValues[3].padEnd(3, '0').toLong()
            AmpLyricLine((minutes * 60 + seconds) * 1_000 + fraction, text)
        }
    }.sortedBy { it.timeMs }.toList()
    val plain = reply.optString("plainLyrics").takeUnless { it == "null" }.orEmpty()
    return AmpLyrics(synced, plain.lines().dropLastWhile(String::isBlank))
}

@Composable
private fun AmpLyricsPanel(track: AmpTrack?, position: Long, modifier: Modifier = Modifier) {
    var lyrics by remember(track) { mutableStateOf<AmpLyrics?>(null) }
    LaunchedEffect(track) { lyrics = track?.let { loadAmpLyrics(it) } ?: AmpLyrics() }
    val result = lyrics
    val synced = result?.synced.orEmpty()
    val lines = if (synced.isNotEmpty()) synced.map { it.text } else result?.plain.orEmpty()
    val activeLine = synced.indexOfLast { position >= it.timeMs }
    val list = rememberLazyListState()
    LaunchedEffect(activeLine) {
        if (activeLine >= 0) list.animateScrollToItem((activeLine - 2).coerceAtLeast(0))
    }
    Box(modifier.clip(RoundedCornerShape(18.dp)).background(PillDark.copy(alpha = .90f)).padding(16.dp)) {
        if (lines.isEmpty()) {
            Text(if (result == null) t("Loading lyrics …") else t("Lyrics unavailable"),
                Modifier.align(Alignment.Center), color = Color.White.copy(alpha = .65f))
        } else {
            LazyColumn(Modifier.fillMaxSize(), state = list, verticalArrangement = Arrangement.spacedBy(14.dp)) {
                itemsIndexed(lines) { index, line ->
                    Text(line, fontSize = 18.sp, lineHeight = 24.sp,
                        fontWeight = if (index == activeLine) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (index == activeLine || synced.isEmpty()) Color.White else Color.White.copy(alpha = .53f))
                }
            }
        }
    }
}

private val screensaverClips = listOf(
    "cyberpunk-bedroom", "cozy-bedroom-at-night", "anime-town-rainfall", "colorful-sunset-on-street",
    "hydrangeas-rain", "forgotten-gas-station", "rooftop-anime-sunset", "anime-train-at-sunset",
    "sunset-samurai", "chasing-freedom-at-sunset", "orange-train-at-sunset", "breath-of-the-wild", "great-deku-tree",
)

/** Where ambient mode may start by itself. */
internal enum class AmbientScope { OFF, AMP, SYSTEM }

/** Ambient mode (formerly "screensaver"): when it starts, after how long, and which background loops. */
internal class AmpScreensaverSettings(private val prefs: JvmPrefs) {
    var autoMinutes by mutableIntStateOf(prefs.getString("auto")?.toIntOrNull()?.takeIf { it in AUTO_CHOICES } ?: 0)
        private set
    /** OFF = only when opened by hand, AMP = while AuraAmp music plays, SYSTEM = whenever AuraBox is idle. */
    var scope by mutableStateOf(prefs.getString("scope")?.let { v -> AmbientScope.entries.firstOrNull { it.name == v } }
        ?: if (autoMinutes > 0) AmbientScope.AMP else AmbientScope.OFF)
        private set
    fun chooseScope(value: AmbientScope) {
        scope = value
        prefs.putString("scope", value.name)
        if (value != AmbientScope.OFF && autoMinutes == 0) setAuto(5)
    }
    companion object { val AUTO_CHOICES = setOf(1, 3, 5, 10, 15) }
    var shuffleMinutes by mutableIntStateOf(prefs.getString("shuffle")?.toIntOrNull()?.takeIf { it in setOf(0, 1, 3) } ?: 1)
        private set
    var selected by mutableStateOf(prefs.getString("clip")?.takeIf { it in screensaverClips } ?: screensaverClips.first())
        private set

    fun setAuto(minutes: Int) { autoMinutes = minutes; prefs.putString("auto", minutes.toString()) }
    fun setShuffle(minutes: Int) { shuffleMinutes = minutes; prefs.putString("shuffle", minutes.toString()) }
    fun choose(clip: String) { selected = clip; prefs.putString("clip", clip) }
}

@Composable
private fun BoxScope.AmpScreensaver(player: AmpPlayer, env: JvmEnv, settings: AmpScreensaverSettings, inset: androidx.compose.ui.unit.Dp) {
    var options by remember { mutableStateOf(false) }
    var clip by remember { mutableStateOf(settings.selected) }
    LaunchedEffect(settings.selected, settings.shuffleMinutes) {
        clip = settings.selected
        if (settings.shuffleMinutes > 0) {
            while (true) {
                delay(settings.shuffleMinutes * 60_000L)
                clip = screensaverClips.filterNot { it == clip }.random()
            }
        }
    }
    env.ScreensaverVideo("files/screensaver/$clip.mp4", Modifier.matchParentSize())
    val platform = LocalPlatform.current
    val weather = remember(platform) { no.aura.box.LocalWeather(platform) }
    LaunchedEffect(weather) { while (true) { weather.refresh(); delay(30 * 60_000L) } }
    Box(Modifier.align(Alignment.TopEnd).padding(inset).clip(RoundedCornerShape(14.dp))
        .background(PillDark.copy(alpha = .70f)).padding(horizontal = 12.dp, vertical = 7.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            var now by remember { mutableStateOf(kotlin.time.Clock.System.now()) }
            LaunchedEffect(Unit) { while (true) { now = kotlin.time.Clock.System.now(); delay(15_000) } }
            val local = now.toLocalDateTime(kotlinx.datetime.TimeZone.currentSystemDefault())
            Text("${local.hour.toString().padStart(2, '0')}:${local.minute.toString().padStart(2, '0')}",
                fontWeight = FontWeight.SemiBold)
            no.aura.box.WeatherWidget(weather)
        }
    }
    val playerWidth = 380.dp
    val playerScale = .675f
    val panelWidth = playerWidth * playerScale
    Column(Modifier.align(Alignment.BottomEnd).padding(inset).widthIn(max = panelWidth),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (options) {
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(PillDark).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp)) {
                AmbientSettingsPanel(settings)
                Box(Modifier.align(Alignment.CenterHorizontally)) {
                    AmpSideButton(Icons.Rounded.Close, t("Close")) { options = false }
                }
            }
        }
        val density = LocalDensity.current
        Box(Modifier.align(Alignment.End)) {
            CompositionLocalProvider(LocalDensity provides Density(density.density * playerScale, density.fontScale)) {
                Box(Modifier.widthIn(max = playerWidth).fillMaxWidth()) {
                    NowPlayingCard(player, onModeChange = {}, onScreensaverSettings = { options = !options })
                }
            }
        }
    }
}


/** Ambient mode settings: when it starts by itself, after how long, and the background (shuffle or a fixed one). */
@Composable
internal fun AmbientSettingsPanel(settings: AmpScreensaverSettings) {
    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Text(t("Start ambient mode"), fontWeight = FontWeight.SemiBold)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterButton(t("Only by hand"), settings.scope == AmbientScope.OFF) { settings.chooseScope(AmbientScope.OFF) }
            FilterButton(t("While AuraAmp plays"), settings.scope == AmbientScope.AMP) { settings.chooseScope(AmbientScope.AMP) }
            FilterButton(t("Everywhere in AuraBox"), settings.scope == AmbientScope.SYSTEM) { settings.chooseScope(AmbientScope.SYSTEM) }
        }
        if (settings.scope != AmbientScope.OFF) {
            Text(t("After"), fontWeight = FontWeight.SemiBold)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(1, 3, 5, 10, 15).forEach { minutes ->
                    FilterButton("$minutes min", settings.autoMinutes == minutes) { settings.setAuto(minutes) }
                }
            }
            Text(t("Never while a video is playing."), color = Color.LightGray, fontSize = 12.sp)
        }
        Text(t("Change background"), fontWeight = FontWeight.SemiBold)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(1, 3, 0).forEach { minutes ->
                FilterButton(if (minutes == 0) t("Choose") else t("Every %s min", minutes.toString()), settings.shuffleMinutes == minutes) { settings.setShuffle(minutes) }
            }
        }
        if (settings.shuffleMinutes == 0) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                screensaverClips.forEach { slug ->
                    FilterButton(slug.replace('-', ' ').replaceFirstChar { it.uppercase() }, settings.selected == slug) { settings.choose(slug) }
                }
            }
        }
    }
}
