package no.aura.launcher

import no.aura.os.v2.ultramax.Quality
import no.aura.os.v2.ultramax.UltraStream
import kotlin.test.Test
import kotlin.test.assertEquals

class VideoControlsTest {
    @Test
    fun sourceLabelsExcludeResolvedUrls() {
        assertEquals("2. 1080p · AuraCore", videoSourceLabel(1, "1080p", "AuraCore", "https://example.invalid/stream?key=secret"))
        assertEquals("1. Kilde", videoSourceLabel(0, "", "", ""))
    }

    @Test
    fun displayFallbackUsesFormatTagsInsteadOfSubstrings() {
        fun source(name: String) = UltraStream("Test", name, Quality.P2160, "https://example.invalid/video")
        val dolbyVision = source("Title.2160p.DV.WEB-DL")
        val standard = source("Adventure.2160p.WEB-DL")
        val hybrid = source("Title.2160p.Dolby.Vision.HDR10+")
        val sources = listOf(dolbyVision, standard, hybrid)

        assertEquals(listOf(standard, hybrid, dolbyVision), sortStreamsForDisplay(sources, false))
        assertEquals(sources, sortStreamsForDisplay(sources, true))
    }
    @Test
    fun googleTvStreamerLeavesLetterboxUnpaintedUnlessExplicitlyDisabled() {
        assertEquals(true, defaultTrueBlackBars("kirkwood"))
        assertEquals(true, defaultTrueBlackBars("KIRKWOOD"))
        assertEquals(false, defaultTrueBlackBars("sabrina"))
    }

}
