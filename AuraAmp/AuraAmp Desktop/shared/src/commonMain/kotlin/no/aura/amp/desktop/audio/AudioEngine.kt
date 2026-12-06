package no.aura.amp.desktop.audio

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import no.aura.amp.desktop.model.RepeatMode
import no.aura.amp.desktop.model.TrackItem

enum class PlaybackStatus {
    IDLE,
    BUFFERING,
    PLAYING,
    PAUSED,
    ENDED,
    ERROR,
}

data class AudioFormatInfo(
    val codec: String = "",
    val bitrateKbps: Int = 0,
    val sampleRateHz: Int = 0,
    val bitDepth: Int = 0,
    val channels: Int = 0,
    val label: String = "",
) {
    fun displayLabel(fallback: String = ""): String {
        if (label.isNotBlank()) return label
        val parts = buildList {
            if (codec.isNotBlank()) add(codec.uppercase())
            if (bitDepth > 0) add("$bitDepth-bit")
            if (sampleRateHz > 0) {
                val khz = sampleRateHz / 1000.0
                val formatted = if (sampleRateHz % 1000 == 0) "${sampleRateHz / 1000} kHz" else "${((khz * 10).toInt() / 10.0)} kHz"
                add(formatted)
            }
            if (bitrateKbps > 0) add("$bitrateKbps kbps")
        }
        return if (parts.isNotEmpty()) parts.joinToString(" • ") else fallback
    }
}

/**
 * Platform-independent audio engine contract shared across Desktop & TV targets.
 */
interface AudioEngine {
    val currentTrack: StateFlow<TrackItem?>
    val queue: StateFlow<List<TrackItem>>
    val positionMs: StateFlow<Long>
    val durationMs: StateFlow<Long>
    val status: StateFlow<PlaybackStatus>
    val audioFormat: StateFlow<AudioFormatInfo>
    val repeatMode: StateFlow<RepeatMode>
    val shuffle: StateFlow<Boolean>
    val volume: StateFlow<Float>
    val isMuted: StateFlow<Boolean>
    val errorMessage: StateFlow<String?>
    val isEngineAvailable: Boolean

    fun setQueue(tracks: List<TrackItem>, startIndex: Int = 0, autoPlay: Boolean = true)
    fun updateQueueKeepingCurrent(tracks: List<TrackItem>) = Unit
    fun play(track: TrackItem? = null)
    fun pause()
    fun togglePlayPause()
    fun seekTo(positionMs: Long)
    fun seekToFraction(fraction: Float)
    fun next()
    fun previous()
    fun setRepeatMode(mode: RepeatMode)
    fun cycleRepeatMode()
    fun setShuffle(enabled: Boolean)
    fun toggleShuffle()
    fun setVolume(volume: Float) = Unit
    fun toggleMute() = Unit
    fun setMute(muted: Boolean) = Unit
    fun applyEqualizer(enabled: Boolean, preampDb: Float, bandGainsDb: List<Float>) = Unit
    fun release()
}

/**
 * Deterministic in-memory AudioEngine used for unit tests, headless previews, and off-screen PNG snapshots
 * (never starts background timers or touches native audio libraries).
 */
