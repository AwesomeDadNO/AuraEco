package no.aura.box.ui

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EpisodeCuesTest {
    @Test
    fun nextEpisodeUsesCreditsWhenAvailable() {
        assertFalse(nextEpisodeWindow(24_999L, 100_000L, 40_000L))
        assertTrue(nextEpisodeWindow(25_000L, 100_000L, 40_000L))
        assertTrue(nextEpisodeWindow(54_999L, 100_000L, 40_000L))
        assertFalse(nextEpisodeWindow(55_001L, 100_000L, 40_000L))
    }

    @Test
    fun unknownCreditsUseEndOfEpisode() {
        assertFalse(nextEpisodeWindow(84_999L, 100_000L, null))
        assertTrue(nextEpisodeWindow(85_000L, 100_000L, null))
        assertTrue(nextEpisodeWindow(100_000L, 100_000L, null))
        assertFalse(nextEpisodeWindow(0L, 0L, null))
    }

    @Test
    fun onlyRecognizedChapterNamesCanBeSkipped() {
        assertTrue(EpisodeChapter(0L, 400L, "Previously on Example").isSkipChapter())
        assertTrue(EpisodeChapter(400L, 900L, "Opening Credits").isSkipChapter())
        assertFalse(EpisodeChapter(900L, 1_200L, "Opening the door").isSkipChapter())
    }
}
