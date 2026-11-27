package no.aura.launcher

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class FootballFavoritesTest {
    private fun match(
        id: Long,
        leagueId: Long,
        homeId: Long,
        awayId: Long,
        start: Long,
        live: Boolean = false,
        finished: Boolean = false,
    ) = FootballMatch(
        id = id,
        league = "League $leagueId",
        home = "Home $homeId",
        away = "Away $awayId",
        score = "–",
        status = "Planlagt",
        live = live,
        finished = finished,
        leagueId = leagueId,
        homeId = homeId,
        awayId = awayId,
        startsAtEpochSeconds = start,
    )

    @Test
    fun `favorite team outranks a match that only matches favorite league`() {
        val leagueLive = match(1, 100, 1, 2, 500, live = true)
        val teamUpcoming = match(2, 200, 9, 3, 600)

        val selected = selectFavouriteMatch(listOf(leagueLive, teamUpcoming), setOf(9), setOf(100))

        assertEquals(2, selected?.id)
    }

    @Test
    fun `live then nearest upcoming then newest finished is deterministic`() {
        val finished = match(1, 100, 1, 2, 300, finished = true)
        val later = match(2, 100, 3, 4, 900)
        val nearer = match(3, 100, 5, 6, 700)
        val live = match(4, 100, 7, 8, 600, live = true)

        assertEquals(4, selectFavouriteMatch(listOf(finished, later, nearer, live), emptySet(), setOf(100))?.id)
        assertEquals(3, selectFavouriteMatch(listOf(finished, later, nearer), emptySet(), setOf(100))?.id)
        assertEquals(1, selectFavouriteMatch(listOf(finished), emptySet(), setOf(100))?.id)
    }

    @Test
    fun `no favorite match returns null`() {
        assertNull(selectFavouriteMatch(listOf(match(1, 100, 1, 2, 500)), setOf(9), setOf(200)))
    }

    @Test
    fun `equal favorite matches use id as stable final tiebreaker`() {
        val high = match(90, 100, 1, 2, 500)
        val low = match(12, 100, 3, 4, 500)

        assertEquals(12, selectFavouriteMatch(listOf(high, low), emptySet(), setOf(100))?.id)
        assertEquals(12, selectFavouriteMatch(listOf(low, high), emptySet(), setOf(100))?.id)
    }

    @Test
    fun `featured fixtures put the next followed team first and fill to five by kickoff`() {
        val upcoming = (1L..7L).map { id -> match(id, 100, if (id >= 6) 9 else 1, 2, 600 + id) }
        val excluded = listOf(match(8, 100, 9, 2, 599, live = true),
            match(9, 100, 9, 2, 599, finished = true), match(10, 100, 9, 2, 490))
        val fixtures = (upcoming + upcoming.first() + excluded).reversed()

        assertEquals(listOf(6L, 1L, 2L, 3L, 4L), featuredFootballMatches(fixtures, setOf(9), 500).map { it.id })
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), featuredFootballMatches(fixtures, emptySet(), 500).map { it.id })
    }
}
