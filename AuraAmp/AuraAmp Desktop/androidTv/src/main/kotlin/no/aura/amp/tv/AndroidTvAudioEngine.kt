package no.aura.amp.tv

import android.content.Context
import android.media.audiofx.Equalizer
import android.os.Handler
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import no.aura.amp.desktop.audio.AudioEngine
import no.aura.amp.desktop.audio.AudioFormatInfo
import no.aura.amp.desktop.audio.PlaybackStatus
import no.aura.amp.desktop.model.RepeatMode
import no.aura.amp.desktop.model.TrackItem
import kotlin.math.roundToInt

/**
 * Android TV Media3 ExoPlayer [AudioEngine] with live hardware/DSP [Equalizer] and real decoded format reporting.
 */
class AndroidTvAudioEngine(context: Context) : AudioEngine {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val player: ExoPlayer = ExoPlayer.Builder(appContext)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                .build(),
            true,
        )
        .setHandleAudioBecomingNoisy(true)
        .build()

    private var eq: Equalizer? = null
    private var lastEqEnabled = false
    private var lastEqPreamp = 0f
    private var lastEqBands: List<Float> = List(10) { 0f }

    private val _currentTrack = MutableStateFlow<TrackItem?>(null)
    override val currentTrack: StateFlow<TrackItem?> = _currentTrack.asStateFlow()

    private val _queue = MutableStateFlow<List<TrackItem>>(emptyList())
    override val queue: StateFlow<List<TrackItem>> = _queue.asStateFlow()

    private val _positionMs = MutableStateFlow(0L)
    override val positionMs: StateFlow<Long> = _positionMs.asStateFlow()

    private val _durationMs = MutableStateFlow(0L)
    override val durationMs: StateFlow<Long> = _durationMs.asStateFlow()

    private val _status = MutableStateFlow(PlaybackStatus.IDLE)
    override val status: StateFlow<PlaybackStatus> = _status.asStateFlow()

    private val _audioFormat = MutableStateFlow(AudioFormatInfo())
    override val audioFormat: StateFlow<AudioFormatInfo> = _audioFormat.asStateFlow()

    private val _repeatMode = MutableStateFlow(RepeatMode.ALL)
    override val repeatMode: StateFlow<RepeatMode> = _repeatMode.asStateFlow()

    private val _shuffle = MutableStateFlow(false)
    override val shuffle: StateFlow<Boolean> = _shuffle.asStateFlow()

    private val _volume = MutableStateFlow(1.0f)
    override val volume: StateFlow<Float> = _volume.asStateFlow()

    private val _isMuted = MutableStateFlow(false)
    override val isMuted: StateFlow<Boolean> = _isMuted.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    override val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    override val isEngineAvailable: Boolean = true

    private var pollJob: Job? = null

    init {
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                when (playbackState) {
                    Player.STATE_BUFFERING -> _status.value = PlaybackStatus.BUFFERING
                    Player.STATE_READY -> {
                        _errorMessage.value = null
                        val dur = player.duration
                        if (dur > 0L && dur != C.TIME_UNSET) _durationMs.value = dur
                        _status.value = if (player.isPlaying) PlaybackStatus.PLAYING else PlaybackStatus.PAUSED
                        attachAndApplyEq()
                    }
                    Player.STATE_ENDED -> handleTrackFinished()
                    Player.STATE_IDLE -> {
                        if (_status.value != PlaybackStatus.ERROR) _status.value = PlaybackStatus.IDLE
                    }
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) {
                    _errorMessage.value = null
                    _status.value = PlaybackStatus.PLAYING
                    attachAndApplyEq()
                } else if (player.playbackState == Player.STATE_READY) {
                    _status.value = PlaybackStatus.PAUSED
                }
            }

            override fun onTracksChanged(tracks: Tracks) {
                updateAudioFormat(tracks)
            }

            override fun onPlayerError(error: PlaybackException) {
                _status.value = PlaybackStatus.ERROR
                _errorMessage.value = "Avspillingsfeil på TV: ${error.errorCodeName}"
            }
        })

        startPolling()
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else mainHandler.post(block)
    }

    private fun startPolling() {
        pollJob?.cancel()
        pollJob = scope.launch {
            while (isActive) {
                delay(250L)
                if (_status.value == PlaybackStatus.PLAYING || _status.value == PlaybackStatus.BUFFERING) {
                    val pos = player.currentPosition.coerceAtLeast(0L)
                    val dur = player.duration
                    _positionMs.value = pos
                    if (dur > 0L && dur != C.TIME_UNSET) _durationMs.value = dur
                }
            }
        }
    }

    private fun updateAudioFormat(tracks: Tracks) {
        for (group in tracks.groups) {
            if (group.type != C.TRACK_TYPE_AUDIO || !group.isSelected) continue
            for (i in 0 until group.length) {
                if (!group.isTrackSelected(i)) continue
                val fmt: Format = group.getTrackFormat(i)
                val codec = when {
                    fmt.sampleMimeType?.contains("flac", ignoreCase = true) == true -> "FLAC"
                    fmt.sampleMimeType?.contains("mpeg", ignoreCase = true) == true -> "MP3"
                    fmt.sampleMimeType?.contains("mp4a", ignoreCase = true) == true -> "AAC"
                    fmt.sampleMimeType?.contains("opus", ignoreCase = true) == true -> "OPUS"
                    fmt.sampleMimeType?.contains("vorbis", ignoreCase = true) == true -> "OGG"
                    fmt.sampleMimeType?.contains("raw", ignoreCase = true) == true -> "PCM"
                    else -> fmt.sampleMimeType?.substringAfter('/')?.uppercase().orEmpty()
                }
                val sr = fmt.sampleRate.takeIf { it > 0 } ?: 0
                val ch = fmt.channelCount.takeIf { it > 0 } ?: 0
                val br = (fmt.bitrate.takeIf { it > 0 } ?: 0) / 1000
                _audioFormat.value = AudioFormatInfo(
                    codec = codec,
                    sampleRateHz = sr,
                    channels = ch,
                    bitrateKbps = br,
                    label = _currentTrack.value?.qualityLabel.orEmpty(),
                )
                return
            }
        }
    }

    private fun attachAndApplyEq() {
        val sessionId = player.audioSessionId
        if (sessionId == C.AUDIO_SESSION_ID_UNSET || sessionId <= 0) return
        runCatching {
            val activeEq = eq ?: Equalizer(0, sessionId).also { eq = it }
            activeEq.enabled = lastEqEnabled
            if (lastEqEnabled) {
                val bandCount = activeEq.numberOfBands.toInt().coerceAtLeast(1)
                val range = activeEq.bandLevelRange
                val minMb = range.getOrNull(0)?.toInt() ?: -1500
                val maxMb = range.getOrNull(1)?.toInt() ?: 1500
                for (b in 0 until bandCount) {
                    val mappedIdx = ((b.toFloat() / (bandCount - 1).coerceAtLeast(1)) * 9f).roundToInt().coerceIn(0, 9)
                    val gainDb = (lastEqBands.getOrElse(mappedIdx) { 0f } + lastEqPreamp * 0.5f).coerceIn(-12f, 12f)
                    val mb = (gainDb * 100f).roundToInt().coerceIn(minMb, maxMb).toShort()
                    activeEq.setBandLevel(b.toShort(), mb)
                }
            }
        }
    }

    private fun startTrackPlayback(track: TrackItem) {
        _currentTrack.value = track
        _positionMs.value = 0L
        _durationMs.value = track.durationSec * 1000L
        _audioFormat.value = AudioFormatInfo(label = track.qualityLabel)
        val uri = track.localPath.ifBlank { track.streamUrl.ifBlank { track.previewUrl } }
        if (uri.isBlank()) {
            _status.value = PlaybackStatus.IDLE
            return
        }
        _status.value = PlaybackStatus.BUFFERING
        runOnMain {
            player.setMediaItem(MediaItem.fromUri(uri))
            player.prepare()
            player.playWhenReady = true
        }
    }

    private fun handleTrackFinished() {
        val current = _currentTrack.value ?: return
        when (_repeatMode.value) {
            RepeatMode.ONE -> startTrackPlayback(current)
            RepeatMode.ALL -> advanceBy(1, wrap = true)
            RepeatMode.OFF -> {
                val list = _queue.value
                val idx = list.indexOfFirst { it.id == current.id }
                if (idx >= 0 && idx < list.lastIndex) {
                    advanceBy(1, wrap = false)
                } else {
                    _status.value = PlaybackStatus.ENDED
                    _positionMs.value = _durationMs.value
                }
            }
        }
    }

    private fun advanceBy(delta: Int, wrap: Boolean) {
        val list = _queue.value
        if (list.isEmpty()) return
        val curIdx = list.indexOfFirst { it.id == _currentTrack.value?.id }.coerceAtLeast(0)
        val nextIdx = if (_shuffle.value && list.size > 1) {
            (list.indices - curIdx).random()
        } else {
            val raw = curIdx + delta
            if (wrap) (raw + list.size) % list.size else raw.coerceIn(0, list.lastIndex)
        }
        startTrackPlayback(list[nextIdx])
    }

    override fun setQueue(tracks: List<TrackItem>, startIndex: Int, autoPlay: Boolean) {
        _queue.value = tracks
        if (tracks.isEmpty()) return
        val target = tracks[startIndex.coerceIn(0, tracks.lastIndex)]
        if (autoPlay) {
            startTrackPlayback(target)
        } else {
            _currentTrack.value = target
            _durationMs.value = target.durationSec * 1000L
            _positionMs.value = 0L
            _status.value = PlaybackStatus.PAUSED
        }
    }

    override fun updateQueueKeepingCurrent(tracks: List<TrackItem>) {
        _queue.value = tracks
    }

    override fun play(track: TrackItem?) {
        if (track != null) {
            startTrackPlayback(track)
            return
        }
        runOnMain {
            if (player.mediaItemCount == 0) {
                _currentTrack.value?.let(::startTrackPlayback)
            } else {
                player.play()
            }
        }
    }

    override fun pause() {
        runOnMain { player.pause() }
    }

    override fun togglePlayPause() {
        runOnMain {
            if (player.isPlaying) player.pause() else play()
        }
    }

    override fun seekTo(positionMs: Long) {
        val clamped = positionMs.coerceAtLeast(0L)
        _positionMs.value = clamped
        runOnMain { player.seekTo(clamped) }
    }

    override fun seekToFraction(fraction: Float) {
        val dur = _durationMs.value.takeIf { it > 0L } ?: return
        seekTo((dur * fraction.coerceIn(0f, 1f)).toLong())
    }

    override fun next() = advanceBy(1, wrap = _repeatMode.value == RepeatMode.ALL)

    override fun previous() {
        if (_positionMs.value > 3_000L) {
            seekTo(0L)
        } else {
            advanceBy(-1, wrap = _repeatMode.value == RepeatMode.ALL)
        }
    }

    override fun setRepeatMode(mode: RepeatMode) {
        _repeatMode.value = mode
    }

    override fun cycleRepeatMode() {
        _repeatMode.value = when (_repeatMode.value) {
            RepeatMode.OFF -> RepeatMode.ALL
            RepeatMode.ALL -> RepeatMode.ONE
            RepeatMode.ONE -> RepeatMode.OFF
        }
    }

    override fun setShuffle(enabled: Boolean) {
        _shuffle.value = enabled
    }

    override fun toggleShuffle() {
        _shuffle.value = !_shuffle.value
    }

    override fun setVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        _volume.value = clamped
        if (clamped > 0f) _isMuted.value = false
        runOnMain { player.volume = if (_isMuted.value) 0f else clamped }
    }

    override fun toggleMute() {
        _isMuted.value = !_isMuted.value
        val target = if (_isMuted.value) 0f else _volume.value
        runOnMain { player.volume = target }
    }

    override fun applyEqualizer(enabled: Boolean, preampDb: Float, bandGainsDb: List<Float>) {
        lastEqEnabled = enabled
        lastEqPreamp = preampDb
        lastEqBands = bandGainsDb
        runOnMain { attachAndApplyEq() }
    }

    override fun release() {
        pollJob?.cancel()
        scope.cancel()
        runOnMain {
            runCatching { eq?.release() }
            eq = null
            runCatching { player.release() }
        }
    }
}
