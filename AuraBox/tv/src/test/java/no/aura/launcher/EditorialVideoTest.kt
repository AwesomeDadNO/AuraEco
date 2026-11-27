package no.aura.launcher

import no.aura.os.v2.tmdb.MediaType
import no.aura.os.v2.tmdb.TitleRef
import no.aura.os.v2.tmdb.TmdbTitle
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EditorialVideoTest {
    private fun title(id: Int, type: MediaType) = TmdbTitle(
        ref = TitleRef(type, id),
        title = "Title $id",
        overview = "",
        posterPath = "/poster$id.jpg",
        backdropPath = "/backdrop$id.jpg",
        date = "2026-01-01",
        voteAverage = 8.0,
        voteCount = 100,
        genreIds = emptyList(),
    )

    @Test
    fun `popular page caps each stream at twenty and removes duplicates`() {
        val repeated = title(1, MediaType.MOVIE)
        val page = popularEditorialPage(
            popularMovies = listOf(repeated, repeated) + (2..25).map { title(it, MediaType.MOVIE) },
            popularTv = (1..25).map { title(100 + it, MediaType.TV) },
            latestMovies = (1..25).map { title(200 + it, MediaType.MOVIE) },
            latestTv = (1..25).map { title(300 + it, MediaType.TV) },
        )

        assertEquals(listOf("popular_movies", "popular_tv", "latest_movies", "latest_tv"), page.shelves.map { it.id })
        assertTrue(page.shelves.all { it.items.size == 20 })
        assertEquals(1, page.shelves.first().items.count { it.ref == repeated.ref })
    }

    @Test
    fun `media page keeps only the requested media type and caps rows at fifteen`() {
        val movies = (1..20).map { title(it, MediaType.MOVIE) }
        val tv = (1..4).map { title(100 + it, MediaType.TV) }

        val page = mediaEditorialPage(
            type = MediaType.MOVIE,
            recommended = movies,
            forYou = tv + movies,
            continueItems = tv + movies,
            todaysPicks = tv + movies,
            serverItems = tv + movies,
            genreShelves = listOf("Comedy" to (tv + movies)),
        )

        assertTrue(page.shelves.flatMap { it.items }.all { it.ref.type == MediaType.MOVIE })
        assertTrue(page.shelves.all { it.items.size <= 15 })
        assertEquals(listOf("for_you", "continue", "todays_picks", "server", "genres", "genre_comedy"), page.shelves.map { it.id })
    }

    @Test
    fun `optional empty shelves are omitted without losing the hero`() {
        val hero = title(7, MediaType.TV)
        val page = mediaEditorialPage(
            type = MediaType.TV,
            recommended = listOf(hero),
            forYou = emptyList(),
            continueItems = emptyList(),
            todaysPicks = emptyList(),
            serverItems = emptyList(),
            genreShelves = listOf("Drama" to emptyList()),
        )

        assertEquals(hero, page.hero)
        assertTrue(page.shelves.isEmpty())
        assertFalse(page.shelves.any { it.id == "server" })
    }
}
