package no.aura.amp.desktop

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import no.aura.amp.desktop.core.LyricsFetcher
import no.aura.amp.desktop.core.LyricsResult
import no.aura.amp.desktop.core.parseSyncedLrc
import no.aura.amp.desktop.model.AuraDesktopState
import no.aura.amp.desktop.model.RailSection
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
        file = File(outDir, "mode_a_artist_showcase.png"),
        state = AuraDesktopState(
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

    println("Snapshots written to: ${outDir.absolutePath}")
    exitProcess(0)
}

private fun renderSnapshot(
    file: File,
    state: AuraDesktopState,
    lyricsFetcher: LyricsFetcher = no.aura.amp.desktop.core.NoOpLyricsFetcher,
) {
    val scene = ImageComposeScene(
        width = 1440 * 2,
        height = 900 * 2,
        density = Density(2f),
    ) {
        AuraAmpApp(
            initialState = state,
            lyricsFetcher = lyricsFetcher,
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
