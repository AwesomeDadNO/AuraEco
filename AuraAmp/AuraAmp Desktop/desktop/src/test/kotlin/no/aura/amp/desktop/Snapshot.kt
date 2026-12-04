package no.aura.amp.desktop

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import no.aura.amp.desktop.audio.EqualizerState
import no.aura.amp.desktop.audio.InMemoryEqualizerStore
import no.aura.amp.desktop.core.ArtistReleaseAlert
import no.aura.amp.desktop.core.LyricsFetcher
import no.aura.amp.desktop.core.LyricsResult
import no.aura.amp.desktop.core.MusicVideoItem
import no.aura.amp.desktop.core.parseSyncedLrc
import no.aura.amp.desktop.model.AlbumItem
import no.aura.amp.desktop.model.AuraDesktopState
import no.aura.amp.desktop.model.DemoCatalog
import no.aura.amp.desktop.model.HomeRightPane
import no.aura.amp.desktop.model.RailSection
import no.aura.amp.desktop.model.paletteForKey
import no.aura.amp.desktop.ui.AuraAmpApp
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import kotlin.system.exitProcess

/**
 * Renders off-screen visual snapshots of all primary modes at 1440x900 @2x so we can verify
 * the frameless architecture, #062922 -> #0D0D0F palette, #322D2A cards, and #FF7A00 accents directly.
 */
