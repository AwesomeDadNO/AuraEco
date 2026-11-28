package no.aura.launcher

import no.aura.box.t

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import android.view.WindowManager
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import java.io.IOException
import no.aura.os.v2.mediaserver.ConfinedMediaDataSource
import no.aura.os.v2.mediaserver.ServerPlayback
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import no.aura.corelink.*
import no.aura.os.v2.tmdb.MediaType
import no.aura.os.v2.tmdb.TmdbResult
import no.aura.os.v2.tmdb.TitleRef
import no.aura.os.v2.ultramax.*

internal class PlaybackSettings(context: Context, val auraCore: AuraCoreClient? = null, val auraProfile: String = "p_admin", val preferences: () -> no.aura.box.AuraPlaybackPreferences = { no.aura.box.AuraPlaybackPreferences() }, val autoSync: () -> Boolean = { true }) {
    private val prefs = context.getSharedPreferences("aura_playback", 0)
    private val store = KeystoreUltraCodeStore(context)
    private val legacyStore = KeystoreUltraCodeStore(prefs)
    private fun activeCode() = store.load() ?: legacyStore.load()?.also {
        if (store.save(it)) legacyStore.clear()
    }
    var initialized by mutableStateOf(false)
        private set
    var connected by mutableStateOf(false)
        private set
    val videoSourceConnected get() = connected || auraCore?.server != null
    val client = UltraMaxClient(UrlConnectionUltraHttp())

    suspend fun refresh() {
        connected = withContext(Dispatchers.IO) { activeCode() != null }
        initialized = true
    }

    suspend fun connect(raw: String): String {
        val code = UltraCode.parse(raw) ?: return t("Enter a valid UltraMax code.")
        if (client.verify(code) !is UltraResult.Ok) return t("Could not verify the UltraMax code.")
        val saved = withContext(Dispatchers.IO) { store.save(code) }
        if (saved) connected = true
        return if (saved) t("UltraMax is connected.") else "Kunne ikke lagre forbindelsen."
    }

    suspend fun disconnect() {
        withContext(Dispatchers.IO) { store.clear(); legacyStore.clear() }
        connected = false
    }

    suspend fun coreSources(ref: TitleRef, season: Int?, episode: Int?): List<UltraStream> {
        val core = auraCore?.takeIf { it.server != null } ?: return emptyList()
        val mediaId = coreMediaId(ref.key, season, episode) ?: return emptyList()
        val imdbId = (Catalog.details(ref) as? TmdbResult.Ok)?.value?.imdbId
        return core.resolve(mediaId, profileId = auraProfile, imdbId = imdbId).directStreams().map {
            UltraStream(it.label, "AuraCore", Quality.detect(it.quality), it.url)
        }
    }

    suspend fun ultraSources(ref: TitleRef, season: Int?, episode: Int?): List<UltraStream> {
        val code = withContext(Dispatchers.IO) { activeCode() } ?: return emptyList()
        val imdb = (Catalog.details(ref) as? TmdbResult.Ok)?.value?.imdbId
            ?.takeIf { UltraRoute.IMDB.matches(it) } ?: return emptyList()
        val route = if (ref.type == MediaType.MOVIE) UltraRoute.Movie(imdb)
        else UltraRoute.Episode(imdb, season?.takeIf { it in 1..999 } ?: return emptyList(),
            episode?.takeIf { it in 1..9999 } ?: return emptyList())
        return (client.streams(code, route) as? UltraResult.Ok)?.value.orEmpty()
    }

}

