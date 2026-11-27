package no.aura.launcher

import android.content.Context
import android.net.Uri
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import kotlinx.coroutines.delay
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import org.json.JSONArray
import java.io.File

internal class AmpAmbientSettings(private val context: Context) {
    private val prefs = context.getSharedPreferences("aura_amp_ambient", 0)
    var timeout by mutableIntStateOf(prefs.getInt("timeout", 3)); private set
    var shuffleMinutes by mutableIntStateOf(prefs.getInt("shuffleMinutes", if (prefs.getInt("scene", 0) == 0) 1 else 0)); private set
    var selected by mutableIntStateOf(prefs.getInt("selected", if (prefs.getInt("scene", 0) > 0) prefs.getInt("scene", 0) - 1 else 2)); private set
    private var imported by mutableStateOf(runCatching {
        val values = JSONArray(prefs.getString("videos", "[]"))
        List(values.length()) { Uri.parse(values.getString(it)) }
    }.getOrDefault(emptyList()))
    private var uploaded by mutableStateOf<List<Uri>>(emptyList())
    fun refreshUploads() {
        val root = context.getExternalFilesDir(null) ?: return
        val folder = File(root, "Screensavers")
        folder.mkdirs()
        uploaded = folder.listFiles().orEmpty()
            .filter { it.isFile && it.extension.lowercase() in setOf("mp4", "webm", "mkv") }
            .sortedBy { it.name }.map(Uri::fromFile)
    }
    private val bundled = context.assets.list("screensaver").orEmpty().filter { it.endsWith(".mp4") }.sorted()
    val clips: List<Pair<String, Uri>> get() =
        listOf("Regn i skogen" to R.raw.ambient_forest, "Solnedgangstog" to R.raw.ambient_train).map { (title, id) ->
            title to Uri.parse("android.resource://${context.packageName}/$id")
        } + bundled.map { filename ->
            filename.removeSuffix(".mp4").replace('-', ' ').replaceFirstChar { it.uppercase() } to
                Uri.parse("asset:///screensaver/$filename")
        } + (imported + uploaded).distinct().mapIndexed { index, uri -> "Importert ${index + 1}" to uri }

    fun timeout(value: Int) { timeout = value; prefs.edit().putInt("timeout", value).apply() }
    fun shuffle(value: Int) { shuffleMinutes = value; prefs.edit().putInt("shuffleMinutes", value).apply() }
    fun choose(value: Int) { selected = value; prefs.edit().putInt("selected", value).apply() }
}

@Composable
private fun AmbientOptions(settings: AmpAmbientSettings, close: () -> Unit) {
    val focus = remember { FocusRequester() }
    Column(Modifier.fillMaxWidth().background(Color(0xFF2A2D2F), RoundedCornerShape(18.dp))
        .heightIn(max = 300.dp).verticalScroll(rememberScrollState()).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Start automatisk", fontWeight = FontWeight.SemiBold)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(1, 3, 5, 0).forEachIndexed { index, minutes ->
                FilterButton(if (minutes == 0) "Manuelt" else "$minutes min", settings.timeout == minutes,
                    modifier = if (index == 0) Modifier.focusRequester(focus) else Modifier) { settings.timeout(minutes) }
            }
        }
        Text("Bytt skjermsparer", fontWeight = FontWeight.SemiBold)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(1, 3, 0).forEach { minutes ->
                FilterButton(if (minutes == 0) "Velg" else "$minutes min", settings.shuffleMinutes == minutes) {
                    settings.shuffle(minutes)
                }
            }
        }
        if (settings.shuffleMinutes == 0) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                settings.clips.forEachIndexed { index, clip ->
                    item(key = clip.second.toString()) { FilterButton(clip.first, settings.selected == index) { settings.choose(index) } }
                }
            }
        }
        IconButton(close, Modifier.align(Alignment.CenterHorizontally).size(36.dp)) { Icon(Icons.Outlined.Close, "Lukk skjermsparerinnstillinger") }
    }
    LaunchedEffect(Unit) { withFrameNanos { }; focus.requestFocus() }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun AmpAmbient(settings: AmpAmbientSettings, amp: AmpPlayer, close: () -> Unit) {
    val context = LocalContext.current
    val focus = remember { FocusRequester() }
    var showSettings by remember { mutableStateOf(false) }
    LaunchedEffect(settings) { settings.refreshUploads() }
    val clips = settings.clips
    var clip by remember { mutableIntStateOf(settings.selected) }
    var failed by remember { mutableStateOf(false) }
    val player = remember(context) {
        ExoPlayer.Builder(context).build().apply {
            volume = 0f
            repeatMode = Player.REPEAT_MODE_ONE
            addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) { failed = true }
                override fun onRenderedFirstFrame() { failed = false }
            })
        }
    }
    LaunchedEffect(clips, settings.selected, settings.shuffleMinutes) {
        clip = settings.selected.coerceIn(0, clips.lastIndex.coerceAtLeast(0))
        if (settings.shuffleMinutes > 0 && clips.size > 1) {
            while (true) {
                delay(settings.shuffleMinutes * 60_000L)
                val next = kotlin.random.Random.nextInt(clips.lastIndex)
                clip = if (next >= clip) next + 1 else next
            }
        }
    }
    LaunchedEffect(player, clips.getOrNull(clip)?.second) {
        clips.getOrNull(clip)?.let { (_, uri) ->
            player.setMediaItem(MediaItem.fromUri(uri))
            player.prepare()
            player.play()
        }
    }
    DisposableEffect(player) { onDispose { player.release() } }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)) {
        val view = androidx.compose.ui.platform.LocalView.current
        SideEffect { (view.parent as? DialogWindowProvider)?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
        BackHandler(showSettings) { showSettings = false }
        var position by remember { mutableLongStateOf(0L) }
        var duration by remember { mutableLongStateOf(0L) }
        LaunchedEffect(amp) {
            while (true) {
                position = amp.position()
                duration = amp.duration()
                delay(250)
            }
        }
        fun time(value: Long): String {
            val seconds = value / 1000
            return "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
        }
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            AndroidView(factory = { PlayerView(it).apply {
                useController = false
                resizeMode = androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                this.player = player
                isFocusable = false
            } }, modifier = Modifier.fillMaxSize())
            if (failed || clips.isEmpty()) Image(painterResource(R.drawable.hero_nattlys), null,
                Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            Column(Modifier.align(Alignment.BottomEnd).padding(18.dp).width(382.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (showSettings) AmbientOptions(settings) { showSettings = false }
                Column(Modifier.fillMaxWidth().background(Color(0xFF2A2D2F), RoundedCornerShape(18.dp)).padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val track = amp.queue.getOrNull(amp.index)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(track?.let { "${it.title} · ${it.artist}" } ?: "Ingen musikk valgt",
                            Modifier.weight(1f), fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        IconButton({ showSettings = !showSettings }, Modifier.focusRequester(focus).size(38.dp)) {
                            Icon(Icons.Outlined.Settings, "Skjermsparerinnstillinger")
                        }
                    }
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { AmpTransportControls(amp) }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(time(position), fontSize = 11.sp)
                        Slider(if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f,
                            amp::seekToFraction, Modifier.weight(1f).height(28.dp), enabled = duration > 0,
                            colors = SliderDefaults.colors(thumbColor = Orange, activeTrackColor = Orange))
                        Text(time(duration), fontSize = 11.sp)
                    }
                }
            }
        }
        LaunchedEffect(showSettings) { if (!showSettings) { withFrameNanos { }; focus.requestFocus() } }
    }
}
