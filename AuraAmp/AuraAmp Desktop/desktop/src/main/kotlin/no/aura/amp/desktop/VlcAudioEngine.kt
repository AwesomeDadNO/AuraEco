package no.aura.amp.desktop

import com.sun.jna.NativeLibrary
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
import no.aura.amp.desktop.core.SonosLanBridge
import no.aura.amp.desktop.core.SonosSpeaker
import no.aura.amp.desktop.model.RepeatMode
import no.aura.amp.desktop.model.TrackItem
import uk.co.caprica.vlcj.binding.support.runtime.RuntimeUtil
import uk.co.caprica.vlcj.factory.MediaPlayerFactory
import uk.co.caprica.vlcj.factory.discovery.NativeDiscovery
import uk.co.caprica.vlcj.player.base.Equalizer
import uk.co.caprica.vlcj.player.base.MediaPlayer
import uk.co.caprica.vlcj.player.base.MediaPlayerEventAdapter
import java.io.File
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * Discovers libVLC following AuraBox's packaging convention:
 *  1. Bundled `<app resources>/libvlc` (.app / .msi / .deb)
 *  2. `libvlc` next to the running JAR
 *  3. Sibling `AuraBox/desktop/resources/<os-arch>/libvlc` during local monorepo development
 *  4. System-installed VLC via vlcj's [NativeDiscovery]
 */
internal object VlcRuntime {
    val factory: MediaPlayerFactory? by lazy {
        runCatching {
            val os = System.getProperty("os.name").lowercase()
            val arch = if (System.getProperty("os.arch") == "aarch64") "arm64" else "x64"
            val osArch = when {
                "mac" in os -> "macos-$arch"
                "win" in os -> "windows-$arch"
                else -> "linux-$arch"
            }
            val jarDir = runCatching {
                File(VlcRuntime::class.java.protectionDomain.codeSource.location.toURI()).parentFile
            }.getOrNull()
            val cwd = File(System.getProperty("user.dir") ?: ".")
            val siblingAuraBox = listOf(
                File(cwd, "../../AuraBox/desktop/resources/$osArch/libvlc"),
                File(cwd, "../../../AuraBox/desktop/resources/$osArch/libvlc"),
                File(cwd, "../AuraBox/desktop/resources/$osArch/libvlc"),
            ).map { it.canonicalFile }

            val bundled = (listOfNotNull(
                System.getProperty("compose.application.resources.dir")?.let { File(it, "libvlc") },
                jarDir?.let { File(it, "libvlc") },
            ) + siblingAuraBox).firstOrNull { it.isDirectory }

            if (bundled != null) {
                val lib = File(bundled, "lib").takeIf { it.isDirectory } ?: bundled
                NativeLibrary.addSearchPath(RuntimeUtil.getLibVlcLibraryName(), lib.absolutePath)
                NativeLibrary.addSearchPath(RuntimeUtil.getLibVlcCoreLibraryName(), lib.absolutePath)
                // macOS: libvlc links @rpath/libvlccore; loading libvlccore first satisfies it.
                listOf("libvlccore.dylib", "libvlccore.9.dylib")
                    .map { File(lib, it) }
                    .firstOrNull { it.isFile }
                    ?.let { NativeLibrary.getInstance(it.absolutePath) }
                if ("win" !in os) {
                    uk.co.caprica.vlcj.binding.lib.LibC.INSTANCE.setenv(
                        "VLC_PLUGIN_PATH",
                        File(bundled, "plugins").absolutePath,
                        1,
                    )
                }
                MediaPlayerFactory(
                    null as NativeDiscovery?,
                    "--no-video",
                    "--no-video-title-show",
                    "--quiet",
                    "--http-user-agent=AURA-AMP/2.0",
                )
            } else {
                if (!NativeDiscovery().discover()) return@runCatching null
                MediaPlayerFactory(
                    null as NativeDiscovery?,
                    "--no-video",
                    "--no-video-title-show",
                    "--quiet",
                    "--http-user-agent=AURA-AMP/2.0",
                )
            }
        }.onFailure {
            if (System.getProperty("aura.vlcDebug") != null) it.printStackTrace()
        }.getOrNull()
    }

    val available: Boolean get() = factory != null

