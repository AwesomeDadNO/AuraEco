package no.aura.amp.desktop.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import no.aura.amp.desktop.core.AuraPlayDevice
import no.aura.amp.desktop.core.DiscoveredCoreServer
import no.aura.amp.desktop.core.LyricsResult
import no.aura.amp.desktop.core.PendingSasPrompt
import no.aura.amp.desktop.model.AlbumItem
import no.aura.amp.desktop.model.ArtistSummary
import no.aura.amp.desktop.model.AuraDesktopState
import no.aura.amp.desktop.model.ContextKind
import no.aura.amp.desktop.model.OutputDevice
import no.aura.amp.desktop.model.RailSection
import no.aura.amp.desktop.model.TrackItem
import no.aura.amp.desktop.theme.AuraColors
import no.aura.amp.desktop.theme.auraBackdrop
import no.aura.amp.desktop.ui.components.AuraNavigationRail
import no.aura.amp.desktop.ui.components.ContextHeaderRow
import no.aura.amp.desktop.ui.components.PlayerBottomBar
import no.aura.amp.desktop.ui.screens.ArtistShowcaseScreen
import no.aura.amp.desktop.ui.screens.LyricsScreen
import no.aura.amp.desktop.ui.screens.SearchScreen
import no.aura.amp.desktop.ui.screens.ServerDeviceScreen
import no.aura.amp.desktop.ui.screens.SessionQueueScreen

/**
 * 4-Zone Frameless Shell shared 100% between Desktop and TV:
 *  - Zone 1: Top Context Header Row
 *  - Zone 2: Dynamic Canvas (Artist Showcase / RemotePlay Queue / Playlist / Server / Search / Lyrics)
 *  - Zone 3: Persistent Bottom Dock (anchored flush to the bottom edge)
 *  - Zone 4: Left Icon Rail (68.dp wide, edge-focused on TV)
 */
