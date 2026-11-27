package no.aura.launcher

import kotlin.test.Test
import kotlin.test.assertEquals

class WatchlistFilterTest {
    private val keys = linkedSetOf("tmdb:movie:10", "tmdb:tv:20", "broken", "tmdb:movie:30")

    @Test
    fun `all keeps every valid title reference`() {
        assertEquals(linkedSetOf("tmdb:movie:10", "tmdb:tv:20", "tmdb:movie:30"),
            filterWatchlistKeys(keys, WatchlistFilter.ALL))
    }

    @Test
    fun `movie and tv filters use the stored title type`() {
        assertEquals(linkedSetOf("tmdb:movie:10", "tmdb:movie:30"),
            filterWatchlistKeys(keys, WatchlistFilter.MOVIES))
        assertEquals(linkedSetOf("tmdb:tv:20"),
            filterWatchlistKeys(keys, WatchlistFilter.TV))
    }
}
