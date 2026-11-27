package no.aura.os.v2.tmdb

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class TmdbAiredEpisodeTest {
    @Test
    fun usesLastAiredEpisodeRatherThanTheNextOne() {
        val series = TitleRef(MediaType.TV, 42)
        val response = Json.parse("""
            {
              "id": 42, "name": "Example series",
              "last_episode_to_air": {
                "season_number": 2, "episode_number": 3, "air_date": "2026-11-26", "name": "Released"
              },
              "next_episode_to_air": {
                "season_number": 2, "episode_number": 4, "air_date": "2026-12-03", "name": "Future"
              }
            }
        """.trimIndent())

        val aired = assertNotNull(TmdbParser.details(response, series)?.lastAiredEpisode)
        assertEquals(2, aired.season)
        assertEquals(3, aired.episode.number)
        assertEquals("2026-11-26", aired.episode.airDate)
        assertEquals("Released", aired.episode.name)
    }

    @Test
    fun nullEpisodeLeavesDetailsAvailable() {
        val series = TitleRef(MediaType.TV, 42)
        val response = Json.parse("""{"id":42,"name":"Example series","last_episode_to_air":null}""")
        val details = assertNotNull(TmdbParser.details(response, series))
        assertNull(details.lastAiredEpisode)
    }
}