fun main(args: Array<String>) {
    val outDir = File(args.firstOrNull() ?: "build/snapshots").apply { mkdirs() }

    renderSnapshot(
        file = File(outDir, "mode_0_home_trending.png"),
        state = AuraDesktopState(
            activeRail = RailSection.HOME,
            activeContextId = "home_trending",
            currentTrackId = "t1",
            isPlaying = true,
            progress = 0.62f,
        ),
    )

    renderSnapshot(
        file = File(outDir, "mode_a_artist_showcase.png"),
        state = AuraDesktopState(
            activeRail = RailSection.LIBRARY,
            activeContextId = "artist_weeknd",
            currentTrackId = "t1",
            isPlaying = true,
            progress = 0.62f,
        ),
    )

    renderSnapshot(
        file = File(outDir, "mode_b_remoteplay_queue.png"),
        state = AuraDesktopState(
            activeContextId = "session_remote",
            currentTrackId = "s2",
            isPlaying = true,
            progress = 0.56f,
        ),
    )

    renderSnapshot(
        file = File(outDir, "mode_c_search_view.png"),
        state = AuraDesktopState(
            activeRail = RailSection.SEARCH,
            activeContextId = "artist_weeknd",
            currentTrackId = "t1",
            isPlaying = true,
            progress = 0.45f,
        ),
    )

    val sampleLyrics = LyricsFetcher { _, _, _, _ ->
        LyricsResult.Found(
            synced = parseSyncedLrc(
                """
                [00:14.00] I've been tryna call
                [00:18.50] I've been on my own for long enough
                [00:24.00] Maybe you can show me how to love, maybe
                [00:30.00] I'm going through withdrawals
                [00:35.00] You don't even have to do too much
                [00:40.00] You can turn me on with just a touch, baby
                [01:50.00] I said, ooh, I'm blinded by the lights
                [02:02.00] No, I can't sleep until I feel your touch
                [02:14.00] I said, ooh, I'm drowning in the night
                """.trimIndent()
            )
        )
    }

    renderSnapshot(
        file = File(outDir, "mode_d_lyrics_view.png"),
        state = AuraDesktopState(
            activeRail = RailSection.LYRICS,
            activeContextId = "artist_weeknd",
            currentTrackId = "t1",
            isPlaying = true,
            progress = 0.62f,
        ),
        lyricsFetcher = sampleLyrics,
    )

    renderSnapshot(
        file = File(outDir, "mode_e_server_auracore.png"),
        state = AuraDesktopState(
            activeRail = RailSection.AUDIO,
            activeContextId = "server_auracore",
            currentTrackId = "t1",
            isPlaying = true,
            progress = 0.62f,
        ),
    )

    renderSnapshot(
        file = File(outDir, "mode_f_playlists_menu.png"),
        state = AuraDesktopState(
            activeRail = RailSection.PLAYLISTS,
            activeContextId = "playlist_gold",
            selectedPlaylistId = "pl_late_night",
            currentTrackId = "p1",
            isPlaying = true,
            progress = 0.48f,
        ),
    )

    renderSnapshot(
        file = File(outDir, "mode_g_screensaver_mode.png"),
        state = AuraDesktopState(
            activeRail = RailSection.LIBRARY,
            activeContextId = "artist_weeknd",
            currentTrackId = "t1",
            isPlaying = true,
            progress = 0.62f,
            isScreensaverActive = true,
        ),
        lyricsFetcher = sampleLyrics,
    )

    renderSnapshot(
        file = File(outDir, "mode_h_profile_settings.png"),
        state = AuraDesktopState(
            activeRail = RailSection.PROFILE,
            activeContextId = "home_trending",
            currentTrackId = "t1",
            isPlaying = true,
            progress = 0.62f,
        ),
    )

    renderSnapshot(
        file = File(outDir, "mode_i_following_artists.png"),
        state = AuraDesktopState(
            activeRail = RailSection.FOLLOWING,
            activeContextId = "home_trending",
            currentTrackId = "t1",
            isPlaying = true,
            progress = 0.62f,
        ),
    )

    renderSnapshot(
        file = File(outDir, "mode_j_widget_edit_mode.png"),
        state = AuraDesktopState(
            activeRail = RailSection.HOME,
            activeContextId = "home_trending",
            currentTrackId = "t1",
            isPlaying = true,
            progress = 0.62f,
            isEditingWidgets = true,
        ),
    )

    renderSnapshot(
        file = File(outDir, "mode_k_home_right_queue.png"),
        state = AuraDesktopState(
            activeRail = RailSection.HOME,
            activeContextId = "home_trending",
            homeRightPane = HomeRightPane.QUEUE,
            currentTrackId = "s2",
            activeQueueTracks = DemoCatalog.sessionTracks,
            activeTrackOverride = DemoCatalog.sessionTracks[1],
            activeSourceTitle = "Sen Kveld • Hi-Res",
            isPlaying = true,
            progress = 0.62f,
        ),
    )

    renderSnapshot(
        file = File(outDir, "mode_p_home_right_favorites.png"),
        state = AuraDesktopState(
            activeRail = RailSection.HOME,
            activeContextId = "home_trending",
            homeRightPane = HomeRightPane.FAVORITES,
            currentTrackId = "s2",
            activeQueueTracks = DemoCatalog.sessionTracks,
            activeTrackOverride = DemoCatalog.sessionTracks[1],
            activeSourceTitle = "Mine favoritter",
            isPlaying = true,
            progress = 0.44f,
        ),
    )

    renderSnapshot(
        file = File(outDir, "mode_l_home_right_charts.png"),
        state = AuraDesktopState(
            activeRail = RailSection.HOME,
            activeContextId = "home_trending",
            homeRightPane = HomeRightPane.CHARTS,
            currentTrackId = "t1",
            isPlaying = true,
            progress = 0.62f,
        ),
    )

    val sampleReleaseAlerts = listOf(
        ArtistReleaseAlert(
            id = "rel_1",
            artistId = "4050205",
            artistName = "The Weeknd",
            albumId = "alb_hurry_up",
            title = "Hurry Up Tomorrow (Deluxe)",
            releaseDate = "2026-11-28",
            recordType = "Album",
            coverUrl = "",
            artwork = paletteForKey("The Weeknd|Hurry Up Tomorrow"),
            isUnread = true,
        ),
        ArtistReleaseAlert(
            id = "rel_2",
            artistId = "12246",
            artistName = "Aurora",
            albumId = "alb_aurora_new",
            title = "Echoes of the Fjord",
            releaseDate = "2026-11-21",
            recordType = "Single",
            coverUrl = "",
            artwork = paletteForKey("Aurora|Echoes of the Fjord"),
            isUnread = true,
        ),
        ArtistReleaseAlert(
            id = "rel_3",
            artistId = "27",
            artistName = "Daft Punk",
            albumId = "alb_dp_10",
            title = "Random Access Memories (Drumless)",
            releaseDate = "2026-11-05",
            recordType = "Album",
            coverUrl = "",
            artwork = paletteForKey("Daft Punk|Random Access Memories"),
            isUnread = false,
        ),
    )

    renderSnapshot(
        file = File(outDir, "mode_m_browse_spotify_style.png"),
        state = AuraDesktopState(
            activeRail = RailSection.BROWSE,
            activeContextId = "home_trending",
            currentTrackId = "t1",
            isPlaying = true,
            progress = 0.62f,
        ),
        initialReleaseAlerts = sampleReleaseAlerts,
        initialBrowseNewReleases = DemoCatalog.albums,
    )

    renderSnapshot(
        file = File(outDir, "mode_n_release_notifications.png"),
        state = AuraDesktopState(
            activeRail = RailSection.NOTIFICATIONS,
            activeContextId = "home_trending",
            currentTrackId = "t1",
            isPlaying = true,
            progress = 0.62f,
        ),
        initialReleaseAlerts = sampleReleaseAlerts,
    )

    renderSnapshot(
        file = File(outDir, "mode_o_equalizer_popover.png"),
        state = AuraDesktopState(
            activeRail = RailSection.HOME,
            activeContextId = "home_trending",
            currentTrackId = "t1",
            isPlaying = true,
            progress = 0.62f,
            showEqualizerPopover = true,
        ),
        equalizerState = EqualizerState(
            enabled = true,
            activePresetId = "eq_hifi",
            preampDb = 1.0f,
            bands = listOf(2.8f, 2.0f, 0.8f, 0.0f, 0.4f, 1.2f, 2.2f, 3.0f, 3.2f, 2.5f),
        ),
        initialReleaseAlerts = sampleReleaseAlerts,
    )

    renderSnapshot(
        file = File(outDir, "mode_q_about_screen.png"),
        state = AuraDesktopState(
            activeRail = RailSection.ABOUT,
            activeContextId = "home_trending",
            currentTrackId = "t1",
            isPlaying = true,
            progress = 0.62f,
            highlightAboutQualityInfo = true,
        ),
    )

    val sampleMusicVideos = listOf(
        MusicVideoItem(
            id = "mv_1",
            title = "Blinding Lights (Official Video)",
            artist = "The Weeknd",
            quality = "4K",
            durationSec = 262,
            artwork = paletteForKey("The Weeknd|Blinding Lights Video"),
        ),
        MusicVideoItem(
            id = "mv_2",
            title = "Instant Crush (4K Remaster)",
            artist = "Daft Punk feat. Julian Casablancas",
            quality = "4K",
            durationSec = 339,
            artwork = paletteForKey("Daft Punk|Instant Crush"),
        ),
        MusicVideoItem(
            id = "mv_3",
            title = "Runaway (Live at Nidaros)",
            artist = "Aurora",
            quality = "1080p",
            durationSec = 254,
            artwork = paletteForKey("Aurora|Runaway"),
        ),
    )

    renderSnapshot(
        file = File(outDir, "mode_r_tv_1280x720_home.png"),
        state = AuraDesktopState(
            isTvMode = true,
            activeRail = RailSection.HOME,
            activeContextId = "home_trending",
            currentTrackId = "t1",
            isPlaying = true,
            progress = 0.62f,
            musicVideos = sampleMusicVideos,
        ),
        widthDp = 1280,
        heightDp = 720,
    )

    renderSnapshot(
        file = File(outDir, "mode_s_tv_1280x720_rail_expanded.png"),
        state = AuraDesktopState(
            isTvMode = true,
            activeRail = RailSection.HOME,
            activeContextId = "home_trending",
            currentTrackId = "t1",
            isPlaying = true,
            progress = 0.62f,
            musicVideos = sampleMusicVideos,
        ),
        widthDp = 1280,
        heightDp = 720,
        forceTvRailExpanded = true,
    )

    renderSnapshot(
        file = File(outDir, "mode_t_tv_1280x720_profile.png"),
        state = AuraDesktopState(
            isTvMode = true,
            activeRail = RailSection.PROFILE,
            activeContextId = "home_trending",
            currentTrackId = "t1",
            isPlaying = true,
            progress = 0.62f,
            musicVideos = sampleMusicVideos,
        ),
        widthDp = 1280,
        heightDp = 720,
    )

    renderSnapshot(
        file = File(outDir, "mode_u_music_videos.png"),
        state = AuraDesktopState(
            isTvMode = true,
            activeRail = RailSection.MUSIC_VIDEOS,
            activeContextId = "home_trending",
            currentTrackId = "t1",
            isPlaying = true,
            progress = 0.62f,
            musicVideos = sampleMusicVideos,
        ),
        widthDp = 1280,
        heightDp = 720,
    )

    renderSnapshot(
        file = File(outDir, "mode_v_tv_1280x720_settings.png"),
        state = AuraDesktopState(
            isTvMode = true,
            activeRail = RailSection.AUDIO,
            activeContextId = "server_device",
            currentTrackId = "t1",
            isPlaying = true,
            progress = 0.62f,
            musicVideos = sampleMusicVideos,
        ),
        widthDp = 1280,
        heightDp = 720,
    )

    println("Snapshots written to: ${outDir.absolutePath}")
    exitProcess(0)
}

