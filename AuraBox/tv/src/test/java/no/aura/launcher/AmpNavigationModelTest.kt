package no.aura.launcher

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class AmpNavigationModelTest {
    @Test
    fun `playing mini player exposes expand queue and screensaver in order`() {
        assertEquals(
            listOf(AmpAction.EXPAND, AmpAction.QUEUE, AmpAction.SCREENSAVER),
            availableMiniActions(hasTrack = true),
        )
    }

    @Test
    fun `idle mini player keeps queue and screensaver available`() {
        assertEquals(
            listOf(AmpAction.QUEUE, AmpAction.SCREENSAVER),
            availableMiniActions(hasTrack = false),
        )
    }

    @Test
    fun `home playlist request opens playlists tab and selected list`() {
        val target = initialAmpTarget("road-trip")

        assertEquals("road-trip", target.playlistId)
        assertEquals("PLAYLISTS", target.tab)
    }

    @Test
    fun `entertainment navigation follows content first order`() {
        assertEquals(
            listOf(Destination.Home, Destination.Popular, Destination.ComingSoon, Destination.Shows,
                Destination.Movies, Destination.List, Destination.Likes, Destination.Anime, Destination.CoreMedia, Destination.MediaServer,
                Destination.Music, Destination.Live, Destination.SmartHome, Destination.Profile, Destination.Settings),
            Destination.entries.toList(),
        )
        assertNotNull(Destination.Popular.icon)
    }

    @Test
    fun `movie and tv destinations own fixed media types`() {
        assertEquals(no.aura.os.v2.tmdb.MediaType.MOVIE, destinationMediaType(Destination.Movies))
        assertEquals(no.aura.os.v2.tmdb.MediaType.TV, destinationMediaType(Destination.Shows))
        assertEquals(null, destinationMediaType(Destination.Popular))
    }
}