internal data class PlaySelection(
    val ref: TitleRef, val title: String, val season: Int?, val episode: Int?,
    val artwork: String? = null, val startMs: Long = 0, val startFraction: Float = 0f,
)

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun AuraBoxPlayer(
    selection: PlaySelection, settings: PlaybackSettings,
    serverSource: Pair<ServerMatch, ServerPlayback>?, syncScope: kotlinx.coroutines.CoroutineScope, nextEpisode: (() -> Unit)? = null, close: () -> Unit,
) {
    val context = LocalContext.current
    val auraCore = settings.auraCore
    val coreMediaId = coreMediaId(selection.ref.key, selection.season, selection.episode)
    val history = LocalViewingHistory.current
    val simkl = LocalSimkl.current.takeIf { LocalProfiles.current?.active == "main" }
    val rating by produceState<no.aura.os.v2.tmdb.TmdbDetails?>(null, selection.ref) {
        value = (Catalog.details(selection.ref) as? no.aura.os.v2.tmdb.TmdbResult.Ok)?.value
    }
    val serverPlayback = LocalMediaServers.current?.service?.libraryPlayback
    var useServer by remember(serverSource) { mutableStateOf(serverSource != null && serverPlayback != null) }
    var streams by remember(selection) { mutableStateOf<List<UltraStream>?>(null) }
    var ultraPending by remember(selection) { mutableStateOf(true) }
    var sourceIndex by remember(selection) { mutableIntStateOf(0) }
    var reloadSource by remember(selection) { mutableIntStateOf(0) }
    var playOnSwitch by remember(selection) { mutableStateOf(true) }
    val player = remember {
        ExoPlayer.Builder(context).setAudioAttributes(androidx.media3.common.AudioAttributes.DEFAULT, true).build().also { player ->
            val preferred = settings.preferences()
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .setPreferredAudioLanguage(preferred.audio.ifBlank { null })
                .setPreferredTextLanguage(preferred.subtitles.ifBlank { null })
                .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_TEXT, preferred.subtitles.isBlank())
                .setMaxVideoSize(Int.MAX_VALUE, preferred.height)
                .build()
        }
    }
    var resumePosition by remember { mutableLongStateOf(selection.startMs) }
    var fractionPending by remember { mutableStateOf(selection.startMs == 0L && selection.startFraction > 0f) }
    var hasFrame by remember(selection) { mutableStateOf(false) }
    val empty = !useServer && !ultraPending && streams?.let { sourceIndex >= it.size } == true
    fun switchSource(index: Int) {
        if (player.currentPosition > 0) resumePosition = player.currentPosition
        playOnSwitch = player.playWhenReady
        sourceIndex = index
        reloadSource++
    }
    LaunchedEffect(selection, useServer) {
        if (useServer && serverSource != null && serverPlayback != null) {
            val (match, handle) = serverSource
            val factory = DataSource.Factory {
                ConfinedPlayerSource(handle) {
                    ConfinedMediaDataSource(handle) {
                        serverPlayback.streamHeaders(ServerProfile, match.account, handle)
                    }
                }
            }
            player.setMediaSource(ProgressiveMediaSource.Factory(factory)
                .createMediaSource(MediaItem.fromUri(handle.url)), if (fractionPending) 0L else resumePosition.takeIf { it > 0 } ?: handle.entry.resumeMs ?: 0L)
            player.prepare()
            player.play()
        } else streams = settings.coreSources(selection.ref, selection.season, selection.episode)
    }
    LaunchedEffect(useServer, streams, sourceIndex, ultraPending) {
        val sources = streams ?: return@LaunchedEffect
        if (!useServer && ultraPending && sourceIndex >= sources.size) {
            val fallback = settings.ultraSources(selection.ref, selection.season, selection.episode)
            streams = sources + fallback
            ultraPending = false
        }
    }
    // Ambient mode must never start over a film or episode.
    DisposableEffect(Unit) {
        no.aura.box.VideoActivity.begin()
        onDispose { no.aura.box.VideoActivity.end() }
    }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() { hasFrame = true }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY && fractionPending && player.duration > 0) {
                    fractionPending = false
                    player.seekTo((player.duration * selection.startFraction.coerceIn(0f, .95f)).toLong())
                }
                if (playbackState == Player.STATE_ENDED) {
                    history?.save(selection, player.currentPosition, player.duration, complete = true)
                }
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (!isPlaying) history?.save(selection, player.currentPosition, player.duration)
            }
            override fun onPlayerError(error: PlaybackException) {
                if (player.currentPosition > 0) resumePosition = player.currentPosition
                if (useServer) useServer = false else {
                    playOnSwitch = true
                    sourceIndex++
                }
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            history?.save(selection, player.currentPosition, player.duration, player.playbackState == Player.STATE_ENDED)
            simkl?.playbackEnded(selection.ref, selection.season, selection.episode, player.currentPosition, player.duration)
            val position = player.currentPosition
            val duration = player.duration
            val completed = player.playbackState == Player.STATE_ENDED
            if (auraCore?.server != null && coreMediaId != null && settings.autoSync() && duration > 0 && position >= 5_000) {
                val status = if (completed || position.toDouble() / duration >= .95) "COMPLETED" else "PAUSED"
                syncScope.launch {
                    auraCore.syncProgress(coreMediaId, if (selection.season == null) "movie" else "tv", selection.title,
                        selection.season, selection.episode, position, duration, status, settings.auraProfile)
                }
            }
            player.release()
        }
    }
    LaunchedEffect(streams, sourceIndex, reloadSource) {
        val url = streams?.getOrNull(sourceIndex)?.playUrl() ?: return@LaunchedEffect
        val item = MediaItem.Builder().setUri(url)
        val path = android.net.Uri.parse(url).path.orEmpty()
        when {
            path.endsWith(".m3u8", ignoreCase = true) -> item.setMimeType(MimeTypes.APPLICATION_M3U8)
            path.endsWith(".mpd", ignoreCase = true) -> item.setMimeType(MimeTypes.APPLICATION_MPD)
        }
        player.setMediaItem(item.build(), resumePosition)
        player.playWhenReady = playOnSwitch
        player.prepare()
    }
    LaunchedEffect(player, auraCore?.server, coreMediaId) {
        if (auraCore?.server == null || coreMediaId == null) return@LaunchedEffect
        var savedProgress: Pair<Long, Boolean>? = null
        var lastSavedAt = 0L
        var lastPlaying: Boolean? = null
        var previousPublished = 0L
        while (true) {
            val now = System.currentTimeMillis()
            val position = player.currentPosition.coerceAtLeast(0)
            val duration = player.duration.coerceAtLeast(0)
            val playing = player.isPlaying
            if (playing != lastPlaying || now - previousPublished >= 15_000) {
                auraCore.publishRemoteState(mapOf("media_id" to coreMediaId, "title" to selection.title,
                    "season" to selection.season, "episode" to selection.episode, "position_ms" to position,
                    "duration_ms" to duration, "is_playing" to playing, "hlc_timestamp" to now))
                lastPlaying = playing
                previousPublished = now
            }
            val completed = player.playbackState == Player.STATE_ENDED
            val progress = position to completed
            if (settings.autoSync() && duration > 0 && (completed || position >= 5_000) && savedProgress != progress &&
                (completed || !playing || now - lastSavedAt >= 10_000)) {
                if (auraCore.syncProgress(coreMediaId, if (selection.season == null) "movie" else "tv", selection.title,
                    selection.season, selection.episode, position, duration,
                    if (completed) "COMPLETED" else if (playing) "WATCHING" else "PAUSED", settings.auraProfile) is CoreResult.Ok) {
                    savedProgress = progress
                    lastSavedAt = now
                }
            }
            kotlinx.coroutines.delay(5_000)
        }
    }
    LaunchedEffect(player, auraCore?.server) {
        if (auraCore?.server == null) return@LaunchedEffect
        while (true) {
            val status = auraCore.remoteEvents { command ->
                if (auraCore.isOurDevice(command["target_device_id"])) withContext(Dispatchers.Main) {
                    when (command["action"]) {
                        "PAUSE" -> player.pause()
                        "RESUME" -> player.play()
                        "SEEK" -> {
                            val position = ((command["payload"] as? Map<*, *>)?.get("position_ms") as? Number)?.toLong()
                            if (position != null && player.duration > 0) player.seekTo(position.coerceIn(0, player.duration))
                        }
                    }
                }
            }
            if (status == 401 || status == 403) break
            kotlinx.coroutines.delay(2_000)
        }
    }
    LaunchedEffect(player) {
        while (true) {
            kotlinx.coroutines.delay(15_000)
            if (player.isPlaying) history?.save(selection, player.currentPosition, player.duration)
        }
    }
    var resizeMode by remember { mutableIntStateOf(androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT) }
    Dialog(
        onDismissRequest = close,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        val view = LocalView.current
        DisposableEffect(view) {
            val window = (view.parent as? DialogWindowProvider)?.window
            window?.apply {
                setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
                setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.BLACK))
                clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                setDimAmount(0f)
                addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
                decorView.setBackgroundColor(android.graphics.Color.BLACK)
                decorView.setPadding(0, 0, 0, 0)
            }
            onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
        }
        TvViewport {
        Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            AndroidView(
                factory = {
                    PlayerView(it).apply {
                        setBackgroundColor(android.graphics.Color.BLACK)
                        setShutterBackgroundColor(android.graphics.Color.BLACK)
                        this.resizeMode = resizeMode
                        this.player = player
                        useController = false
                        keepScreenOn = true
                        isFocusable = false
                    }
                },
                update = {
                    if (it.resizeMode != resizeMode) {
                        it.resizeMode = resizeMode
                    }
                },
                modifier = Modifier.fillMaxSize(),
                onRelease = { it.player = null }
            )
            if (!hasFrame && !empty) {
                no.aura.box.ui.VideoLoadingSplash("AuraOS", selection.artwork ?:
                    no.aura.os.v2.tmdb.TmdbImages.url(no.aura.os.v2.tmdb.TmdbImages.HERO, rating?.backdropPath ?: rating?.posterPath))
            }
            if (empty) Text(no.aura.box.t("No source could be played."), color = Color.White)
            VideoControls(player, selection, streams.orEmpty(), sourceIndex,
                selectSource = ::switchSource, close = close, nextEpisode = nextEpisode, certification = rating?.certification.takeIf { hasFrame },
                descriptors = rating?.certificationDescriptors.orEmpty(),
                resizeMode = resizeMode,
                onSelectResizeMode = { resizeMode = it })
            Box(Modifier.align(Alignment.TopEnd).padding(18.dp)) {
                no.aura.box.LocalSportsBanner.current?.invoke()
            }
        }
        }
    }
}