private fun renderSnapshot(
    file: File,
    state: AuraDesktopState,
    lyricsFetcher: LyricsFetcher = no.aura.amp.desktop.core.NoOpLyricsFetcher,
    equalizerState: EqualizerState = EqualizerState(),
    initialReleaseAlerts: List<ArtistReleaseAlert> = emptyList(),
    initialBrowseNewReleases: List<AlbumItem> = emptyList(),
    widthDp: Int = 1440,
    heightDp: Int = 900,
    forceTvRailExpanded: Boolean = false,
) {
    kotlinx.coroutines.runBlocking {
        val scene = ImageComposeScene(
            width = widthDp * 2,
            height = heightDp * 2,
            density = Density(2f),
            coroutineContext = coroutineContext,
        ) {
            AuraAmpApp(
                initialState = state,
                equalizerStore = InMemoryEqualizerStore(equalizerState),
                lyricsFetcher = lyricsFetcher,
                initialReleaseAlerts = initialReleaseAlerts,
                initialBrowseNewReleases = initialBrowseNewReleases,
                forceTvRailExpanded = forceTvRailExpanded,
            )
        }
        try {
            scene.render(nanoTime = 0L)
            scene.render(nanoTime = 120_000_000L)
            val image = scene.render(nanoTime = 240_000_000L)
            val encoded = image.encodeToData(EncodedImageFormat.PNG)
                ?: error("Failed to encode PNG for ${file.name}")
            file.writeBytes(encoded.bytes)
        } finally {
            scene.close()
        }
    }
}
