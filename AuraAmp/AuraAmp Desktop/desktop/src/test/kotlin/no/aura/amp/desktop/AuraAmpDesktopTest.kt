package no.aura.amp.desktop

import no.aura.amp.desktop.audio.AudioFormatInfo
import no.aura.amp.desktop.audio.InMemoryEqualizerStore
import no.aura.amp.desktop.audio.PlaybackStatus
import no.aura.amp.desktop.audio.StaticAudioEngine
import no.aura.amp.desktop.core.AudioMetadataReader
import no.aura.amp.desktop.core.AuraCoreTls
import no.aura.amp.desktop.core.AuraStreamProxy
import no.aura.amp.desktop.core.DesktopPlaylistStore
import no.aura.amp.desktop.core.DesktopSpotifyImportGateway
import no.aura.amp.desktop.core.FollowedArtist
import no.aura.amp.desktop.core.InMemoryPlaylistStore
import no.aura.amp.desktop.core.InMemoryTopWidgetStore
import no.aura.amp.desktop.core.InMemoryUserProfileStore
import no.aura.amp.desktop.core.LocalAudioLoader
import no.aura.amp.desktop.core.PreferredAudioQuality
import no.aura.amp.desktop.core.TopWidgetType
import no.aura.amp.desktop.core.UserPlaylist
import no.aura.amp.desktop.core.defaultTopWidgets
import no.aura.amp.desktop.core.parseSyncedLrc
import no.aura.amp.desktop.model.AuraDesktopState
import no.aura.amp.desktop.model.DemoCatalog
import no.aura.amp.desktop.model.RepeatMode
import no.aura.amp.desktop.model.TrackItem
import no.aura.amp.desktop.model.paletteForKey
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AuraAmpDesktopTest {

    @Test
    fun audioEngineQueueNavigationAndControls() {
        val tracks = DemoCatalog.popularTracks
        val engine = StaticAudioEngine()
        engine.setQueue(tracks, startIndex = 0, autoPlay = true)

        assertEquals(tracks[0].id, engine.currentTrack.value?.id)
        assertEquals(PlaybackStatus.PLAYING, engine.status.value)
        assertEquals(tracks[0].durationSec * 1000L, engine.durationMs.value)

        engine.pause()
        assertEquals(PlaybackStatus.PAUSED, engine.status.value)

        engine.seekTo(42_000L)
        assertEquals(42_000L, engine.positionMs.value)

        // Previous when > 3s restarts current track
        engine.previous()
        assertEquals(0L, engine.positionMs.value)
        assertEquals(tracks[0].id, engine.currentTrack.value?.id)

        // Next advances to track 2
        engine.next()
        assertEquals(tracks[1].id, engine.currentTrack.value?.id)

        // Repeat cycles OFF -> ALL -> ONE -> OFF
        engine.setRepeatMode(RepeatMode.OFF)
        engine.cycleRepeatMode()
        assertEquals(RepeatMode.ALL, engine.repeatMode.value)
        engine.cycleRepeatMode()
        assertEquals(RepeatMode.ONE, engine.repeatMode.value)
        engine.cycleRepeatMode()
        assertEquals(RepeatMode.OFF, engine.repeatMode.value)

        // Shuffle toggle
        assertFalse(engine.shuffle.value)
        engine.toggleShuffle()
        assertTrue(engine.shuffle.value)
    }

    @Test
    fun audioFormatInfoFormatsCodecSampleRateAndBitrate() {
        val flac = AudioFormatInfo(codec = "flac", bitDepth = 24, sampleRateHz = 192_000, bitrateKbps = 4608)
        assertEquals("FLAC • 24-bit • 192 kHz • 4608 kbps", flac.displayLabel())

        val mp3 = AudioFormatInfo(codec = "mp3", sampleRateHz = 44_100, bitrateKbps = 320)
        assertEquals("MP3 • 44.1 kHz • 320 kbps", mp3.displayLabel())
    }

    @Test
    fun syncedLrcParsingSortsTimestampsAccurately() {
        val lrc = """
            [00:20.50] Second line
            [00:05.125] First line
            [01:02.00] Third line
        """.trimIndent()
        val lines = parseSyncedLrc(lrc)
        assertEquals(3, lines.size)
        assertEquals(5_125L, lines[0].timeMs)
        assertEquals("First line", lines[0].text)
        assertEquals(20_500L, lines[1].timeMs)
        assertEquals("Second line", lines[1].text)
        assertEquals(62_000L, lines[2].timeMs)
        assertEquals("Third line", lines[2].text)
    }

    @Test
    fun auraCoreTlsPinValidationAndMediaBase() {
        val validSha256Base64 = "A".repeat(43) + "="
        assertTrue(AuraCoreTls.validPin(validSha256Base64))
        assertFalse(AuraCoreTls.validPin("too-short"))
        assertEquals(
            "http://192.168.1.10:8989",
            AuraCoreTls.mediaBase("http://192.168.1.10:8989", "https://192.168.1.10:8990"),
        )
        assertEquals(
            "http://192.168.1.10:8989",
            AuraCoreTls.mediaBase(null, "http://192.168.1.10:8989"),
        )
    }

    @Test
    fun localAudioLoaderParsesSupportedFormats() {
        val flac = LocalAudioLoader.toTrackItem(File("/Music/After Hours/01 - The Weeknd - Blinding Lights.flac"), 1)
        assertEquals("The Weeknd", flac.artist)
        assertEquals("Blinding Lights", flac.title)
        assertEquals("After Hours", flac.album)
        assertEquals("local", flac.origin)
        assertTrue(flac.qualityLabel.startsWith("FLAC"))

        assertTrue(LocalAudioLoader.isAudioFile(File("song.flac")))
        assertTrue(LocalAudioLoader.isAudioFile(File("song.mp3")))
        assertTrue(LocalAudioLoader.isAudioFile(File("song.wav")))
        assertTrue(LocalAudioLoader.isAudioFile(File("song.m4a")))
        assertFalse(LocalAudioLoader.isAudioFile(File("notes.txt")))
    }

    @Test
    fun playlistStoreCreatesAddsRemovesAndDeletes() {
        val store = InMemoryPlaylistStore(emptyList())
        val created = store.createPlaylist("Min Favorittliste", "Hi-Res FLAC")
        assertTrue(created != null)
        assertEquals(1, store.playlists.value.size)

        val track = DemoCatalog.popularTracks.first()
        store.addTrack(created.id, track)
        assertEquals(1, store.playlists.value.first().tracks.size)

        // Duplicate add is ignored
        store.addTrack(created.id, track)
        assertEquals(1, store.playlists.value.first().tracks.size)

        store.removeTrack(created.id, track.id)
        assertEquals(0, store.playlists.value.first().tracks.size)

        store.deletePlaylist(created.id)
        assertEquals(0, store.playlists.value.size)
    }

    @Test
    fun mp3Id3v2MetadataAndEmbeddedArtworkExtraction() {
        val tempFile = Files.createTempFile("aura_id3_test_", ".mp3").toFile()
        try {
            fun frame(id: String, payload: ByteArray): ByteArray {
                val out = ByteArrayOutputStream()
                out.write(id.toByteArray(Charsets.ISO_8859_1))
                val size = payload.size
                out.write(byteArrayOf(((size ushr 24) and 0xFF).toByte(), ((size ushr 16) and 0xFF).toByte(), ((size ushr 8) and 0xFF).toByte(), (size and 0xFF).toByte()))
                out.write(byteArrayOf(0, 0))
                out.write(payload)
                return out.toByteArray()
            }
            fun textPayload(s: String): ByteArray = byteArrayOf(0x03) + s.toByteArray(Charsets.UTF_8)

            // Realistic JPEG SOI + header + body + EOI (> 32 bytes) embedded inside APIC frame
            val fakeJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()) +
                ByteArray(60) { (it and 0x7F).toByte() } +
                byteArrayOf(0xFF.toByte(), 0xD9.toByte())
            val apicPayload = ByteArrayOutputStream().apply {
                write(0x00) // ISO-8859-1 encoding
                write("image/jpeg".toByteArray(Charsets.ISO_8859_1))
                write(0x00)
                write(0x03) // Front cover
                write(0x00) // empty description
                write(fakeJpeg)
            }.toByteArray()

            val frames = ByteArrayOutputStream().apply {
                write(frame("TIT2", textPayload("Midnight City")))
                write(frame("TPE1", textPayload("M83")))
                write(frame("TALB", textPayload("Hurry Up, We're Dreaming")))
                write(frame("APIC", apicPayload))
            }.toByteArray()

            val tagSize = frames.size
            val synchsafe = byteArrayOf(
                ((tagSize ushr 21) and 0x7F).toByte(),
                ((tagSize ushr 14) and 0x7F).toByte(),
                ((tagSize ushr 7) and 0x7F).toByte(),
                (tagSize and 0x7F).toByte(),
            )

            val fullBytes = ByteArrayOutputStream().apply {
                write("ID3".toByteArray(Charsets.ISO_8859_1))
                write(byteArrayOf(0x03, 0x00, 0x00)) // v2.3.0, flags 0
                write(synchsafe)
                write(frames)
                write(ByteArray(256))
            }.toByteArray()
            tempFile.writeBytes(fullBytes)

            val meta = AudioMetadataReader.read(tempFile)
            assertEquals("Midnight City", meta.title)
            assertEquals("M83", meta.artist)
            assertEquals("Hurry Up, We're Dreaming", meta.album)
            val coverUri = meta.coverFileUri
            assertNotNull(coverUri)
            assertTrue(coverUri.startsWith("file:"))
            val cachedArt = File(java.net.URI(coverUri))
            assertTrue(cachedArt.isFile && cachedArt.length() == fakeJpeg.size.toLong())

            val track = LocalAudioLoader.toTrackItem(tempFile, 1)
            assertEquals("Midnight City", track.title)
            assertEquals("M83", track.artist)
            assertEquals("Hurry Up, We're Dreaming", track.album)
            assertEquals(coverUri, track.coverUrl)
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun userProfileStoreSwitchesProfilesUpdatesQualityAndFollowsArtists() {
        val store = InMemoryUserProfileStore()
        assertEquals("main", store.activeProfile.value.id)

        val created = store.createProfile("Kino", avatarIndex = 17)
        assertNotNull(created)
        assertEquals("Kino", store.activeProfile.value.name)
        assertEquals(17, store.activeProfile.value.avatarIndex)

        store.updateActiveProfile(preferredQuality = PreferredAudioQuality.HIGH, screensaverIdleMinutes = 5)
        assertEquals(PreferredAudioQuality.HIGH, store.activeProfile.value.preferredQuality)
        assertEquals(5, store.activeProfile.value.screensaverIdleMinutes)

        store.switchProfile("main")
        assertEquals("main", store.activeProfile.value.id)
        assertEquals(PreferredAudioQuality.LOSSLESS, store.activeProfile.value.preferredQuality)

        val followed = store.toggleFollowArtist(FollowedArtist("Sigrid", "https://example.com/sigrid.jpg", "12345"))
        assertTrue(followed)
        assertTrue(store.isFollowing("Sigrid"))
        val unfollowed = store.toggleFollowArtist(FollowedArtist("Sigrid"))
        assertFalse(unfollowed)
        assertFalse(store.isFollowing("Sigrid"))
    }

    @Test
    fun topWidgetStoreAddsRemovesReordersAndResets() {
        val store = InMemoryTopWidgetStore()
        assertEquals(defaultTopWidgets(), store.widgets.value)
        assertEquals(4, store.widgets.value.size)

        store.addWidget(TopWidgetType.LYRICS)
        assertTrue(TopWidgetType.LYRICS in store.widgets.value)
        assertEquals(5, store.widgets.value.size)

        // Move LYRICS left by 1
        val beforeIdx = store.widgets.value.indexOf(TopWidgetType.LYRICS)
        store.moveWidget(TopWidgetType.LYRICS, -1)
        assertEquals(beforeIdx - 1, store.widgets.value.indexOf(TopWidgetType.LYRICS))

        // Remove AUDIO_OUTPUT
        store.removeWidget(TopWidgetType.AUDIO_OUTPUT)
        assertFalse(TopWidgetType.AUDIO_OUTPUT in store.widgets.value)

        // Reset restores defaults
        store.resetDefaults()
        assertEquals(defaultTopWidgets(), store.widgets.value)
    }

    @Test
    fun equalizerStorePresetsAndCustomNamedPresets() {
        val store = InMemoryEqualizerStore()
        assertFalse(store.state.value.enabled)
        assertEquals("eq_flat", store.state.value.activePresetId)

        // Select built-in preset
        store.selectPreset("eq_bass")
        assertTrue(store.state.value.enabled)
        assertEquals("eq_bass", store.state.value.activePresetId)
        assertEquals(6.0f, store.state.value.bands[0])

        // Tweak band + preamp and save custom named preset
        store.setPreamp(2.5f)
        store.setBand(4, 4.5f)
        assertEquals("custom_unsaved", store.state.value.activePresetId)
        val saved = store.saveCustomPreset("Min Stue-HiFi")
        assertNotNull(saved)
        assertEquals("Min Stue-HiFi", saved.name)
        assertEquals(saved.id, store.state.value.activePresetId)
        assertTrue(store.state.value.customPresets.any { it.id == saved.id })

        // Switch away and back to custom preset
        store.resetFlat()
        assertEquals(0f, store.state.value.bands[4])
        store.selectPreset(saved.id)
        assertEquals(4.5f, store.state.value.bands[4])
        assertEquals(2.5f, store.state.value.preampDb)

        // Delete custom preset
        store.deleteCustomPreset(saved.id)
        assertTrue(store.state.value.customPresets.none { it.id == saved.id })
    }

    @Test
    fun deezerBlowfishKeyAndStripeRoundTrip() {
        val songId = "3135556"
        val key = AuraStreamProxy.deriveDeezerBlowfishKey(songId)
        assertEquals(16, key.size)

        val plaintext = ByteArray(2048) { idx -> ((idx * 37 + 13) and 0xFF).toByte() }
        val iv = byteArrayOf(0, 1, 2, 3, 4, 5, 6, 7)
        val cipher = Cipher.getInstance("Blowfish/CBC/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "Blowfish"), IvParameterSpec(iv))
        val encrypted = cipher.doFinal(plaintext)

        val decrypted = AuraStreamProxy.decryptDeezerStripe(encrypted, encrypted.size, key)
        assertContentEquals(plaintext, decrypted)
    }

    @Test
    fun spotifyPlaylistIdExtraction() {
        assertEquals(
            "37i9dQZF1DXcBWIGoYBM5M",
            DesktopSpotifyImportGateway.extractPlaylistId("https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M?si=abc123"),
        )
        assertEquals(
            "37i9dQZF1DXcBWIGoYBM5M",
            DesktopSpotifyImportGateway.extractPlaylistId("https://open.spotify.com/intl-no/playlist/37i9dQZF1DXcBWIGoYBM5M"),
        )
        assertEquals(
            "37i9dQZF1DXcBWIGoYBM5M",
            DesktopSpotifyImportGateway.extractPlaylistId("spotify:playlist:37i9dQZF1DXcBWIGoYBM5M"),
        )
        assertEquals(
            "37i9dQZF1DXcBWIGoYBM5M",
            DesktopSpotifyImportGateway.extractPlaylistId("37i9dQZF1DXcBWIGoYBM5M"),
        )
        assertNull(DesktopSpotifyImportGateway.extractPlaylistId("not-a-playlist"))
    }

    @Test
    fun currentTrackResolvesFromActiveQueueAndOverrideWithoutFallingBackToDemo() {
        val customPlaylistTrack = TrackItem(
            id = "amc:custom_999",
            number = 1,
            title = "Midnight Horizon",
            artist = "State Line Souls",
            album = "Highway Sessions",
            durationSec = 242,
            artwork = paletteForKey("State Line Souls|Highway Sessions"),
            coverUrl = "https://example.com/sls.jpg",
            origin = "amc",
        )
        val state = AuraDesktopState(
            currentTrackId = customPlaylistTrack.id,
            activeQueueTracks = listOf(customPlaylistTrack),
            activeTrackOverride = customPlaylistTrack,
        )
        assertEquals("amc:custom_999", state.currentTrack.id)
        assertEquals("Midnight Horizon", state.currentTrack.title)
        assertEquals("State Line Souls", state.currentTrack.artist)
        assertEquals("https://example.com/sls.jpg", state.currentTrack.coverUrl)

        // Also works via activeQueueTracks even without activeTrackOverride
        val stateFromQueue = AuraDesktopState(
            currentTrackId = customPlaylistTrack.id,
            activeQueueTracks = listOf(customPlaylistTrack),
        )
        assertEquals("Midnight Horizon", stateFromQueue.currentTrack.title)
    }

    @Test
    fun auraStreamProxyDeduplicatesAuthenticatedRoutes() {
        val u1 = AuraStreamProxy.proxyAuraCoreStream("https://192.168.1.10:8990/api/library/cover/42?size=512", "tok123")
        val u2 = AuraStreamProxy.proxyAuraCoreStream("https://192.168.1.10:8990/api/library/cover/42?size=512", "tok123")
        assertTrue(u1.startsWith("http://127.0.0.1:"))
        assertEquals(u1, u2)
        assertTrue(AuraStreamProxy.isActiveProxyUrl(u1))
        assertFalse(AuraStreamProxy.isActiveProxyUrl("http://127.0.0.1:19999/stream/stale_dead_token"))
    }

    @Test
    fun desktopPlaylistStoreStripsStaleProxyUrlsAndPreservesLocalPathsOnMerge() {
        val tempJson = Files.createTempFile("aura_pl_test_", ".json").toFile()
        val tempAudio = Files.createTempFile("aura_local_song_", ".flac").toFile()
        try {
            tempAudio.writeBytes(byteArrayOf(0x66, 0x4C, 0x61, 0x43)) // "fLaC"
            tempJson.delete() // start fresh

            val store1 = DesktopPlaylistStore(tempJson)
            val pl = store1.createPlaylist("Min Miks", "Test")!!
            val localTrack = TrackItem(
                id = "local_1",
                number = 1,
                title = "Egen Innspilling",
                artist = "Min Artist",
                album = "Demo",
                durationSec = 200,
                artwork = paletteForKey("local_1"),
                localPath = tempAudio.absolutePath,
                origin = "local",
            )
            val staleAmcTrack = TrackItem(
                id = "amc:42",
                number = 2,
                title = "Server Låt",
                artist = "Aura Artist",
                album = "FLAC Album",
                durationSec = 210,
                artwork = paletteForKey("amc:42"),
                streamUrl = "http://127.0.0.1:19999/stream/dead_token_from_prev_run",
                origin = "amc",
                sourceRef = "42",
            )
            store1.addTrack(pl.id, localTrack)
            store1.addTrack(pl.id, staleAmcTrack)

            // Reload from disk simulating app restart: stale 127.0.0.1 streamUrl must be cleared so it re-resolves!
            val store2 = DesktopPlaylistStore(tempJson)
            val reloaded = store2.playlists.value.first { it.id == pl.id }
            val reloadedAmc = reloaded.tracks.first { it.id == "amc:42" }
            assertEquals("", reloadedAmc.streamUrl)
            val reloadedLocal = reloaded.tracks.first { it.id == "local_1" }
            assertEquals(tempAudio.absolutePath, reloadedLocal.localPath)

            // Remote AuraSync merge (which has no Mac localPath) must preserve localPath for local files!
            store2.mergeRemote(
                listOf(
                    UserPlaylist(
                        id = pl.id,
                        name = "Min Miks",
                        tracks = listOf(localTrack.copy(localPath = "", origin = "catalog")),
                    )
                )
            )
            val afterMerge = store2.playlists.value.first { it.id == pl.id }
            assertEquals(tempAudio.absolutePath, afterMerge.tracks.first().localPath)
            assertEquals("local", afterMerge.tracks.first().origin)
        } finally {
            tempJson.delete()
            tempAudio.delete()
        }
    }
}
