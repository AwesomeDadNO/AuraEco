package no.aura.launcher

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.*
import androidx.compose.ui.unit.dp
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import kotlinx.coroutines.delay
import no.aura.box.ui.VideoCertification
import no.aura.box.ui.VideoPlayerControls
import no.aura.os.v2.ultramax.UltraStream
import java.util.Locale

internal fun videoSourceLabel(index: Int, quality: String, name: String, detail: String): String =
    listOf(quality, name, detail.lineSequence().firstOrNull().orEmpty())
        .map { it.replace(Regex("https?://\\S+", RegexOption.IGNORE_CASE), "").trim() }
        .filter(String::isNotBlank).distinct().joinToString(" · ").take(82)
        .ifBlank { "Kilde" }.let { "${index + 1}. $it" }

internal fun seekVideoPosition(time: Long, offset: Long, duration: Long): Long =
    (time + offset).coerceIn(0L, duration.coerceAtLeast(0L))

private data class VideoTrack(val group: Tracks.Group?, val index: Int, val label: String, val enabled: Boolean = true)

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun VideoControls(player: Player, selection: PlaySelection, streams: List<UltraStream>, sourceIndex: Int,
    selectSource: (Int) -> Unit, close: () -> Unit, nextEpisode: (() -> Unit)?,
    certification: String? = null, descriptors: List<String> = emptyList()) {
    var playing by remember(player) { mutableStateOf(player.isPlaying) }
    no.aura.box.RecordPlayback(playing, if (selection.ref.type == no.aura.os.v2.tmdb.MediaType.MOVIE)
        no.aura.box.PlaybackMedium.Movie else no.aura.box.PlaybackMedium.Series)
    var tracks by remember(player) { mutableStateOf(player.currentTracks) }
    var parameters by remember(player) { mutableStateOf(player.trackSelectionParameters) }
    var time by remember(player) { mutableLongStateOf(0L) }
    var duration by remember(player) { mutableLongStateOf(0L) }
    var shown by remember(selection) { mutableStateOf(true) }
    var optionsOpen by remember(selection) { mutableStateOf(false) }
    var interaction by remember { mutableIntStateOf(0) }
    val play = remember { FocusRequester() }
    val wake = remember { FocusRequester() }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
            override fun onTracksChanged(updated: Tracks) { tracks = updated }
            override fun onTrackSelectionParametersChanged(value: androidx.media3.common.TrackSelectionParameters) { parameters = value }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }
    LaunchedEffect(player) {
        while (true) {
            time = player.currentPosition.coerceAtLeast(0L)
            duration = player.duration.coerceAtLeast(0L)
            delay(250)
        }
    }
    LaunchedEffect(playing, shown, optionsOpen, interaction) {
        if (playing && shown && !optionsOpen) { delay(6_000L); shown = false }
    }
    LaunchedEffect(shown) {
        withFrameNanos { }
        if (shown) play.requestFocus() else wake.requestFocus()
    }

    fun seek(position: Long) {
        if (player.isCurrentMediaItemSeekable) player.seekTo(seekVideoPosition(position, 0, duration))
        interaction++
    }
    fun choices(type: Int): List<VideoTrack> = buildList {
        add(VideoTrack(null, 0, "Automatisk"))
        if (type == C.TRACK_TYPE_TEXT) add(VideoTrack(null, 0, "Av", enabled = false))
        tracks.groups.filter { it.type == type }.forEach { group ->
            repeat(group.length) { index ->
                if (group.isTrackSupported(index)) {
                    val format = group.getTrackFormat(index)
                    val language = format.language?.takeUnless { it == "und" }?.let {
                        Locale.forLanguageTag(it).getDisplayName(Locale.forLanguageTag("nb")).replaceFirstChar(Char::uppercase)
                    }
                    val label = listOfNotNull(language, format.label).distinct().joinToString(" · ").ifBlank { "Ukjent språk" }
                    add(VideoTrack(group, index, label))
                }
            }
        }
    }
    fun selected(options: List<VideoTrack>, type: Int) = when {
        type in parameters.disabledTrackTypes -> options.indexOfFirst { !it.enabled }
        else -> options.indexOfFirst { it.group?.isTrackSelected(it.index) == true }.coerceAtLeast(0)
    }
    fun changeTrack(options: List<VideoTrack>, type: Int, index: Int) {
        val option = options.getOrNull(index) ?: return
        val builder = player.trackSelectionParameters.buildUpon().clearOverridesOfType(type)
            .setTrackTypeDisabled(type, !option.enabled)
        option.group?.let { builder.setOverrideForType(TrackSelectionOverride(it.mediaTrackGroup, option.index)) }
        player.trackSelectionParameters = builder.build()
    }
    val audio = choices(C.TRACK_TYPE_AUDIO)
    val text = choices(C.TRACK_TYPE_TEXT)
    Box(Modifier.fillMaxSize().onPreviewKeyEvent { event ->
        if (event.type != KeyEventType.KeyDown) false
        else if (!shown && event.key in setOf(Key.DirectionCenter, Key.DirectionUp, Key.DirectionDown, Key.DirectionLeft, Key.DirectionRight, Key.Enter)) {
            shown = true
            true
        } else {
            interaction++
            false
        }
    }) {
        VideoCertification(certification, descriptors, time, Modifier.align(Alignment.TopStart).padding(start = 22.dp, top = 92.dp))
        if (!shown) Box(Modifier.fillMaxSize().focusRequester(wake).clickable { shown = true })
        else VideoPlayerControls(
            title = selection.title, subtitle = selection.episode?.let { "S${selection.season} · E$it" }, artwork = selection.artwork,
            positionMs = time, durationMs = duration, playing = playing,
            audioTracks = audio.mapIndexed { index, track -> index to track.label },
            selectedAudio = selected(audio, C.TRACK_TYPE_AUDIO),
            selectAudio = { changeTrack(audio, C.TRACK_TYPE_AUDIO, it) },
            subtitleTracks = text.mapIndexed { index, track -> index to track.label },
            selectedSubtitle = selected(text, C.TRACK_TYPE_TEXT),
            selectSubtitle = { changeTrack(text, C.TRACK_TYPE_TEXT, it) },
            sources = streams.mapIndexed { index, source -> videoSourceLabel(index, source.quality.label, source.label, source.detail) },
            selectedSource = sourceIndex, selectSource = selectSource,
            seekTo = ::seek, skipBack = { seek(seekVideoPosition(time, -10_000L, duration)) },
            skipForward = { seek(seekVideoPosition(time, 10_000L, duration)) },
            togglePlay = {
                if (player.playWhenReady) player.pause()
                else {
                    if (player.playbackState == Player.STATE_ENDED) player.seekTo(0L)
                    player.play()
                }
                interaction++
            },
            close = close, nextEpisode = nextEpisode, playButtonModifier = Modifier.focusRequester(play),
            onOptionsChanged = { optionsOpen = it },
        )
    }
}