class StaticAudioEngine(
    initialTrack: TrackItem? = null,
    initialQueue: List<TrackItem> = emptyList(),
    initialPositionMs: Long = 0L,
    initialDurationMs: Long = (initialTrack?.durationSec ?: 0) * 1000L,
    initialStatus: PlaybackStatus = PlaybackStatus.PAUSED,
    initialRepeatMode: RepeatMode = RepeatMode.ALL,
    initialShuffle: Boolean = false,
) : AudioEngine {
    private val _currentTrack = MutableStateFlow(initialTrack)
    override val currentTrack: StateFlow<TrackItem?> = _currentTrack.asStateFlow()

    private val _queue = MutableStateFlow(initialQueue)
    override val queue: StateFlow<List<TrackItem>> = _queue.asStateFlow()

    private val _positionMs = MutableStateFlow(initialPositionMs)
    override val positionMs: StateFlow<Long> = _positionMs.asStateFlow()

    private val _durationMs = MutableStateFlow(initialDurationMs)
    override val durationMs: StateFlow<Long> = _durationMs.asStateFlow()

    private val _status = MutableStateFlow(initialStatus)
    override val status: StateFlow<PlaybackStatus> = _status.asStateFlow()

    private val _audioFormat = MutableStateFlow(
        AudioFormatInfo(label = initialTrack?.qualityLabel.orEmpty())
    )
    override val audioFormat: StateFlow<AudioFormatInfo> = _audioFormat.asStateFlow()

    private val _repeatMode = MutableStateFlow(initialRepeatMode)
    override val repeatMode: StateFlow<RepeatMode> = _repeatMode.asStateFlow()

    private val _shuffle = MutableStateFlow(initialShuffle)
    override val shuffle: StateFlow<Boolean> = _shuffle.asStateFlow()

    private val _volume = MutableStateFlow(0.85f)
    override val volume: StateFlow<Float> = _volume.asStateFlow()

    private val _isMuted = MutableStateFlow(false)
    override val isMuted: StateFlow<Boolean> = _isMuted.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    override val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    override val isEngineAvailable: Boolean = true

    override fun setQueue(tracks: List<TrackItem>, startIndex: Int, autoPlay: Boolean) {
        _queue.value = tracks
        val target = tracks.getOrNull(startIndex) ?: tracks.firstOrNull()
        _currentTrack.value = target
        _durationMs.value = (target?.durationSec ?: 0) * 1000L
        _positionMs.value = 0L
        _audioFormat.value = AudioFormatInfo(label = target?.qualityLabel.orEmpty())
        _status.value = if (autoPlay && target != null) PlaybackStatus.PLAYING else PlaybackStatus.PAUSED
    }

    override fun updateQueueKeepingCurrent(tracks: List<TrackItem>) {
        _queue.value = tracks
    }

    override fun play(track: TrackItem?) {
        if (track != null) {
            if (_queue.value.none { it.id == track.id }) {
                _queue.value = _queue.value + track
            }
            if (_currentTrack.value?.id != track.id) {
                _currentTrack.value = track
                _positionMs.value = 0L
                _durationMs.value = track.durationSec * 1000L
                _audioFormat.value = AudioFormatInfo(label = track.qualityLabel)
            }
        }
        if (_currentTrack.value != null) {
            _status.value = PlaybackStatus.PLAYING
        }
    }

    override fun pause() {
        if (_status.value == PlaybackStatus.PLAYING || _status.value == PlaybackStatus.BUFFERING) {
            _status.value = PlaybackStatus.PAUSED
        }
    }

    override fun togglePlayPause() {
        if (_status.value == PlaybackStatus.PLAYING) pause() else play()
    }

    override fun seekTo(positionMs: Long) {
        val dur = _durationMs.value.coerceAtLeast(0L)
        _positionMs.value = if (dur > 0L) positionMs.coerceIn(0L, dur) else positionMs.coerceAtLeast(0L)
    }

    override fun seekToFraction(fraction: Float) {
        val dur = _durationMs.value.coerceAtLeast(0L)
        if (dur > 0L) seekTo((dur * fraction.coerceIn(0f, 1f)).toLong())
    }

    override fun next() = step(1)

    override fun previous() {
        if (_positionMs.value > 3_000L) {
            seekTo(0L)
        } else {
            step(-1)
        }
    }

    private fun step(delta: Int) {
        val list = _queue.value
        if (list.isEmpty()) return
        val idx = list.indexOfFirst { it.id == _currentTrack.value?.id }
        val targetIdx = when {
            idx < 0 -> 0
            _shuffle.value && list.size > 1 -> (idx + 2) % list.size
            else -> (idx + delta + list.size) % list.size
        }
        val nextTrack = list[targetIdx]
        _currentTrack.value = nextTrack
        _positionMs.value = 0L
        _durationMs.value = nextTrack.durationSec * 1000L
        _audioFormat.value = AudioFormatInfo(label = nextTrack.qualityLabel)
        _status.value = PlaybackStatus.PLAYING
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
    }

    override fun setMute(muted: Boolean) {
        _isMuted.value = muted
    }

    override fun toggleMute() {
        _isMuted.value = !_isMuted.value
    }

    override fun release() = Unit
}
