package no.aura.launcher

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import no.aura.os.v2.tmdb.MediaType
import no.aura.os.v2.tmdb.TitleRef
import no.aura.os.v2.tmdb.TmdbTitle

class PageHeroTest {
    private fun title(type: MediaType, id: Int, backdrop: String? = "/b$id.jpg", genres: List<Int> = emptyList(), year: String = "2026") =
        TmdbTitle(TitleRef(type, id), "T$id", "", null, backdrop, "$year-01-01", 7.84, 10, genres)

    private val movies = (1..5).map { title(MediaType.MOVIE, it) }
    private val series = (11..15).map { title(MediaType.TV, it) }

    @Test
    fun `home hero alternates film and serie four times`() {
        val heroes = homeHeroItems(movies, series)
        assertEquals(listOf(MediaType.MOVIE, MediaType.TV, MediaType.MOVIE, MediaType.TV), heroes.map { it.ref.type })
        assertEquals(listOf(1, 11, 2, 12), heroes.map { it.ref.id })
    }

    @Test
    fun `home hero skips titles without a picture and fills in when one kind is missing`() {
        val heroes = homeHeroItems(listOf(title(MediaType.MOVIE, 1, backdrop = null)) + movies.drop(1), emptyList())
        assertEquals(listOf(2, 3, 4, 5), heroes.map { it.ref.id })
        assertTrue(homeHeroItems(emptyList(), emptyList()).isEmpty())
    }

    @Test
    fun `hero rotation wraps both ways`() {
        assertEquals(1, nextHeroIndex(0, 4))
        assertEquals(0, nextHeroIndex(3, 4))
        assertEquals(3, nextHeroIndex(0, 4, -1))
        assertEquals(0, nextHeroIndex(0, 0))
        assertEquals(20_000L, HomeHeroRotateMs)
    }

    @Test
    fun `most viewed interleaves and leaves out the heroes`() {
        val heroes = homeHeroItems(movies, series)
        val list = mostViewed(movies, series, heroes)
        assertEquals(listOf(3, 13, 4, 14, 5, 15), list.map { it.ref.id })
    }

    @Test
    fun `hero meta line shows kind genres year and rating`() {
        val t = title(MediaType.MOVIE, 1, genres = listOf(35, 18, 99))
        assertEquals("Film • Komedie • Drama • 2026 • ★ 7.8", heroMeta(t, mapOf(35 to "Komedie", 18 to "Drama", 99 to "Dokumentar")))
        assertEquals("Serie • 2026 • ★ 7.8", heroMeta(title(MediaType.TV, 2), emptyMap()))
    }

    @Test
    fun `genre wheel puts known genres first then the rest and anime last`() {
        val wheel = genreWheel(mapOf(37 to "Western", 35 to "Komedie", 28 to "Action", 1 to "Annet"), MediaType.MOVIE)
        assertEquals(listOf("Action", "Komedie", "Western", "Annet", "Anime"), wheel.map { it.name })
        assertEquals(AnimeGenre, wheel.last().id)
        assertTrue(genreWheel(emptyMap(), MediaType.TV).isEmpty())
        assertEquals(10759, tvGenreFor(28))
        assertEquals(35, tvGenreFor(35))
    }
}
