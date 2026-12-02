package com.aura.amp.player

import com.aura.amp.i18n.tr

import android.content.Context
import android.content.ComponentName
import android.net.Uri
import java.io.File
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.core.content.ContextCompat
import com.aura.amp.AuraMediaService
import com.aura.amp.AuraWidgetEngine
import com.google.common.util.concurrent.ListenableFuture
import com.aura.amp.AuraConnectManager
import com.aura.amp.data.DownloadManager
import com.aura.amp.data.LocalAudioManager
import com.aura.amp.repository.EclipseManager
import com.aura.amp.ui.model.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class RepeatMode(val wireValue: String) {
    OFF("off"),
    ALL("all"),
    ONE("one");

    companion object {
        fun fromWire(mode: String?, on: Boolean?): RepeatMode = when (mode?.lowercase()) {
            "off" -> OFF
            "all" -> ALL
            "one" -> ONE
            else -> if (on == true) ALL else OFF
        }
    }
}

/**
 * Single-player audio engine with a real queue: next / previous, shuffle, and repeat (off / all / one) with
 * automatic advance when a track ends. Playback URLs still resolve through [EclipseManager] (full stream, with
 * preview fallback). The queue is kept as a stable [baseQueue] plus a [playOrder] permutation so that shuffling,
 * "play next" and "add to queue" never invalidate indices.
 */
object AudioPlayerManager {
    private val scope = CoroutineScope(Dispatchers.Main)
    private var appContext: Context? = null
    private var mediaController: MediaController? = null
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var pendingPlayback: Triple<MediaItem, String, String>? = null
    private var activeFallbackUrl: String = ""

    private val _currentTrack = MutableStateFlow<Track?>(null)
    val currentTrack: StateFlow<Track?> = _currentTrack.asStateFlow()

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    private val _progressFraction = MutableStateFlow(0f)
    val progressFraction: StateFlow<Float> = _progressFraction.asStateFlow()

    private val _durationMs = MutableStateFlow(30000L)
    val durationMs: StateFlow<Long> = _durationMs.asStateFlow()

    private val _shuffle = MutableStateFlow(false)
    val shuffle: StateFlow<Boolean> = _shuffle.asStateFlow()

    private val _repeatMode = MutableStateFlow(RepeatMode.OFF)
    val repeatMode: StateFlow<RepeatMode> = _repeatMode.asStateFlow()

    private val _queue = MutableStateFlow<List<Track>>(emptyList())
    val queue: StateFlow<List<Track>> = _queue.asStateFlow()

    // Playback order over baseQueue indices; pos is the current position within it.
    private var baseQueue: List<Track> = emptyList()
    private var playOrder: List<Int> = emptyList()
    private var pos: Int = -1

    // ---- AuraPlay mirror -----------------------------------------------------------------------------------------
    // While casting, the state flows above show the TV (song, position, queue, shuffle, repeat) and the transport
    // functions below control the TV, so every player UI (full screen, mini player, queue) follows the cast as-is.
    // The phone's own queue is kept untouched and shown again when casting ends.

    @Volatile private var mirroring = false
    private var mirrorJob: kotlinx.coroutines.Job? = null
    private var localSnapshot: LocalSnapshot? = null
    private var remoteAnchor: AuraConnectManager.RemoteState? = null

    private data class LocalSnapshot(
        val track: Track?, val playing: Boolean, val progress: Float, val durationMs: Long,
        val shuffle: Boolean, val repeat: RepeatMode, val queue: List<Track>,
    )

    private fun startMirror() {
        if (mirrorJob != null) return
        mirrorJob = scope.launch {
            kotlinx.coroutines.flow.combine(AuraConnectManager.connectedTo, AuraConnectManager.remote) { device, state -> device to state }
                .collect { (device, state) ->
                    when {
                        device != null && state != null -> applyRemote(state)
                        device == null && mirroring -> leaveMirror()
                    }
                }
        }
    }