// Media3 requests ranges through the same confined reader used by the legacy TV app.
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class ConfinedPlayerSource(
    private val handle: ServerPlayback, private val createReader: () -> ConfinedMediaDataSource,
) : BaseDataSource(true) {
    private var reader: ConfinedMediaDataSource? = null
    private var opened: DataSpec? = null
    private var position = 0L
    private var remaining = C.LENGTH_UNSET.toLong()

    override fun open(dataSpec: DataSpec): Long {
        if (dataSpec.uri != Uri.parse(handle.url)) throw IOException("Unexpected stream address")
        transferInitializing(dataSpec)
        reader = createReader()
        opened = dataSpec
        position = dataSpec.position
        remaining = dataSpec.length
        transferStarted(dataSpec)
        return remaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        val limit = if (remaining == C.LENGTH_UNSET.toLong()) length else minOf(remaining, length.toLong()).toInt()
        val count = (reader ?: throw IOException("Source is closed")).readAt(position, buffer, offset, limit)
        if (count > 0) {
            position += count
            if (remaining != C.LENGTH_UNSET.toLong()) remaining -= count
            bytesTransferred(count)
        }
        return count
    }

    override fun getUri(): Uri? = opened?.uri

    override fun close() {
        reader?.close()
        reader = null
        if (opened != null) {
            opened = null
            transferEnded()
        }
    }
}
