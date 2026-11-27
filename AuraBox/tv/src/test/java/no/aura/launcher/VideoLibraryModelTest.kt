package no.aura.launcher

import no.aura.os.v2.tmdb.MediaType
import no.aura.os.v2.tmdb.TitleRef
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class VideoLibraryModelTest {
    private fun item(id: Int, type: MediaType, updated: Long = id.toLong()) = ResumeItem(
        id = "$type-$id", title = "Title $id", artwork = null, source = "AuraOS", updatedAt = updated,
        ref = TitleRef(type, id),
    )

    @Test
    fun `continue rows contain only their page type and newest fifteen`() {
        val source = (1..18).map { item(it, MediaType.MOVIE) } + (1..4).map { item(100 + it, MediaType.TV) }

        val movies = selectMediaContinue(source, MediaType.MOVIE)
        val shows = selectMediaContinue(source, MediaType.TV)

        assertEquals(15, movies.size)
        assertEquals(18, movies.first().ref?.id)
        assertTrue(movies.all { it.ref?.type == MediaType.MOVIE })
        assertTrue(shows.all { it.ref?.type == MediaType.TV })
    }

    @Test
    fun `media page row order is stable with optional server row`() {
        assertEquals(listOf("for_you", "continue", "todays_picks", "server", "genres"), mediaShelfOrder(true))
        assertEquals(listOf("for_you", "continue", "todays_picks", "genres"), mediaShelfOrder(false))
    }
}
