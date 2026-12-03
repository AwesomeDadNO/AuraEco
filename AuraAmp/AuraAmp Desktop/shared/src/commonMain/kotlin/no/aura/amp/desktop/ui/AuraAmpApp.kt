package no.aura.amp.desktop.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import no.aura.amp.desktop.audio.AudioEngine
import no.aura.amp.desktop.audio.PlaybackStatus
import no.aura.amp.desktop.audio.StaticAudioEngine
import no.aura.amp.desktop.core.AuraCoreLibraryData
import no.aura.amp.desktop.core.AuraCoreRepository
import no.aura.amp.desktop.core.AuraPlayDevice
import no.aura.amp.desktop.core.AuraPlayGateway
import no.aura.amp.desktop.core.DiscoveredCoreServer
import no.aura.amp.desktop.core.LyricsFetcher
import no.aura.amp.desktop.core.LyricsResult
import no.aura.amp.desktop.core.NoOpAuraCoreRepository
import no.aura.amp.desktop.core.NoOpAuraPlayGateway
import no.aura.amp.desktop.core.NoOpLyricsFetcher
import no.aura.amp.desktop.model.ArtistSummary
import no.aura.amp.desktop.model.AuraDesktopState
import no.aura.amp.desktop.model.ContextKind
import no.aura.amp.desktop.model.DemoCatalog
import no.aura.amp.desktop.model.ListenerAvatar
import no.aura.amp.desktop.model.OutputDevice
import no.aura.amp.desktop.model.RailSection
import no.aura.amp.desktop.model.RepeatMode
import no.aura.amp.desktop.model.TrackItem
import no.aura.amp.desktop.model.paletteForKey
import no.aura.amp.desktop.theme.AuraAmpDesktopTheme
import no.aura.amp.desktop.theme.AuraColors
import no.aura.amp.desktop.ui.components.ConfigureAuraImageLoader

/**
 * Shared root composable for AuraAmp Desktop & TV.
 *
 * Drives all playback progress directly from [AudioEngine] (or live [AuraPlayGateway] remote state
 * when casting to an AuraBox TV) — with zero simulated timers.
 */
