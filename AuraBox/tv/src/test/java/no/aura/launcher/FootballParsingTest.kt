package no.aura.launcher

import org.json.JSONObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.assertNull

class FootballParsingTest {
    @Test
    fun `sports search exposes missing token separately from api failure and empty results`() {
        assertEquals(FootballSearchState.MISSING_TOKEN, footballSearchState(false, attempted = false, failed = false, count = 0))
        assertEquals(FootballSearchState.ERROR, footballSearchState(true, attempted = true, failed = true, count = 0))
        assertEquals(FootballSearchState.EMPTY, footballSearchState(true, attempted = true, failed = false, count = 0))
        assertEquals(FootballSearchState.RESULTS, footballSearchState(true, attempted = true, failed = false, count = 2))
    }

    @Test
    fun `maps current score to home and away participants`() {
        val row = JSONObject(
            """{
              "id": 42,
              "state_id": 2,
              "starting_at_timestamp": 1795172400,
              "league": {"id": 8, "name": "Premier League"},
              "participants": [
                {"id": 10, "name": "Home FC", "short_code": "HOM", "meta": {"location": "home"}},
                {"id": 20, "name": "Away FC", "short_code": "AWY", "meta": {"location": "away"}}
              ],
              "scores": [
                {"participant_id": 20, "description": "CURRENT", "score": {"goals": 1}},
                {"participant_id": 10, "description": "CURRENT", "score": {"goals": 2}}
              ],
              "periods": [{"ticking": true, "minutes": 67}]
            }"""
        )

        val match = parseSportmonksMatch(row)!!

        assertEquals("Home FC", match.home)
        assertEquals("Away FC", match.away)
        assertEquals("2 – 1", match.score)
        assertEquals("67′", match.status)
        assertTrue(match.live)
        assertEquals(8, match.leagueId)
        assertEquals(10, match.homeId)
        assertEquals(20, match.awayId)
        assertEquals(1795172400, match.startsAtEpochSeconds)
    }

    @Test
    fun `parses league and team search result with optional logo`() {
        assertEquals(
            FootballFavourite(8, "Premier League", "https://cdn.sportmonks.com/images/soccer/leagues/8/8.png"),
            parseFootballFavourite(JSONObject("""{"id":8,"name":"Premier League","image_path":"https://cdn.sportmonks.com/images/soccer/leagues/8/8.png"}""")),
        )
        assertEquals(
            FootballFavourite(53, "Celtic", null),
            parseFootballFavourite(JSONObject("""{"id":53,"name":"Celtic"}""")),
        )
    }

    @Test
    fun `rejects search result without valid id or name`() {
        assertNull(parseFootballFavourite(JSONObject("""{"id":0,"name":"Unknown"}""")))
        assertNull(parseFootballFavourite(JSONObject("""{"id":8,"name":""}""")))
    }

    @Test
    fun `pagination returns next page only while sportmonks has more`() {
        assertEquals(2, nextSportmonksPage(JSONObject("""{"pagination":{"current_page":1,"has_more":true}}""")))
        assertEquals(7, nextSportmonksPage(JSONObject("""{"pagination":{"current_page":3,"next_page":7,"has_more":true}}""")))
        assertNull(nextSportmonksPage(JSONObject("""{"pagination":{"current_page":7,"has_more":false}}""")))
    }
}