    private fun applyRemote(state: AuraConnectManager.RemoteState) {
        if (!mirroring) {
            localSnapshot = LocalSnapshot(_currentTrack.value, _isPlaying.value, _progressFraction.value, _durationMs.value,
                _shuffle.value, _repeatMode.value, _queue.value)
            mirroring = true
        }
        remoteAnchor = state
        val items = state.queueItems.map { item ->
            Track(id = item.id.ifBlank { "tv:${item.title}|${item.artist}" }, title = item.title, artist = item.artist,
                coverUrl = item.cover, origin = "cast")
        }
        _currentTrack.value = if (state.title.isBlank()) null else Track(
            id = items.firstOrNull()?.id ?: "tv:current", title = state.title, artist = state.artist, album = state.album,
            coverUrl = state.artwork, origin = "cast", durationSeconds = (state.durationMs / 1000).toInt(),
        )
        _isPlaying.value = state.playing
        _durationMs.value = state.durationMs.coerceAtLeast(1000L)
        _progressFraction.value = remoteFraction(state)
        _shuffle.value = state.shuffle
        _repeatMode.value = state.repeatMode
        _queue.value = items
        appContext?.let { ctx ->
            val posMs = (remoteFraction(state) * _durationMs.value).toLong()
            AuraWidgetEngine.syncFromPlayer(
                context = ctx,
                track = _currentTrack.value,
                playing = state.playing,
                positionMs = posMs,
                durationMs = state.durationMs,
                castDeviceName = AuraConnectManager.connectedTo.value?.name,
            )
        }
    }

    private fun leaveMirror() {
        mirroring = false
        remoteAnchor = null
        localSnapshot?.let { s ->
            _currentTrack.value = s.track
            _isPlaying.value = mediaController?.isPlaying ?: false
            _progressFraction.value = s.progress
            _durationMs.value = s.durationMs
            _shuffle.value = s.shuffle
            _repeatMode.value = s.repeat
            _queue.value = baseQueue.ifEmpty { s.queue }
            appContext?.let { ctx ->
                AuraWidgetEngine.syncFromPlayer(
                    context = ctx,
                    track = s.track,
                    playing = _isPlaying.value,
                    positionMs = mediaController?.currentPosition?.coerceAtLeast(0L) ?: (s.progress * s.durationMs).toLong(),
                    durationMs = s.durationMs,
                )
            }
        }
        localSnapshot = null
    }

    /** The TV's position now: its last report, plus the time since then while it plays. */
    private fun remoteFraction(state: AuraConnectManager.RemoteState): Float {
        if (state.durationMs <= 0) return 0f
        val elapsed = if (state.playing) System.currentTimeMillis() - state.updatedAt else 0L
        return ((state.positionMs + elapsed).toFloat() / state.durationMs).coerceIn(0f, 1f)
    }

