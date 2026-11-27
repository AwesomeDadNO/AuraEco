package no.aura.launcher

import no.aura.os.v2.tmdb.MediaType
import no.aura.os.v2.tmdb.TitleRef
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class HomeContentTest {
    private fun item(index: Int, updated: Long = index.toLong()) = ResumeItem(
        id = "row-$index",
        title = "Title $index",
        artwork = null,
        source = "AuraOS",
        updatedAt = updated,
        ref = TitleRef(MediaType.MOVIE, index + 1),
    )

    @Test
    fun `continue history keeps the 50 most recently watched titles`() {
        val rows = (1..55).map { n -> ResumeItem("id-$n", "Title $n", null, "AuraBox", n.toLong()) }
        val result = selectHomeContinue(rows, emptySet())
        assertEquals(50, result.size)
        assertEquals("id-55", result.first().id)
        assertEquals("id-6", result.last().id)
    }

    @Test
    fun `sidebar keeps the fifteen newest unique unwatched items`() {
        val newestDuplicate = item(4, updated = 100)
        val rows = (0..16).map(::item) + newestDuplicate
        val watched = setOf(item(16).episodeKey!!)

        val result = selectHomeContinue(rows, watched, limit = ContinueSidebarLimit)

        assertEquals(15, result.size)
        assertEquals("row-4", result.first().id)
        assertEquals(1, result.count { it.id == "row-4" })
        assertEquals(false, result.any { it.id == "row-16" })
    }

    @Test
    fun `home returns every available item when fewer than the limit remain`() {
        val result = selectHomeContinue(listOf(item(1), item(2)), emptySet())

        assertEquals(listOf("row-2", "row-1"), result.map { it.id })
    }

    @Test
    fun `google tv and auraos copies of the same title collapse to newest`() {
        val aura = ResumeItem("movie:42", "The Rings of Power", null, "AuraOS", 10,
            ref = TitleRef(MediaType.TV, 42), season = 1, episode = 2)
        val google = ResumeItem("android:prime:777", "  The Rings of Power  ", null, "Google TV", 20,
            season = 1, episode = 2)

        val result = selectHomeContinue(listOf(aura, google), emptySet())

        assertEquals(listOf("android:prime:777"), result.map { it.id })
    }

    @Test
    fun `sports widget is hidden without configured favourite match`() {
        assertFalse(shouldShowSportsWidget(configured = false, hasMatch = false))
        assertFalse(shouldShowSportsWidget(configured = true, hasMatch = false))
        assertEquals(true, shouldShowSportsWidget(configured = true, hasMatch = true))
    }

    @Test
    fun `continue watching shares its row with sport only when favourite match exists`() {
        assertEquals(HomeShelfColumns(1f, 0f), homeShelfColumns(hasSports = false))
        assertEquals(HomeShelfColumns(.72f, .28f), homeShelfColumns(hasSports = true))
    }

    @Test
    fun `sports home card keeps match status time and installed providers`() {
        val match = FootballMatch(7, "Premier League", "Liverpool", "Manchester United", "–", "17:30",
            live = false, finished = false, homeCode = "LIV", awayCode = "MUN")

        val card = sportsHomeCard(match, listOf("TOD", "TV 2 Play"))

        assertEquals("LIV", card.homeCode)
        assertEquals("MUN", card.awayCode)
        assertEquals("17:30", card.status)
        assertEquals(listOf("TOD", "TV 2 Play"), card.providers)
    }
}
