package no.aura.amp.desktop

import no.aura.amp.desktop.audio.AudioFormatInfo
import no.aura.amp.desktop.audio.PlaybackStatus
import no.aura.amp.desktop.audio.StaticAudioEngine
import no.aura.amp.desktop.core.AuraCoreTls
import no.aura.amp.desktop.core.LocalAudioLoader
import no.aura.amp.desktop.core.parseSyncedLrc
import no.aura.amp.desktop.model.DemoCatalog
import no.aura.amp.desktop.model.RepeatMode
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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
}