@Composable
fun AuraScaffold(
    state: AuraDesktopState,
    searchQuery: String,
    isSearchingRemote: Boolean,
    matchingArtists: List<ArtistSummary>,
    matchingAlbums: List<AlbumItem>,
    matchingTracks: List<TrackItem>,
    lyricsResult: LyricsResult,
    discoveredCoreServers: List<DiscoveredCoreServer>,
    isBusyCore: Boolean,
    coreFeedback: String?,
    discoveredAuraPlay: List<AuraPlayDevice>,
    auraPlayStatus: String?,
    pendingSas: PendingSasPrompt?,
    isVlcAvailable: Boolean,
    onSearchQueryChange: (String) -> Unit,
    onSelectSearchArtist: (ArtistSummary) -> Unit,
    onSelectRail: (RailSection) -> Unit,
    onSelectContext: (String) -> Unit,
    onHistoryBack: () -> Unit,
    onHistoryForward: () -> Unit,
    onToggleFollow: () -> Unit,
    onPlayTrack: (TrackItem) -> Unit,
    onToggleLike: (String) -> Unit,
    onTogglePlay: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onSeek: (Float) -> Unit,
    onSeekToMs: (Long) -> Unit,
    onToggleSessionJoin: () -> Unit,
    onToggleOutputPicker: () -> Unit,
    onSelectOutput: (String) -> Unit,
    onToggleTvMode: () -> Unit,
    onDiscoverCore: () -> Unit,
    onPairCore: (String, String) -> Unit,
    onSyncCore: () -> Unit,
    onUnpairCore: () -> Unit,
    onScanAuraPlay: () -> Unit,
    onPairAuraPlay: (AuraPlayDevice, String) -> Unit,
    onConfirmSas: (Boolean) -> Unit,
    onOpenLocalFiles: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val topCardsFocus = remember { FocusRequester() }
    val contentFocus = remember { FocusRequester() }
    val dockPlayFocus = remember { FocusRequester() }
    val railFocus = remember { FocusRequester() }
    val searchFieldFocus = remember { FocusRequester() }

    var isTextInputFocused by remember { mutableStateOf(false) }

    // TV rule: initial focus lands directly on Zone 2 (first popular song / first queue item),
    // never trapping the user on the left rail.
    LaunchedEffect(state.isTvMode, state.activeContextId, state.activeRail) {
        if (state.isTvMode && state.activeRail != RailSection.SEARCH) {
            runCatching { contentFocus.requestFocus() }
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .auraBackdrop()
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val cmdOrCtrl = event.isMetaPressed || event.isCtrlPressed
                when {
                    // Cmd+K / Ctrl+K -> Search
                    cmdOrCtrl && event.key == Key.K -> {
                        onSelectRail(RailSection.SEARCH)
                        runCatching { searchFieldFocus.requestFocus() }
                        true
                    }
                    // Cmd+O / Ctrl+O -> Open local FLAC/MP3/WAV/M4A files
                    cmdOrCtrl && event.key == Key.O -> {
                        onOpenLocalFiles()
                        true
                    }
                    // Escape -> close output picker or clear/exit Search
                    event.key == Key.Escape -> {
                        when {
                            state.showOutputPicker -> {
                                onToggleOutputPicker()
                                true
                            }
                            state.activeRail == RailSection.SEARCH -> {
                                if (searchQuery.isNotEmpty()) {
                                    onSearchQueryChange("")
                                } else {
                                    isTextInputFocused = false
                                    onSelectContext(state.activeContextId)
                                }
                                true
                            }
                            else -> false
                        }
                    }
                    // Spacebar -> global Play/Pause when not typing into a text field
                    !isTextInputFocused && event.key == Key.Spacebar -> {
                        onTogglePlay()
                        true
                    }
                    // Cmd+Left / Cmd+Right -> previous / next track
                    !isTextInputFocused && cmdOrCtrl && event.key == Key.DirectionLeft -> {
                        onPrevious()
                        true
                    }
                    !isTextInputFocused && cmdOrCtrl && event.key == Key.DirectionRight -> {
                        onNext()
                        true
                    }
                    // Alt+Left / Alt+Right -> history navigation
                    !isTextInputFocused && event.isAltPressed && event.key == Key.DirectionLeft -> {
                        onHistoryBack()
                        true
                    }
                    !isTextInputFocused && event.isAltPressed && event.key == Key.DirectionRight -> {
                        onHistoryForward()
                        true
                    }
                    else -> false
                }
            },
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Upper area: Left Rail (Zone 4) + Top Context Cards (Zone 1) + Dynamic Canvas (Zone 2)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) {
                AuraNavigationRail(
                    activeSection = state.activeRail,
                    onSelectSection = onSelectRail,
                    railFocusRequester = railFocus,
                    contentFocusRequester = contentFocus,
                    dockPlayFocusRequester = dockPlayFocus,
                )

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxSize(),
                ) {
                    val serverChipTitle = when {
                        state.auraCoreInfo.connected -> "${state.auraCoreInfo.serverName} • ${state.activeOutput.name}"
                        else -> "AuraCore • ${state.activeOutput.name}"
                    }

                    ContextHeaderRow(
                        contexts = state.contexts,
                        activeContextId = if (state.activeRail == RailSection.SEARCH || state.activeRail == RailSection.LYRICS) "" else state.activeContextId,
                        activeOutputName = serverChipTitle,
                        isPlaying = state.isPlaying,
                        isTvMode = state.isTvMode,
                        canGoBack = state.historyBack.isNotEmpty(),
                        canGoForward = state.historyForward.isNotEmpty(),
                        onBack = onHistoryBack,
                        onForward = onHistoryForward,
                        onSelectContext = onSelectContext,
                        topCardsFocusRequester = topCardsFocus,
                        contentFocusRequester = contentFocus,
                        railFocusRequester = railFocus,
                    )

                    // Zone 2: Dynamic Canvas (frameless over the forest-green -> #0D0D0F backdrop)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                    ) {
                        when {
                            state.activeRail == RailSection.SEARCH -> SearchScreen(
                                query = searchQuery,
                                onQueryChange = onSearchQueryChange,
                                isSearchingRemote = isSearchingRemote,
                                matchingArtists = matchingArtists,
                                matchingAlbums = matchingAlbums,
                                matchingTracks = matchingTracks,
                                currentTrackId = state.currentTrackId,
                                isPlaying = state.isPlaying,
                                progress = state.progress,
                                onSelectArtist = onSelectSearchArtist,
                                onSelectAlbum = { album ->
                                    val matching = state.allTracks.firstOrNull {
                                        it.album.equals(album.title, ignoreCase = true)
                                    } ?: state.popularTracks.first()
                                    onPlayTrack(matching)
                                },
                                onPlayTrack = onPlayTrack,
                                onToggleLike = onToggleLike,
                                onTextInputFocusChanged = { isTextInputFocused = it },
                                searchFieldFocusRequester = searchFieldFocus,
                                topCardsFocusRequester = topCardsFocus,
                                dockPlayFocusRequester = dockPlayFocus,
                                railFocusRequester = railFocus,
                            )

                            state.activeRail == RailSection.LYRICS -> LyricsScreen(
                                track = state.currentTrack,
                                audioFormatLabel = state.activeAudioFormatLabel,
                                isPlaying = state.isPlaying,
                                positionMs = state.positionMs,
                                lyricsResult = lyricsResult,
                                onSeekToMs = onSeekToMs,
                                contentFocusRequester = contentFocus,
                                topCardsFocusRequester = topCardsFocus,
                                dockPlayFocusRequester = dockPlayFocus,
                                railFocusRequester = railFocus,
                            )

                            state.activeContext.kind == ContextKind.ARTIST -> ArtistShowcaseScreen(
                                artistName = state.artistName,
                                audioSpec = state.activeAudioFormatLabel.ifBlank { state.artistAudioSpec },
                                isFollowing = state.isFollowingArtist,
                                newRelease = state.newRelease,
                                popularTracks = state.popularTracks,
                                albums = state.albums,
                                currentTrackId = state.currentTrackId,
                                isPlaying = state.isPlaying,
                                onToggleFollow = onToggleFollow,
                                onPlayTrack = onPlayTrack,
                                onToggleLike = onToggleLike,
                                onSelectAlbum = { album ->
                                    val matching = state.allTracks.firstOrNull {
                                        it.album.equals(album.title, ignoreCase = true)
                                    } ?: state.popularTracks.first()
                                    onPlayTrack(matching)
                                },
                                contentFocusRequester = contentFocus,
                                topCardsFocusRequester = topCardsFocus,
                                dockPlayFocusRequester = dockPlayFocus,
                                railFocusRequester = railFocus,
                                artistImageUrl = state.artistImageUrl,
                                artistArtwork = state.artistArtwork,
                            )

                            state.activeContext.kind == ContextKind.SESSION -> SessionQueueScreen(
                                eyebrow = state.sessionHost,
                                title = state.sessionTitle,
                                description = state.sessionDescription,
                                isLiveSession = true,
                                statusLabel = state.sessionStatus,
                                actionLabel = if (state.sessionJoined) "Koble fra TV" else "Send kø til TV",
                                listeners = state.sessionListeners,
                                tracks = state.sessionTracks,
                                currentTrackId = state.currentTrackId,
                                isPlaying = state.isPlaying,
                                progress = state.progress,
                                onPrimaryAction = onToggleSessionJoin,
                                onPlayTrack = onPlayTrack,
                                onToggleLike = onToggleLike,
                                contentFocusRequester = contentFocus,
                                topCardsFocusRequester = topCardsFocus,
                                dockPlayFocusRequester = dockPlayFocus,
                                railFocusRequester = railFocus,
                            )

                            state.activeContext.kind == ContextKind.PLAYLIST -> SessionQueueScreen(
                                eyebrow = if (state.localTracks.isNotEmpty()) "LOKALE FILER • LIBVLC" else "SPILLELISTE • TAPSFRI FLAC",
                                title = state.playlistTitle,
                                description = if (state.auraCoreInfo.connected) {
                                    "Synkronisert fra ${state.auraCoreInfo.serverName} over kryptert tilkobling."
                                } else {
                                    "Kuratert høyoppløst spilleliste – åpne lokale FLAC/MP3-filer med Cmd+O."
                                },
                                isLiveSession = false,
                                statusLabel = "${state.playlistTracks.size} LÅTER • FLAC 24-BIT",
                                actionLabel = "Spill av alle",
                                listeners = emptyList(),
                                tracks = state.playlistTracks,
                                currentTrackId = state.currentTrackId,
                                isPlaying = state.isPlaying,
                                progress = state.progress,
                                onPrimaryAction = {
                                    state.playlistTracks.firstOrNull()?.let(onPlayTrack)
                                },
                                onPlayTrack = onPlayTrack,
                                onToggleLike = onToggleLike,
                                contentFocusRequester = contentFocus,
                                topCardsFocusRequester = topCardsFocus,
                                dockPlayFocusRequester = dockPlayFocus,
                                railFocusRequester = railFocus,
                            )

                            state.activeContext.kind == ContextKind.SERVER -> ServerDeviceScreen(
                                devices = state.outputDevices,
                                onSelectOutput = onSelectOutput,
                                contentFocusRequester = contentFocus,
                                topCardsFocusRequester = topCardsFocus,
                                dockPlayFocusRequester = dockPlayFocus,
                                railFocusRequester = railFocus,
                                auraCoreInfo = state.auraCoreInfo,
                                discoveredCoreServers = discoveredCoreServers,
                                isBusyCore = isBusyCore,
                                coreFeedback = coreFeedback,
                                onDiscoverCore = onDiscoverCore,
                                onPairCore = onPairCore,
                                onSyncCore = onSyncCore,
                                onUnpairCore = onUnpairCore,
                                discoveredAuraPlay = discoveredAuraPlay,
                                auraPlayStatus = auraPlayStatus,
                                pendingSas = pendingSas,
                                onScanAuraPlay = onScanAuraPlay,
                                onPairAuraPlay = onPairAuraPlay,
                                onConfirmSas = onConfirmSas,
                                localTracksCount = state.localTracks.size,
                                isVlcAvailable = isVlcAvailable,
                                onOpenLocalFiles = onOpenLocalFiles,
                                onTextInputFocusChanged = { isTextInputFocused = it },
                            )
                        }
                    }
                }
            }

            // Zone 3: Persistent Bottom Dock (anchored seamlessly flush to bottom edge)
            PlayerBottomBar(
                track = state.currentTrack,
                isPlaying = state.isPlaying,
                progress = state.progress,
                isShuffle = state.isShuffle,
                repeatMode = state.repeatMode,
                activeOutput = state.activeOutput,
                isTvMode = state.isTvMode,
                onTogglePlay = onTogglePlay,
                onPrevious = onPrevious,
                onNext = onNext,
                onToggleShuffle = onToggleShuffle,
                onCycleRepeat = onCycleRepeat,
                onSeek = onSeek,
                onToggleOutputPicker = onToggleOutputPicker,
                onToggleTvMode = onToggleTvMode,
                dockPlayFocusRequester = dockPlayFocus,
                contentFocusRequester = contentFocus,
                positionMs = state.positionMs,
                durationMs = state.durationMs,
                audioFormatLabel = state.activeAudioFormatLabel,
            )
        }

        // Subtle floating playback notice (e.g., when tapping a demo track without audio source)
        AnimatedVisibility(
            visible = !state.playbackNotice.isNullOrBlank(),
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(start = 86.dp, bottom = 92.dp),
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(AuraColors.CardSurface)
                    .border(1.dp, AuraColors.AccentBorder, RoundedCornerShape(8.dp))
                    .padding(horizontal = 14.dp, vertical = 8.dp),
            ) {
                Text(
                    text = state.playbackNotice.orEmpty(),
                    color = AuraColors.TextPrimary,
                    fontSize = 12.sp,
                )
            }
        }

        // Floating Output Device Picker popover above the bottom-right dock button
        AnimatedVisibility(
            visible = state.showOutputPicker,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 20.dp, bottom = 92.dp),
        ) {
            OutputDevicePopover(
                devices = state.outputDevices,
                onSelect = onSelectOutput,
            )
        }
    }
}

@Composable
private fun OutputDevicePopover(
    devices: List<OutputDevice>,
    onSelect: (String) -> Unit,
) {
    val shape = RoundedCornerShape(12.dp)
    Column(
        modifier = Modifier
            .width(310.dp)
            .clip(shape)
            .background(AuraColors.CardSurface)
            .border(1.dp, AuraColors.AccentBorder, shape)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = "LYDUTGANG • LOKAL / AURAPLAY v2",
            color = AuraColors.TextSecondary,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.9.sp,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
        devices.forEach { device ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (device.active) AuraColors.AccentTint else AuraColors.CardSurfaceSubtle)
                    .clickable { onSelect(device.id) }
                    .padding(horizontal = 10.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = if (device.isRemoteAuraPlay) Icons.Rounded.Tv else Icons.Rounded.Speaker,
                    contentDescription = null,
                    tint = if (device.active) AuraColors.Accent else AuraColors.TextSecondary,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = device.name,
                        color = if (device.active) AuraColors.Accent else AuraColors.TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "${device.transport} • ${device.spec}",
                        color = AuraColors.TextSecondary,
                        fontSize = 11.sp,
                    )
                }
                if (device.active) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        tint = AuraColors.Accent,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
    }
}