@Composable
fun AuraAmpApp(
    initialState: AuraDesktopState = AuraDesktopState(),
    audioEngine: AudioEngine? = null,
    auraCore: AuraCoreRepository = NoOpAuraCoreRepository,
    auraPlay: AuraPlayGateway = NoOpAuraPlayGateway,
    lyricsFetcher: LyricsFetcher = NoOpLyricsFetcher,
    onPickLocalAudioFiles: (suspend () -> List<TrackItem>)? = null,
    modifier: Modifier = Modifier,
) {
    ConfigureAuraImageLoader()

    val scope = rememberCoroutineScope()
    val engine = remember(audioEngine, initialState) {
        audioEngine ?: StaticAudioEngine(
            initialTrack = initialState.currentTrack,
            initialQueue = initialState.allTracks,
            initialPositionMs = (initialState.currentTrack.durationSec * 1000L * initialState.progress.coerceIn(0f, 1f)).toLong(),
            initialDurationMs = initialState.currentTrack.durationSec * 1000L,
            initialStatus = if (initialState.isPlaying) PlaybackStatus.PLAYING else PlaybackStatus.PAUSED,
            initialRepeatMode = initialState.repeatMode,
            initialShuffle = initialState.isShuffle,
        )
    }

    var state by remember { mutableStateOf(initialState) }
    var searchQuery by remember { mutableStateOf("") }
    var remoteSearchTracks by remember { mutableStateOf<List<TrackItem>>(emptyList()) }
    var isSearchingRemote by remember { mutableStateOf(false) }
    var lyricsResult by remember { mutableStateOf<LyricsResult>(LyricsResult.Loading) }
    var discoveredCoreServers by remember { mutableStateOf<List<DiscoveredCoreServer>>(emptyList()) }
    var isBusyCore by remember { mutableStateOf(false) }
    var coreFeedback by remember { mutableStateOf<String?>(null) }

    // Observe real AudioEngine state flows
    val engineTrack by engine.currentTrack.collectAsState()
    val enginePosMs by engine.positionMs.collectAsState()
    val engineDurMs by engine.durationMs.collectAsState()
    val engineStatus by engine.status.collectAsState()
    val engineFormat by engine.audioFormat.collectAsState()
    val engineRepeat by engine.repeatMode.collectAsState()
    val engineShuffle by engine.shuffle.collectAsState()
    val engineError by engine.errorMessage.collectAsState()

    // Observe AuraCore & AuraPlay v2 state flows
    val auraCoreInfo by auraCore.connectionInfo.collectAsState()
    val pairedAuraPlay by auraPlay.pairedDevices.collectAsState()
    val discoveredAuraPlay by auraPlay.discoveredDevices.collectAsState()
    val connectedAuraPlay by auraPlay.connectedDevice.collectAsState()
    val remotePlayState by auraPlay.remoteState.collectAsState()
    val auraPlayStatus by auraPlay.statusMessage.collectAsState()
    val pendingSas by auraPlay.pendingSas.collectAsState()

    // Start AuraPlay v2 discovery/reconnection when running with a live gateway
    DisposableEffect(auraPlay) {
        auraPlay.start()
        onDispose { }
    }

    fun applyAuraCoreLibrary(data: AuraCoreLibraryData) {
        val tracks = data.tracks
        val albums = data.albums
        val firstArtist = tracks.firstOrNull()?.artist ?: state.artistName
        val artistTracks = tracks.filter { it.artist.equals(firstArtist, ignoreCase = true) }
            .ifEmpty { tracks.take(8) }
        val artistAlbums = albums.filter { it.artist.equals(firstArtist, ignoreCase = true) }
            .ifEmpty { albums.take(8) }
        val firstPlaylist = data.playlists.firstOrNull()
        val updatedContexts = state.contexts.map { card ->
            when (card.kind) {
                ContextKind.ARTIST -> card.copy(title = firstArtist.uppercase())
                ContextKind.PLAYLIST -> if (firstPlaylist != null) card.copy(title = firstPlaylist.title.uppercase()) else card
                ContextKind.SERVER -> card.copy(title = data.connectionInfo.serverName.ifBlank { "AuraCore" })
                else -> card
            }
        }
        state = state.copy(
            contexts = updatedContexts,
            auraCoreInfo = data.connectionInfo,
            libraryTracks = tracks,
            artistName = firstArtist,
            artistImageUrl = artistTracks.firstOrNull { it.coverUrl.isNotBlank() }?.coverUrl
                ?: artistAlbums.firstOrNull { it.coverUrl.isNotBlank() }?.coverUrl.orEmpty(),
            artistArtwork = paletteForKey(firstArtist),
            isFollowingArtist = data.followedArtists.any { it.equals(firstArtist, ignoreCase = true) },
            newRelease = artistTracks.firstOrNull() ?: state.newRelease,
            popularTracks = if (artistTracks.isNotEmpty()) artistTracks.take(8) else state.popularTracks,
            albums = if (artistAlbums.isNotEmpty()) artistAlbums else state.albums,
            playlistTitle = firstPlaylist?.title ?: if (tracks.isNotEmpty()) "AuraCore Bibliotek" else state.playlistTitle,
            playlistTracks = firstPlaylist?.tracks?.takeIf { it.isNotEmpty() } ?: tracks.take(50).ifEmpty { state.playlistTracks },
        )
    }

    // Auto-load saved AuraCore library on startup if already paired
    LaunchedEffect(auraCore) {
        if (auraCore.connectionInfo.value.connected) {
            auraCore.loadLibrary().onSuccess(::applyAuraCoreLibrary)
        }
    }

    // Merge local outputs + real paired AuraPlay v2 devices into outputDevices list
    val mergedOutputs = remember(state.outputDevices, pairedAuraPlay, connectedAuraPlay) {
        val baseLocals = state.outputDevices.filter { !it.isRemoteAuraPlay }
        val remoteActiveId = connectedAuraPlay?.deviceId
        val updatedLocals = baseLocals.map { dev ->
            dev.copy(active = remoteActiveId == null && dev.active)
        }.let { list ->
            if (remoteActiveId == null && list.none { it.active } && list.isNotEmpty()) {
                list.mapIndexed { idx, d -> d.copy(active = idx == 0) }
            } else {
                list
            }
        }
        val auraPlayOutputs = pairedAuraPlay.map { tv ->
            OutputDevice(
                id = "auraplay:${tv.deviceId}",
                name = tv.name,
                transport = "AuraPlay v2 • ${tv.host}",
                spec = if (tv.deviceId == remoteActiveId) "Tilkoblet • Direkte kø" else "Paret ${tv.type}",
                active = tv.deviceId == remoteActiveId,
                isRemoteAuraPlay = true,
                isPaired = true,
                deviceId = tv.deviceId,
                host = tv.host,
                port = tv.port,
            )
        }
        updatedLocals + auraPlayOutputs
    }

    // Derive live RemotePlay queue tracks from AuraPlay v2 receiver state when connected
    val remoteQueueTracks = remember(remotePlayState) {
        val rs = remotePlayState ?: return@remember null
        if (rs.queueItems.isEmpty() && rs.title.isBlank()) return@remember null
        if (rs.queueItems.isNotEmpty()) {
            rs.queueItems.mapIndexed { idx, q ->
                TrackItem(
                    id = q.id.ifBlank { "remote_$idx" },
                    number = idx + 1,
                    title = q.title.ifBlank { "Ukjent spor" },
                    artist = q.artist.ifBlank { "Ukjent artist" },
                    album = if (idx == rs.index) rs.album else "",
                    durationSec = if (idx == rs.index && rs.durationMs > 0L) (rs.durationMs / 1000L).toInt() else 0,
                    qualityLabel = "AuraPlay v${rs.auraplayVersion}",
                    artwork = paletteForKey("${q.artist}|${q.title}"),
                    coverUrl = q.coverUrl,
                    origin = "remote",
                )
            }
        } else {
            listOf(
                TrackItem(
                    id = "remote_now",
                    number = 1,
                    title = rs.title,
                    artist = rs.artist,
                    album = rs.album,
                    durationSec = (rs.durationMs / 1000L).toInt(),
                    qualityLabel = "AuraPlay v${rs.auraplayVersion}",
                    artwork = paletteForKey("${rs.artist}|${rs.title}"),
                    coverUrl = rs.coverUrl,
                    origin = "remote",
                )
            )
        }
    }

    // Compute live effective playback state (either AuraPlay v2 remote or local AudioEngine)
    val isRemoteCasting = connectedAuraPlay != null
    val effectivePosMs = if (isRemoteCasting) (remotePlayState?.positionMs ?: 0L) else enginePosMs
    val effectiveDurMs = if (isRemoteCasting) {
        (remotePlayState?.durationMs ?: 0L)
    } else {
        engineDurMs.takeIf { it > 0L } ?: ((engineTrack?.durationSec ?: state.currentTrack.durationSec) * 1000L)
    }
    val effectiveProgress = if (effectiveDurMs > 0L) {
        (effectivePosMs.toFloat() / effectiveDurMs.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }
    val effectivePlaying = if (isRemoteCasting) {
        remotePlayState?.playing == true
    } else {
        engineStatus == PlaybackStatus.PLAYING || engineStatus == PlaybackStatus.BUFFERING
    }
    val effectiveRepeat = if (isRemoteCasting) (remotePlayState?.repeatMode ?: state.repeatMode) else engineRepeat
    val effectiveShuffle = if (isRemoteCasting) (remotePlayState?.shuffle ?: state.isShuffle) else engineShuffle
    val effectiveTrackId = when {
        isRemoteCasting && remoteQueueTracks != null && remotePlayState != null -> {
            remoteQueueTracks.getOrNull(remotePlayState!!.index.coerceAtLeast(0))?.id
                ?: remoteQueueTracks.first().id
        }
        engineTrack != null -> engineTrack!!.id
        else -> state.currentTrackId
    }
    val effectiveFormatLabel = if (isRemoteCasting) {
        "AuraPlay v${remotePlayState?.auraplayVersion ?: 2} • ${connectedAuraPlay?.name.orEmpty()}"
    } else {
        engineFormat.displayLabel(fallback = "")
    }

    val effectiveState = state.copy(
        auraCoreInfo = auraCoreInfo.takeIf { it.connected || state.auraCoreInfo.connected } ?: auraCoreInfo,
        outputDevices = mergedOutputs,
        currentTrackId = effectiveTrackId,
        isPlaying = effectivePlaying,
        progress = effectiveProgress,
        positionMs = effectivePosMs,
        durationMs = effectiveDurMs,
        activeAudioFormatLabel = effectiveFormatLabel,
        repeatMode = effectiveRepeat,
        isShuffle = effectiveShuffle,
        sessionJoined = isRemoteCasting,
        sessionTitle = if (isRemoteCasting) "RemotePlay • ${connectedAuraPlay!!.name}" else "RemotePlay",
        sessionStatus = if (isRemoteCasting) {
            "AURAPLAY v${remotePlayState?.auraplayVersion ?: 2} • ${connectedAuraPlay!!.name.uppercase()}"
        } else {
            "AURAPLAY v2 • ${pairedAuraPlay.size} PARET"
        },
        sessionListeners = if (isRemoteCasting) {
            listOf(
                ListenerAvatar(
                    initials = connectedAuraPlay!!.name.take(2).uppercase(),
                    name = connectedAuraPlay!!.name,
                    tint = AuraColors.Accent,
                ),
                ListenerAvatar("MC", "Mac", AuraColors.StatusOnline),
            )
        } else {
            state.sessionListeners
        },
        sessionTracks = remoteQueueTracks ?: state.sessionTracks,
        playbackNotice = engineError,
    )

    // Auto-clear transient engine notice after 4.5s
    LaunchedEffect(engineError) {
        if (!engineError.isNullOrBlank()) {
            delay(4_500L)
        }
    }

    // Debounced remote AuraCore search when Search view is active
    LaunchedEffect(searchQuery, state.activeRail, auraCoreInfo.connected) {
        if (state.activeRail != RailSection.SEARCH || searchQuery.isBlank() || !auraCoreInfo.connected) {
            remoteSearchTracks = emptyList()
            isSearchingRemote = false
            return@LaunchedEffect
        }
        isSearchingRemote = true
        delay(260L)
        auraCore.search(searchQuery).onSuccess { hits ->
            remoteSearchTracks = hits
        }
        isSearchingRemote = false
    }

    // Fetch synced/plain lyrics whenever Lyrics view is active and currentTrack changes
    val currentTrackForLyrics = effectiveState.currentTrack
    LaunchedEffect(state.activeRail, currentTrackForLyrics.id, currentTrackForLyrics.title, currentTrackForLyrics.artist) {
        if (state.activeRail != RailSection.LYRICS) return@LaunchedEffect
        lyricsResult = LyricsResult.Loading
        lyricsResult = lyricsFetcher.fetch(
            title = currentTrackForLyrics.title,
            artist = currentTrackForLyrics.artist,
            album = currentTrackForLyrics.album,
            durationSec = (effectiveDurMs / 1000L).toInt().takeIf { it > 0 } ?: currentTrackForLyrics.durationSec,
        )
    }

    // Local + remote search matching
    val searchableTracks = remember(effectiveState.allTracks, remoteSearchTracks) {
        (remoteSearchTracks + effectiveState.allTracks).distinctBy { it.id }
    }
    val matchingTracks = remember(searchableTracks, searchQuery) {
        val q = searchQuery.trim()
        if (q.isEmpty()) searchableTracks.take(40)
        else searchableTracks.filter {
            it.title.contains(q, ignoreCase = true) ||
                it.artist.contains(q, ignoreCase = true) ||
                it.album.contains(q, ignoreCase = true)
        }
    }
    val matchingAlbums = remember(effectiveState.albums, searchQuery) {
        val q = searchQuery.trim()
        if (q.isEmpty()) effectiveState.albums
        else effectiveState.albums.filter {
            it.title.contains(q, ignoreCase = true) || it.artist.contains(q, ignoreCase = true)
        }
    }
    val matchingArtists = remember(searchableTracks, searchQuery) {
        val q = searchQuery.trim()
        searchableTracks
            .groupBy { it.artist }
            .map { (artistName, tracks) ->
                ArtistSummary(
                    name = artistName,
                    imageUrl = tracks.firstOrNull { it.coverUrl.isNotBlank() }?.coverUrl.orEmpty(),
                    artwork = paletteForKey(artistName),
                    trackCount = tracks.size,
                    albumCount = tracks.map { it.album }.distinct().size,
                )
            }
            .filter { q.isEmpty() || it.name.contains(q, ignoreCase = true) }
            .take(12)
    }

    fun activeTrackList(s: AuraDesktopState): List<TrackItem> = when (s.activeContext.kind) {
        ContextKind.ARTIST -> s.popularTracks
        ContextKind.SESSION -> s.sessionTracks
        ContextKind.PLAYLIST -> s.playlistTracks
        ContextKind.SERVER -> s.localTracks.ifEmpty { s.popularTracks }
    }

    fun playTrackInContext(track: TrackItem, queueOverride: List<TrackItem>? = null) {
        val list = queueOverride ?: activeTrackList(effectiveState).let { active ->
            if (active.any { it.id == track.id }) active else listOf(track) + active
        }
        val idx = list.indexOfFirst { it.id == track.id }.coerceAtLeast(0)
        if (isRemoteCasting) {
            auraPlay.handoffQueue(list, startIndex = idx, positionMs = 0L)
        } else {
            engine.setQueue(list, startIndex = idx, autoPlay = true)
        }
        state = state.copy(currentTrackId = track.id)
    }

    fun switchContext(targetId: String) {
        val targetKind = state.contexts.firstOrNull { it.id == targetId }?.kind
        val mappedRail = when (targetKind) {
            ContextKind.ARTIST -> RailSection.LIBRARY
            ContextKind.PLAYLIST -> RailSection.PLAYLISTS
            ContextKind.SESSION -> RailSection.LIBRARY
            ContextKind.SERVER -> RailSection.AUDIO
            null -> state.activeRail
        }
        val pushHistory = targetId != state.activeContextId
        state = state.copy(
            historyBack = if (pushHistory) state.historyBack + state.activeContextId else state.historyBack,
            historyForward = if (pushHistory) emptyList() else state.historyForward,
            activeContextId = targetId,
            activeRail = mappedRail,
            showOutputPicker = false,
        )
    }

    fun openLocalFiles() {
        val picker = onPickLocalAudioFiles ?: return
        scope.launch {
            val loaded = picker()
            if (loaded.isEmpty()) return@launch
            val combined = (loaded + state.localTracks).distinctBy { it.id }
            state = state.copy(
                localTracks = combined,
                playlistTitle = "Lokale filer (libVLC)",
                playlistTracks = combined,
                activeContextId = "playlist_gold",
                activeRail = RailSection.PLAYLISTS,
            )
            playTrackInContext(loaded.first(), queueOverride = combined)
        }
    }

    AuraAmpDesktopTheme {
        AuraScaffold(
            state = effectiveState,
            searchQuery = searchQuery,
            isSearchingRemote = isSearchingRemote,
            matchingArtists = matchingArtists,
            matchingAlbums = matchingAlbums,
            matchingTracks = matchingTracks,
            lyricsResult = lyricsResult,
            discoveredCoreServers = discoveredCoreServers,
            isBusyCore = isBusyCore,
            coreFeedback = coreFeedback,
            discoveredAuraPlay = discoveredAuraPlay,
            auraPlayStatus = auraPlayStatus,
            pendingSas = pendingSas,
            isVlcAvailable = engine.isEngineAvailable,
            onSearchQueryChange = { searchQuery = it },
            onSelectSearchArtist = { artist ->
                val artistTracks = searchableTracks.filter { it.artist.equals(artist.name, ignoreCase = true) }
                val artistAlbums = effectiveState.albums.filter { it.artist.equals(artist.name, ignoreCase = true) }
                state = state.copy(
                    artistName = artist.name,
                    artistImageUrl = artist.imageUrl,
                    artistArtwork = artist.artwork,
                    newRelease = artistTracks.firstOrNull() ?: state.newRelease,
                    popularTracks = artistTracks.ifEmpty { state.popularTracks },
                    albums = artistAlbums.ifEmpty { state.albums },
                    contexts = state.contexts.map { c ->
                        if (c.kind == ContextKind.ARTIST) c.copy(title = artist.name.uppercase()) else c
                    },
                    activeContextId = "artist_weeknd",
                    activeRail = RailSection.LIBRARY,
                )
            },
            onSelectRail = { section ->
                when (section) {
                    RailSection.SEARCH -> state = state.copy(activeRail = RailSection.SEARCH, showOutputPicker = false)
                    RailSection.LYRICS -> state = state.copy(activeRail = RailSection.LYRICS, showOutputPicker = false)
                    RailSection.LIBRARY -> switchContext("artist_weeknd")
                    RailSection.PLAYLISTS -> switchContext("playlist_gold")
                    RailSection.AUDIO -> switchContext("server_auracore")
                }
            },
            onSelectContext = ::switchContext,
            onHistoryBack = {
                val prev = state.historyBack.lastOrNull() ?: return@AuraScaffold
                val prevKind = state.contexts.firstOrNull { it.id == prev }?.kind
                val mappedRail = when (prevKind) {
                    ContextKind.PLAYLIST -> RailSection.PLAYLISTS
                    ContextKind.SERVER -> RailSection.AUDIO
                    else -> RailSection.LIBRARY
                }
                state = state.copy(
                    historyBack = state.historyBack.dropLast(1),
                    historyForward = listOf(state.activeContextId) + state.historyForward,
                    activeContextId = prev,
                    activeRail = mappedRail,
                    showOutputPicker = false,
                )
            },
            onHistoryForward = {
                val next = state.historyForward.firstOrNull() ?: return@AuraScaffold
                val nextKind = state.contexts.firstOrNull { it.id == next }?.kind
                val mappedRail = when (nextKind) {
                    ContextKind.PLAYLIST -> RailSection.PLAYLISTS
                    ContextKind.SERVER -> RailSection.AUDIO
                    else -> RailSection.LIBRARY
                }
                state = state.copy(
                    historyBack = state.historyBack + state.activeContextId,
                    historyForward = state.historyForward.drop(1),
                    activeContextId = next,
                    activeRail = mappedRail,
                    showOutputPicker = false,
                )
            },
            onToggleFollow = {
                val nextFollow = !state.isFollowingArtist
                state = state.copy(isFollowingArtist = nextFollow)
                scope.launch { auraCore.syncFollow(state.artistName, state.artistImageUrl, nextFollow) }
            },
            onPlayTrack = { track -> playTrackInContext(track) },
            onToggleLike = { trackId ->
                var toggledTrack: TrackItem? = null
                fun toggleList(list: List<TrackItem>): List<TrackItem> = list.map { t ->
                    if (t.id == trackId) {
                        val liked = !t.isLiked
                        t.copy(isLiked = liked, likesCount = (t.likesCount + if (liked) 1 else -1).coerceAtLeast(0))
                            .also { toggledTrack = it }
                    } else {
                        t
                    }
                }
                state = state.copy(
                    popularTracks = toggleList(state.popularTracks),
                    sessionTracks = toggleList(state.sessionTracks),
                    playlistTracks = toggleList(state.playlistTracks),
                    libraryTracks = toggleList(state.libraryTracks),
                    localTracks = toggleList(state.localTracks),
                    newRelease = if (state.newRelease.id == trackId) {
                        state.newRelease.copy(isLiked = !state.newRelease.isLiked).also { toggledTrack = it }
                    } else {
                        state.newRelease
                    },
                )
                toggledTrack?.let { tr ->
                    scope.launch { auraCore.syncLike(tr, tr.isLiked) }
                }
            },
            onTogglePlay = {
                if (isRemoteCasting) {
                    auraPlay.togglePlay()
                } else {
                    if (engine.currentTrack.value == null) {
                        playTrackInContext(effectiveState.currentTrack)
                    } else {
                        engine.togglePlayPause()
                    }
                }
            },
            onPrevious = {
                if (isRemoteCasting) auraPlay.previous() else engine.previous()
            },
            onNext = {
                if (isRemoteCasting) auraPlay.next() else engine.next()
            },
            onToggleShuffle = {
                if (isRemoteCasting) auraPlay.setShuffle(!effectiveShuffle) else engine.toggleShuffle()
            },
            onCycleRepeat = {
                val nextMode = when (effectiveRepeat) {
                    RepeatMode.OFF -> RepeatMode.ALL
                    RepeatMode.ALL -> RepeatMode.ONE
                    RepeatMode.ONE -> RepeatMode.OFF
                }
                if (isRemoteCasting) auraPlay.setRepeatMode(nextMode) else engine.setRepeatMode(nextMode)
            },
            onSeek = { frac ->
                val targetMs = (effectiveDurMs * frac.coerceIn(0f, 1f)).toLong()
                if (isRemoteCasting) auraPlay.seekTo(targetMs) else engine.seekTo(targetMs)
            },
            onSeekToMs = { targetMs ->
                if (isRemoteCasting) auraPlay.seekTo(targetMs) else engine.seekTo(targetMs)
            },
            onToggleSessionJoin = {
                if (isRemoteCasting) {
                    auraPlay.disconnectRemote(pauseRemote = true)
                } else {
                    val tv = pairedAuraPlay.firstOrNull()
                    if (tv != null) {
                        engine.pause()
                        auraPlay.connectPaired(tv.deviceId)
                        val queue = activeTrackList(effectiveState)
                        val idx = queue.indexOfFirst { it.id == effectiveState.currentTrackId }.coerceAtLeast(0)
                        auraPlay.handoffQueue(queue, startIndex = idx, positionMs = effectivePosMs)
                    } else {
                        switchContext("server_auracore")
                        auraPlay.scan()
                    }
                }
            },
            onToggleOutputPicker = {
                state = state.copy(showOutputPicker = !state.showOutputPicker)
            },
            onSelectOutput = { deviceId ->
                val chosen = mergedOutputs.firstOrNull { it.id == deviceId }
                if (chosen != null && chosen.isRemoteAuraPlay) {
                    engine.pause()
                    auraPlay.connectPaired(chosen.deviceId)
                    val queue = activeTrackList(effectiveState)
                    val idx = queue.indexOfFirst { it.id == effectiveState.currentTrackId }.coerceAtLeast(0)
                    auraPlay.handoffQueue(queue, startIndex = idx, positionMs = effectivePosMs)
                } else {
                    if (isRemoteCasting) auraPlay.disconnectRemote(pauseRemote = true)
                    state = state.copy(
                        outputDevices = state.outputDevices.map { it.copy(active = it.id == deviceId) },
                    )
                }
                state = state.copy(showOutputPicker = false)
            },
            onToggleTvMode = {
                state = state.copy(isTvMode = !state.isTvMode)
            },
            onDiscoverCore = {
                scope.launch {
                    isBusyCore = true
                    coreFeedback = "Søker etter AuraCore på lokalnettet (UDP 47132)…"
                    val found = auraCore.discoverServers()
                    discoveredCoreServers = found
                    coreFeedback = if (found.isEmpty()) {
                        "Ingen AuraCore-server funnet på LAN — skriv inn IP eller Tailscale-adresse."
                    } else {
                        "Fant ${found.size} AuraCore-server(e)."
                    }
                    isBusyCore = false
                }
            },
            onPairCore = { baseUrl, code ->
                scope.launch {
                    isBusyCore = true
                    coreFeedback = "Kobler til AuraCore med TLS-pinning…"
                    val res = auraCore.claimCode(baseUrl, code)
                    res.onSuccess { info ->
                        coreFeedback = "Paret med ${info.serverName}! Henter musikkbibliotek…"
                        auraCore.loadLibrary().onSuccess { lib ->
                            applyAuraCoreLibrary(lib)
                            coreFeedback = "Synkronisert ${lib.tracks.size} låter og ${lib.albums.size} album fra ${info.serverName}."
                        }.onFailure { err ->
                            coreFeedback = "Tilkoblet, men kunne ikke hente bibliotek: ${err.message}"
                        }
                    }.onFailure { err ->
                        coreFeedback = err.message ?: "Paring med AuraCore feilet."
                    }
                    isBusyCore = false
                }
            },
            onSyncCore = {
                scope.launch {
                    isBusyCore = true
                    coreFeedback = "Synkroniserer bibliotek fra AuraCore…"
                    auraCore.loadLibrary().onSuccess { lib ->
                        applyAuraCoreLibrary(lib)
                        coreFeedback = "Oppdatert: ${lib.tracks.size} spor, ${lib.albums.size} album."
                    }.onFailure { err ->
                        coreFeedback = "Synkronisering feilet: ${err.message}"
                    }
                    isBusyCore = false
                }
            },
            onUnpairCore = {
                scope.launch {
                    auraCore.unpair()
                    coreFeedback = "Koblet fra AuraCore."
                }
            },
            onScanAuraPlay = { auraPlay.scan() },
            onPairAuraPlay = { dev, code -> auraPlay.pairDevice(dev, code) },
            onConfirmSas = { matches -> auraPlay.confirmSas(matches) },
            onOpenLocalFiles = ::openLocalFiles,
            modifier = modifier,
        )
    }
}