    fun init(context: Context) {
        val app = context.applicationContext
        appContext = app
        startMirror()
        if (mediaController != null || controllerFuture != null) return
        val token = SessionToken(app, ComponentName(app, AuraMediaService::class.java))
        controllerFuture = MediaController.Builder(app, token).buildAsync().also { future ->
            future.addListener({
                try {
                    mediaController = future.get().also { controller ->
                        controller.addListener(object : Player.Listener {
                            override fun onIsPlayingChanged(isPlaying: Boolean) {
                                if (!mirroring) _isPlaying.value = isPlaying
                            }

                            override fun onPlaybackStateChanged(playbackState: Int) {
                                val current = mediaController ?: return
                                if (mirroring) return
                                _durationMs.value = current.duration.coerceAtLeast(1000L)
                                if (playbackState == Player.STATE_ENDED) onTrackCompleted()
                            }

                            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                                val fallback = activeFallbackUrl
                                if (fallback.isNotBlank()) playUrl(appContext, fallback, "", _currentTrack.value)
                                else _isPlaying.value = false
                            }
                        })
                    }
                    pendingPlayback?.let { (item, fallback, _) ->
                        activeFallbackUrl = fallback
                        mediaController?.setMediaItem(item)
                        mediaController?.prepare()
                        startAtOnce()?.let { mediaController?.seekTo(it) }
                        if (startPausedOnce()) _isPlaying.value = false else mediaController?.play()
                        pendingPlayback = null
                    }
                } catch (_: Exception) {
                    controllerFuture = null
                    _isPlaying.value = false
                }
            }, ContextCompat.getMainExecutor(app))
        }
    }

    // ---- Queue entry points -------------------------------------------------

    // One-shot start options for the next load (AuraPlay hand-back from a TV: same song, same second).
    private var startAtMs = 0L
    private var startPaused = false
    private fun startAtOnce(): Long? = startAtMs.takeIf { it > 0 }.also { startAtMs = 0L }
    private fun startPausedOnce(): Boolean = startPaused.also { startPaused = false }

    /** Leave the TV mirror right away (before starting local playback after a hand-back). */
    fun endMirror() { if (mirroring) leaveMirror() }

    /** Load [tracks] paused at [positionMs] (the TV was paused when the music moved back here). */
    fun loadQueue(tracks: List<Track>, positionMs: Long = 0L) {
        if (tracks.isEmpty()) return
        startPaused = true
        playQueue(tracks, 0, null, positionMs)
    }

    /** Replace the queue with [tracks] and start playing [startIndex] (from [startPositionMs] into it). */
    fun playQueue(tracks: List<Track>, startIndex: Int = 0, context: Context? = null, startPositionMs: Long = 0L) {
        context?.let { appContext = it.applicationContext }
        if (tracks.isEmpty()) return
        // AuraPlay: while casting, the TV plays it (the phone stays quiet, like a speaker you moved the music to).
        if (AuraConnectManager.isCasting) {
            AuraConnectManager.castQueue(tracks, startIndex.coerceIn(0, tracks.lastIndex))
            return
        }
        baseQueue = tracks
        _queue.value = tracks
        buildOrder(startIndex.coerceIn(0, tracks.lastIndex))
        startAtMs = startPositionMs.coerceAtLeast(0L)
        playCurrent()
    }

    /** Play a single track (its own one-item queue). Kept for existing callers. */
    fun playTrack(track: Track, context: Context? = null) = playQueue(listOf(track), 0, context)

    /** Append a track to the end of the queue. Starts playback if the queue was empty. */
    fun addToQueue(track: Track, context: Context? = null) {
        context?.let { appContext = it.applicationContext }
        if (AuraConnectManager.queue(track, next = false)) return
        if (baseQueue.isEmpty()) { playQueue(listOf(track)); return }
        baseQueue = baseQueue + track
        _queue.value = baseQueue
        playOrder = playOrder + (baseQueue.lastIndex)
    }

    /** Insert a track right after the current one so it plays next. Starts playback if the queue was empty. */
    fun playNext(track: Track, context: Context? = null) {
        context?.let { appContext = it.applicationContext }
        if (AuraConnectManager.queue(track, next = true)) return
        if (baseQueue.isEmpty()) { playQueue(listOf(track)); return }
        baseQueue = baseQueue + track
        _queue.value = baseQueue
        val newIdx = baseQueue.lastIndex
        val insertAt = (pos + 1).coerceIn(0, playOrder.size)
        playOrder = playOrder.toMutableList().apply { add(insertAt, newIdx) }
    }

    /** Jump to the track at [baseIndex] within the CURRENT queue, preserving the queue (used by the queue sheet). */
    fun jumpTo(baseIndex: Int) {
        if (mirroring) return // the TV's queue is shown; jumping inside it isn't part of AuraPlay yet
        if (baseIndex !in baseQueue.indices) return
        val orderPos = playOrder.indexOf(baseIndex)
        if (orderPos >= 0) { pos = orderPos; playCurrent() }
    }

    /** Show edited metadata (same id) in the queue and now-playing without interrupting playback. */
    fun refreshTrack(track: Track) {
        if (baseQueue.none { it.id == track.id }) return
        baseQueue = baseQueue.map { if (it.id == track.id) track else it }
        _queue.value = baseQueue
        if (_currentTrack.value?.id == track.id) _currentTrack.value = track
    }

    /** Remove a track from the queue (e.g. its local file was deleted). The current song keeps playing. */
    fun dropTrack(trackId: String) {
        val currentBase = playOrder.getOrNull(pos) ?: -1
        if (baseQueue.getOrNull(currentBase)?.id == trackId || baseQueue.none { it.id == trackId }) return
        val keep = baseQueue.indices.filter { baseQueue[it].id != trackId }
        val remap = keep.withIndex().associate { (newIdx, oldIdx) -> oldIdx to newIdx }
        playOrder = playOrder.mapNotNull { remap[it] }
        pos = remap[currentBase]?.let { playOrder.indexOf(it) } ?: pos
        baseQueue = keep.map { baseQueue[it] }
        _queue.value = baseQueue
    }

    /** Clear all upcoming tracks, keeping only the one currently playing. */
    fun clearQueue() {
        if (mirroring) { AuraConnectManager.clearUpcoming(); return }
        val current = baseQueue.getOrNull(playOrder.getOrNull(pos) ?: -1)
        if (current == null) {
            baseQueue = emptyList(); playOrder = emptyList(); pos = -1; _queue.value = emptyList()
            return
        }
        baseQueue = listOf(current)
        playOrder = listOf(0)
        pos = 0
        _queue.value = baseQueue
    }

    // ---- Transport ----------------------------------------------------------

    /** Advance to the next track (wraps when repeat is active; stops at the end otherwise). */
    fun next() {
        if (mirroring) { AuraConnectManager.next(); return }
        if (playOrder.isEmpty()) return
        when {
            pos < playOrder.lastIndex -> { pos++; playCurrent() }
            _repeatMode.value != RepeatMode.OFF -> { pos = 0; playCurrent() }
            else -> { /* end of queue, no repeat: stay on last track */ }
        }
    }

    fun skipNext() = next()

    /** Previous track, or restart the current one if more than 3s have played. */
    fun previous() {
        if (mirroring) { AuraConnectManager.previous(); return }
        if (playOrder.isEmpty()) return
        val controller = mediaController ?: return
        val playedMs = controller.currentPosition
        if (playedMs > 3000 || pos <= 0) {
            controller.seekTo(0)
            controller.play()
        } else {
            pos--; playCurrent()
        }
    }

    fun skipPrevious() = previous()

    fun toggleShuffle() {
        if (mirroring || AuraConnectManager.isCasting) {
            val next = !_shuffle.value
            _shuffle.value = next
            AuraConnectManager.setShuffle(next)
            return
        }
        val currentBaseIdx = playOrder.getOrNull(pos) ?: 0
        _shuffle.value = !_shuffle.value
        if (baseQueue.isEmpty()) return
        if (_shuffle.value) {
            val others = baseQueue.indices.filter { it != currentBaseIdx }.shuffled()
            playOrder = listOf(currentBaseIdx) + others
            pos = 0
        } else {
            playOrder = baseQueue.indices.toList()
            pos = currentBaseIdx
        }
    }

    /** Set repeat mode directly (OFF = no repeat, ALL = repeat playlist, ONE = repeat current track). */
    fun setRepeatMode(mode: RepeatMode) {
        _repeatMode.value = mode
        if (mirroring || AuraConnectManager.isCasting) AuraConnectManager.setRepeatMode(mode)
    }

    /** Cycle OFF → ALL (repeat playlist) → ONE (repeat current track) → OFF. */
    fun cycleRepeat() {
        val next = when (_repeatMode.value) {
            RepeatMode.OFF -> RepeatMode.ALL
            RepeatMode.ALL -> RepeatMode.ONE
            RepeatMode.ONE -> RepeatMode.OFF
        }
        setRepeatMode(next)
    }

    // ---- Internals ----------------------------------------------------------

    private fun buildOrder(startIndex: Int) {
        if (_shuffle.value && baseQueue.size > 1) {
            val others = baseQueue.indices.filter { it != startIndex }.shuffled()
            playOrder = listOf(startIndex) + others
            pos = 0
        } else {
            playOrder = baseQueue.indices.toList()
            pos = startIndex
        }
    }

    private fun playCurrent() {
        val track = baseQueue.getOrNull(playOrder.getOrNull(pos) ?: -1) ?: return
        _currentTrack.value = track
        _progressFraction.value = 0f
        val ctx = appContext
        if (track.origin == "local") {
            val file = ctx?.let { LocalAudioManager.localFile(it, track.id) }
            if (file != null) playUrl(ctx, file.absolutePath, "", track) else _isPlaying.value = false
            return
        }
        // Offline: if this track was downloaded, play the local file directly (no network).
        if (ctx != null && track.id.isNotBlank() && DownloadManager.isDownloaded(ctx, track.id)) {
            playUrl(ctx, DownloadManager.localFile(ctx, track.id).absolutePath, "", track)
            return
        }
        val primaryUrl = track.streamUrl.ifBlank { track.previewUrl }
        val fallbackUrl = track.previewUrl.ifBlank { track.streamUrl }
        scope.launch {
            val resolvedUrl = if (track.origin == "deezer" && ctx != null && track.id.isNotBlank()) {
                EclipseManager.resolveFullStreamUrl(ctx, track, primaryUrl.ifBlank { fallbackUrl })
            } else primaryUrl.ifBlank { fallbackUrl }
            playUrl(ctx, resolvedUrl, fallbackUrl, track)
        }
    }

    private fun onTrackCompleted() {
        _progressFraction.value = 0f
        when (_repeatMode.value) {
            RepeatMode.ONE -> playCurrent()
            RepeatMode.ALL -> { if (pos < playOrder.lastIndex) pos++ else pos = 0; playCurrent() }
            RepeatMode.OFF -> if (pos < playOrder.lastIndex) { pos++; playCurrent() } else _isPlaying.value = false
        }
    }

    private fun playUrl(context: Context?, primaryUrl: String, fallbackUrl: String, track: Track?) {
        val targetUrl = primaryUrl.ifBlank { fallbackUrl }
        if (targetUrl.isBlank()) { _isPlaying.value = false; return }
        _isPlaying.value = false
        activeFallbackUrl = fallbackUrl.takeIf { it != targetUrl }.orEmpty()
        val metadata = MediaMetadata.Builder()
            .setTitle(track?.title ?: "AURA AMP")
            .setArtist(track?.artist ?: "")
            .setAlbumTitle(track?.album ?: "")
            .apply {
                track?.coverUrl?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
                    ?.let { setArtworkUri(Uri.parse(it)) }
            }
            .build()
        val localPath = if (targetUrl.startsWith("/")) targetUrl else null
        (context ?: appContext)?.let { ctx ->
            if (track != null) {
                AuraWidgetEngine.syncFromPlayer(
                    context = ctx,
                    track = track,
                    playing = !startPaused,
                    positionMs = startAtMs.coerceAtLeast(0L),
                    durationMs = if (track.durationSeconds > 0) track.durationSeconds * 1000L else 0L,
                    localFilePath = localPath,
                )
            }
        }
        val mediaUri = if (targetUrl.startsWith("/")) Uri.fromFile(File(targetUrl)) else Uri.parse(targetUrl)
        val item = MediaItem.Builder().setUri(mediaUri).setMediaMetadata(metadata).build()
        val controller = mediaController
        if (controller == null) {
            pendingPlayback = Triple(item, activeFallbackUrl, targetUrl)
            context?.let(::init)
            return
        }
        try {
            controller.setMediaItem(item)
            controller.prepare()
            startAtOnce()?.let { controller.seekTo(it) }
            if (startPausedOnce()) _isPlaying.value = false else controller.play()
        } catch (_: Exception) {
            if (activeFallbackUrl.isNotBlank()) playUrl(context, activeFallbackUrl, "", track)
            else _isPlaying.value = false
        }
    }

    /** Where the phone is in the current song (for AuraPlay handoff "continue on the TV from here"). */
    fun currentPositionMs(): Long = mediaController?.currentPosition?.coerceAtLeast(0L) ?: 0L

    private var lastProgressReportMs: Long = 0L

    /** Pause local playback (e.g. when handing over to an AuraConnect device). */
    fun pause() {
        mediaController?.let { controller ->
            controller.pause()
            appContext?.let { ctx ->
                _currentTrack.value?.let { trk ->
                    com.aura.amp.repository.AuraSyncManager.syncProgress(
                        ctx, trk, controller.currentPosition, controller.duration, "PAUSED"
                    )
                }
            }
        }
        _isPlaying.value = false
    }

    /** What's left to play locally, from the current song (for handing over to a cast device). */
    fun remainingQueue(): Pair<List<Track>, Int> {
        if (pos < 0 || playOrder.isEmpty()) return emptyList<Track>() to 0
        val ordered = playOrder.mapNotNull { baseQueue.getOrNull(it) }
        return ordered to pos.coerceIn(0, ordered.lastIndex)
    }

    fun togglePlayPause() {
        if (mirroring) { AuraConnectManager.togglePlay(); return }
        mediaController?.let { if (it.isPlaying) it.pause() else it.play() }
    }

    private var lastWidgetMirrorTickMs: Long = 0L

    fun seekToFraction(fraction: Float) {
        val clamped = fraction.coerceIn(0f, 1f)
        if (mirroring) {
            val targetMs = (_durationMs.value * clamped).toLong()
            AuraConnectManager.seek(targetMs)
            _progressFraction.value = clamped
            appContext?.let { AuraWidgetEngine.syncProgress(it, targetMs, _durationMs.value, _isPlaying.value) }
            return
        }
        mediaController?.let { controller ->
            if (controller.duration > 0) {
                val targetMs = (controller.duration * clamped).toLong()
                controller.seekTo(targetMs)
                _progressFraction.value = clamped
                appContext?.let { AuraWidgetEngine.syncProgress(it, targetMs, controller.duration, controller.isPlaying) }
            }
        }
    }

    fun updateProgress() {
        if (mirroring) {
            remoteAnchor?.let { anchor ->
                val frac = remoteFraction(anchor)
                _progressFraction.value = frac
                val now = System.currentTimeMillis()
                if (now - lastWidgetMirrorTickMs >= 1000L) {
                    lastWidgetMirrorTickMs = now
                    appContext?.let { ctx ->
                        val posMs = (frac * anchor.durationMs).toLong()
                        AuraWidgetEngine.syncProgress(ctx, posMs, anchor.durationMs, anchor.playing)
                    }
                }
            }
            return
        }
        mediaController?.let { controller ->
            if (controller.duration > 0) {
                _durationMs.value = controller.duration.coerceAtLeast(1000L)
                _progressFraction.value = (controller.currentPosition.toFloat() / controller.duration.toFloat()).coerceIn(0f, 1f)

                val now = System.currentTimeMillis()
                if (now - lastProgressReportMs > 15000L && controller.isPlaying) {
                    lastProgressReportMs = now
                    appContext?.let { ctx ->
                        _currentTrack.value?.let { trk ->
                            com.aura.amp.repository.AuraSyncManager.syncProgress(
                                ctx, trk, controller.currentPosition, controller.duration, "PLAYING"
                            )
                        }
                    }
                }
            }
        }
    }
}
