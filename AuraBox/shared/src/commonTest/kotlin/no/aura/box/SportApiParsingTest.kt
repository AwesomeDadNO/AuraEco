package no.aura.box

import kotlinx.datetime.TimeZone
import no.aura.os.v2.tmdb.Json
import no.aura.os.v2.tmdb.list
import no.aura.os.v2.tmdb.obj
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SportApiParsingTest {
    @Test
    fun leagueDetailReadsTeamsWithoutFixtures() {
        val response = Json.parse("""{
            "success": true, "id": 24,
            "teams": [{"id": 311, "name": "Arsenal"}, {"id": 0, "name": "Invalid"}]
        }""").obj()
        assertEquals(listOf(FootballFavourite(311, "Arsenal", null)), parseSportApiTeams(response))
    }

    @Test
    fun fixtureUsesLocalKickoffAndKeepsZeroScore() {
        val row = Json.parse("""{
            "id": 49, "home_id": 311, "away_id": 352,
            "home_team": "Arsenal", "away_team": "Leeds United",
            "kickoff_utc": "2026-10-10T23:30:00Z",
            "home_score": 2, "away_score": 0,
            "league_id": 24, "league_name": "Premier League", "status": "FT"
        }""").obj()!!
        val match = parseSportApiMatch(row, TimeZone.of("Europe/Oslo"))!!
        assertEquals("2026-10-11", match.day)
        assertEquals("2 – 0", match.score)
        assertEquals(FootballSource.SportApi, match.source)
        assertTrue(match.finished)
        assertFalse(match.live)
        assertFalse(match.upcoming)
        assertTrue(sportApiLeagueRank(24) < sportApiLeagueRank(11))
    }

    @Test
    fun eventTimelinePreservesGoalScorerAndAddedTimeOrder() {
        val rows = Json.parse("""[
            {"event_type":"yellow_card","team_side":"away","player_name":"Away Player","minute":"46'","extra_info":null},
            {"event_type":"goal","team_side":"home","player_name":"Home Scorer","minute":"45+2'","extra_info":"Goal"},
            {"event_type":"assist","team_side":"home","player_name":"Home Assist","minute":"45+2'","extra_info":null},
            {"event_type":"substitution","team_side":"away","player_name":"Replacement","minute":"80'","extra_info":"For Starter"}
        ]""").list()
        val events = parseSportApiEvents(rows)
        assertEquals(listOf("goal", "assist", "yellow_card", "substitution"), events.map { it.kind })
        assertEquals("Home Scorer", events.first().player)
        assertEquals("home", events.first().teamSide)
        assertEquals("45+2'", events.first().minute)
        assertEquals("For Starter", events.last().info)
    }
}