    /** Dedicated video-enabled, muted libVLC factory for looping MP4 live wallpapers in Screensaver mode. */
    val videoFactory: MediaPlayerFactory? by lazy {
        // Ensure native libVLC search path is initialized first via `factory`
        if (factory == null) return@lazy null
        runCatching {
            MediaPlayerFactory(
                null as NativeDiscovery?,
                "--no-audio",
                "--no-video-title-show",
                "--no-osd",
                "--quiet",
            )
        }.getOrNull()
    }
}

/**
 * Real Desktop audio engine powered by libVLC (`vlcj`), supporting local lossless/compressed files
 * (FLAC, MP3, WAV, M4A) and HTTP/HTTPS AuraCore streams with live position, duration, and audio format reporting.
 */
class VlcAudioEngine(
    private val factory: MediaPlayerFactory? = VlcRuntime.factory,
) : AudioEngine {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val player: MediaPlayer? = runCatching { factory?.mediaPlayers()?.newMediaPlayer() }.getOrNull()
    private val vlcEqualizer: Equalizer? = runCatching { factory?.equalizer()?.newEqualizer() }.getOrNull()
    private var pollJob: Job? = null
    @Volatile private var loadedSource: String? = null
    @Volatile private var loadedTrackId: String? = null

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

    private val _volume = MutableStateFlow(0.85f)
    override val volume: StateFlow<Float> = _volume.asStateFlow()

    private val _isMuted = MutableStateFlow(false)
    override val isMuted: StateFlow<Boolean> = _isMuted.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    override val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    override val isEngineAvailable: Boolean get() = player != null

    init {
        player?.events()?.addMediaPlayerEventListener(object : MediaPlayerEventAdapter() {
            override fun buffering(mediaPlayer: MediaPlayer, newCache: Float) {
                if (newCache < 100f && _status.value != PlaybackStatus.PLAYING) {
                    _status.value = PlaybackStatus.BUFFERING
                }
            }

            override fun playing(mediaPlayer: MediaPlayer) {
                _errorMessage.value = null
                _status.value = PlaybackStatus.PLAYING
                scope.launch { refreshAudioFormat(mediaPlayer) }
            }

            override fun paused(mediaPlayer: MediaPlayer) {
                if (_status.value != PlaybackStatus.ENDED) {
                    _status.value = PlaybackStatus.PAUSED
                }
            }

            override fun stopped(mediaPlayer: MediaPlayer) {
                if (_status.value != PlaybackStatus.ENDED && _status.value != PlaybackStatus.ERROR) {
                    _status.value = PlaybackStatus.IDLE
                }
            }

            override fun lengthChanged(mediaPlayer: MediaPlayer, newLength: Long) {
                if (newLength > 0L) _durationMs.value = newLength
            }

            override fun timeChanged(mediaPlayer: MediaPlayer, newTime: Long) {
                if (newTime >= 0L) _positionMs.value = newTime
            }

            override fun finished(mediaPlayer: MediaPlayer) {
                // Never call back into libVLC on the native event callback thread.
                scope.launch { handleTrackFinished() }
            }

            override fun error(mediaPlayer: MediaPlayer) {
                _status.value = PlaybackStatus.ERROR
                _errorMessage.value = "Kunne ikke spille av lydkilden via libVLC."
            }
        })

        startPolling()
    }

    private fun startPolling() {
        pollJob?.cancel()
        pollJob = scope.launch {
            while (isActive) {
                delay(200L)
                val mp = player ?: continue
                if (_status.value == PlaybackStatus.PLAYING || _status.value == PlaybackStatus.BUFFERING) {
                    val time = runCatching { mp.status().time() }.getOrDefault(-1L)
                    val len = runCatching { mp.status().length() }.getOrDefault(-1L)
                    if (time >= 0L) _positionMs.value = time
                    if (len > 0L) _durationMs.value = len
                    if (_audioFormat.value.sampleRateHz == 0) {
                        refreshAudioFormat(mp)
                    }
                }
            }
        }
    }

    private fun refreshAudioFormat(mp: MediaPlayer) {
        val track = _currentTrack.value
        val info = runCatching { mp.media().info() }.getOrNull()
        val audio = info?.audioTracks()?.firstOrNull()
        val codec = audio?.codecName()?.takeIf { it.isNotBlank() }
            ?: track?.localPath?.substringAfterLast('.', "")?.uppercase().orEmpty()
        val sampleRate = audio?.rate() ?: 0
        val channels = audio?.channels() ?: 0
        val bitrateKbps = ((audio?.bitRate() ?: 0) / 1000).coerceAtLeast(0)
        if (codec.isNotBlank() || sampleRate > 0 || bitrateKbps > 0) {
            _audioFormat.value = AudioFormatInfo(
                codec = codec,
                bitrateKbps = bitrateKbps,
                sampleRateHz = sampleRate,
                channels = channels,
            )
        } else if (track != null && _audioFormat.value.label.isBlank()) {
            _audioFormat.value = AudioFormatInfo(label = track.qualityLabel)
        }
    }

    private fun handleTrackFinished() {
        val current = _currentTrack.value ?: return
        when (_repeatMode.value) {
            RepeatMode.ONE -> {
                _positionMs.value = 0L
                startTrackPlayback(current)
            }
            RepeatMode.ALL -> {
                advanceBy(1, wrap = true)
            }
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

    override fun setQueue(tracks: List<TrackItem>, startIndex: Int, autoPlay: Boolean) {
        _queue.value = tracks
        val target = tracks.getOrNull(startIndex) ?: tracks.firstOrNull() ?: return
        _currentTrack.value = target
        _durationMs.value = target.durationSec * 1000L
        _positionMs.value = 0L
        _audioFormat.value = AudioFormatInfo(label = target.qualityLabel)
        if (autoPlay) {
            startTrackPlayback(target)
        } else {
            loadedSource = null
            loadedTrackId = target.id
            _status.value = PlaybackStatus.PAUSED
        }
    }

    override fun updateQueueKeepingCurrent(tracks: List<TrackItem>) {
        _queue.value = tracks
    }

    override fun play(track: TrackItem?) {
        if (track != null) {
            if (_queue.value.none { it.id == track.id }) {
                _queue.value = _queue.value + track
            }
            val isSameTrack = _currentTrack.value?.id == track.id && loadedTrackId == track.id && loadedSource != null
            if (isSameTrack && _status.value == PlaybackStatus.PAUSED) {
                scope.launch { player?.controls()?.play() }
                return
            }
            _currentTrack.value = track
            startTrackPlayback(track)
            return
        }

        val current = _currentTrack.value ?: _queue.value.firstOrNull() ?: return
        if (_currentTrack.value == null) _currentTrack.value = current
        val mp = player
        if (mp == null) {
            _status.value = PlaybackStatus.ERROR
            _errorMessage.value = "libVLC ikke funnet på denne maskinen."
            return
        }
        if (loadedTrackId == current.id && loadedSource != null && _status.value == PlaybackStatus.PAUSED) {
            scope.launch { mp.controls().play() }
        } else {
            startTrackPlayback(current)
        }
    }

    private fun resolvePlayableSource(track: TrackItem): String? {
        if (track.localPath.isNotBlank()) {
            val f = File(track.localPath)
            if (f.isFile) return f.absolutePath
        }
        if (track.streamUrl.isNotBlank()) return track.streamUrl
        return null
    }

    private fun startTrackPlayback(track: TrackItem) {
        _positionMs.value = 0L
        _durationMs.value = (track.durationSec * 1000L).coerceAtLeast(0L)
        _audioFormat.value = AudioFormatInfo(label = track.qualityLabel)
        _errorMessage.value = null

        val source = resolvePlayableSource(track)
        if (source == null) {
            loadedSource = null
            loadedTrackId = track.id
            scope.launch { runCatching { player?.controls()?.stop() } }
            _status.value = PlaybackStatus.PAUSED
            _errorMessage.value = "Demolåt uten lydfil — koble til AuraCore eller åpne lokal FLAC/MP3 (Cmd+O)."
            return
        }

        val mp = player
        if (mp == null) {
            _status.value = PlaybackStatus.ERROR
            _errorMessage.value = "libVLC er ikke tilgjengelig for lokal avspilling."
            return
        }

        loadedSource = source
        loadedTrackId = track.id
        _status.value = PlaybackStatus.BUFFERING

        // Update SonosLanBridge audio supplier with active track
        runCatching {
            if (track.localPath.isNotBlank()) {
                val f = File(track.localPath)
                if (f.isFile) {
                    val cType = if (track.localPath.endsWith(".flac", ignoreCase = true)) "audio/flac" else "audio/mpeg"
                    SonosLanBridge.setAudioSupplier(contentType = cType, length = f.length()) {
                        java.io.FileInputStream(f)
                    }
                }
            } else if (source.startsWith("http://127.0.0.1:") || source.startsWith("http")) {
                SonosLanBridge.setAudioSupplier(contentType = "audio/mpeg") {
                    runCatching { java.net.URI(source).toURL().openStream() }.getOrNull()
                }
            }
        }

        scope.launch {
            val started = runCatching { mp.media().play(source) }.getOrDefault(false)
            if (!started) {
                _status.value = PlaybackStatus.ERROR
                _errorMessage.value = "libVLC kunne ikke åpne: ${track.title}"
            } else {
                applyVolumeToVlc(mp)
            }
        }
    }

    private fun applyVolumeToVlc(mp: MediaPlayer) {
        val muted = _isMuted.value
        val pct = (_volume.value.coerceIn(0f, 1f) * 100f).roundToInt().coerceIn(0, 100)
        runCatching {
            mp.audio().setMute(muted)
            mp.audio().setVolume(if (muted) 0 else pct)
        }
    }

    override fun pause() {
        val mp = player ?: return
        scope.launch { runCatching { mp.controls().setPause(true) } }
        if (_status.value == PlaybackStatus.PLAYING || _status.value == PlaybackStatus.BUFFERING) {
            _status.value = PlaybackStatus.PAUSED
        }
    }

    override fun togglePlayPause() {
        if (_status.value == PlaybackStatus.PLAYING || _status.value == PlaybackStatus.BUFFERING) {
            pause()
        } else {
            play()
        }
    }

    override fun seekTo(positionMs: Long) {
        val dur = _durationMs.value.coerceAtLeast(0L)
        val clamped = if (dur > 0L) positionMs.coerceIn(0L, dur) else positionMs.coerceAtLeast(0L)
        _positionMs.value = clamped
        val mp = player ?: return
        if (loadedSource != null) {
            scope.launch { runCatching { mp.controls().setTime(clamped) } }
        }
    }

    override fun seekToFraction(fraction: Float) {
        val dur = _durationMs.value.coerceAtLeast(0L)
        if (dur > 0L) {
            seekTo((dur * fraction.coerceIn(0f, 1f)).toLong())
        }
    }

    override fun next() = advanceBy(1, wrap = true)

    override fun previous() {
        if (_positionMs.value > 3_000L) {
            seekTo(0L)
        } else {
            advanceBy(-1, wrap = true)
        }
    }

    private fun advanceBy(delta: Int, wrap: Boolean) {
        val list = _queue.value
        if (list.isEmpty()) return
        val idx = list.indexOfFirst { it.id == _currentTrack.value?.id }
        val nextIdx = when {
            idx < 0 -> 0
            _shuffle.value && list.size > 1 -> {
                var candidate = Random.nextInt(list.size)
                if (candidate == idx) candidate = (idx + 1) % list.size
                candidate
            }
            wrap -> (idx + delta + list.size) % list.size
            else -> (idx + delta).coerceIn(0, list.lastIndex)
        }
        val nextTrack = list[nextIdx]
        _currentTrack.value = nextTrack
        startTrackPlayback(nextTrack)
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
        val mp = player ?: return
        scope.launch { applyVolumeToVlc(mp) }
    }

    override fun setMute(muted: Boolean) {
        _isMuted.value = muted
        val mp = player ?: return
        scope.launch { applyVolumeToVlc(mp) }
    }

    override fun toggleMute() {
        _isMuted.value = !_isMuted.value
        val mp = player ?: return
        scope.launch { applyVolumeToVlc(mp) }
    }

    override fun applyEqualizer(enabled: Boolean, preampDb: Float, bandGainsDb: List<Float>) {
        val mp = player ?: return
        val eq = vlcEqualizer ?: return
        scope.launch {
            runCatching {
                if (!enabled) {
                    mp.audio().setEqualizer(null)
                } else {
                    eq.setPreamp(preampDb.coerceIn(-20f, 20f))
                    val count = eq.bandCount().coerceAtMost(bandGainsDb.size)
                    for (i in 0 until count) {
                        eq.setAmp(i, bandGainsDb[i].coerceIn(-20f, 20f))
                    }
                    mp.audio().setEqualizer(eq)
                }
            }
        }
    }

    override fun release() {
        pollJob?.cancel()
        scope.cancel()
        runCatching { player?.controls()?.stop() }
        runCatching { player?.release() }
    }
}
