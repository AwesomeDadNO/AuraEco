package no.aura.box

import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import no.aura.os.v2.tmdb.Json
import no.aura.os.v2.tmdb.list
import no.aura.os.v2.tmdb.obj
import no.aura.os.v2.tmdb.str
import kotlin.time.Instant

private const val SportApiBase = "https://sportapi.ai/api"
internal const val SportApiKeyName = "sportapi"

internal val preferredSportApiLeagues = listOf(
    FootballFavourite(24, "Premier League", null),
    FootballFavourite(1, "La Liga", null),
    FootballFavourite(2, "Bundesliga", null),
    FootballFavourite(3, "Serie A", null),
    FootballFavourite(9, "Ligue 1", null),
    FootballFavourite(18, "UEFA Champions League", null),
    FootballFavourite(22, "UEFA Europa League", null),
    FootballFavourite(23, "UEFA Conference League", null),
    FootballFavourite(14022, "FIFA World Cup", null),
    FootballFavourite(11, "Eliteserien", null),
)
private val preferredRanks = preferredSportApiLeagues.mapIndexed { i, league -> league.id to i }.toMap()
internal fun sportApiLeagueRank(id: Long) = preferredRanks[id] ?: Int.MAX_VALUE

internal data class FootballEvent(val kind: String, val teamSide: String, val player: String, val minute: String, val info: String?)
private fun Map<String, Any?>.number(key: String) = (this[key] as? Number)?.toLong() ?: str(key)?.toLongOrNull()

internal fun sportTeamLogo(value: String?): String? {
    val logo = value?.trim()?.takeIf(String::isNotEmpty) ?: return null
    if (logo.startsWith("https://")) return logo
    val espn = Regex("espn-([0-9]+)\\.png").matchEntire(logo)?.groupValues?.get(1) ?: return null
    return "https://a.espncdn.com/i/teamlogos/soccer/500/$espn.png"
}

internal fun parseSportApiMatch(row: Map<String, Any?>, zone: TimeZone = TimeZone.currentSystemDefault()): FootballMatch? {
    val id = row.number("id")?.takeIf { it > 0 } ?: return null
    val leagueId = row.number("league_id")?.takeIf { it > 0 } ?: return null
    val home = row.str("home_team")?.takeIf(String::isNotBlank) ?: return null
    val away = row.str("away_team")?.takeIf(String::isNotBlank) ?: return null
    val kickoff = row.str("kickoff_utc")?.let { runCatching { Instant.parse(it) }.getOrNull() }
    val local = kickoff?.toLocalDateTime(zone)
    val start = local?.let { "${it.hour.toString().padStart(2, '0')}:${it.minute.toString().padStart(2, '0')}" }
    val raw = row.str("status").orEmpty().uppercase()
    val minute = row.str("minute") ?: row.number("minute")?.toString()
    val live = raw in setOf("LIVE", "HT")
    val finished = raw in setOf("FT", "AET", "PENS")
    val upcoming = raw == "SCHEDULED"
    val status = when (raw) {
        "LIVE" -> if (minute.equals("HT", true)) t("Half-time") else minute?.trim()?.takeIf(String::isNotEmpty)
            ?.let { if (it.last().isDigit()) "$it′" else it } ?: t("Live")
        "HT" -> t("Half-time")
        "FT" -> t("Full time")
        "AET" -> t("After extra time")
        "PENS" -> t("After penalties")
        "POSTPONED" -> t("Postponed")
        "CANCELLED" -> t("Cancelled")
        "SUSPENDED" -> t("Suspended")
        "SCHEDULED" -> start ?: t("Scheduled")
        else -> row.str("status") ?: t("Status unknown")
    }
    val h = row.number("home_score")?.takeIf { it >= 0 }
    val a = row.number("away_score")?.takeIf { it >= 0 }
    val hPen = row.number("penalty_home")?.takeIf { it >= 0 }
    val aPen = row.number("penalty_away")?.takeIf { it >= 0 }
    val score = if ((live || finished) && h != null && a != null) {
        if (raw == "PENS" && hPen != null && aPen != null) "$h – $a ($hPen–$aPen)" else "$h – $a"
    } else "–"
    return FootballMatch(
        id = id, league = row.str("league_name").orEmpty(), home = home, away = away,
        score = score, status = status, live = live, finished = finished,
        kickoff = start, minute = minute, halfTime = raw == "HT" || minute.equals("HT", true),
        homeLogo = sportTeamLogo(row.str("home_logo")), awayLogo = sportTeamLogo(row.str("away_logo")),
        homeCode = row.str("home_short")?.takeIf(String::isNotBlank) ?: home.take(3).uppercase(),
        awayCode = row.str("away_short")?.takeIf(String::isNotBlank) ?: away.take(3).uppercase(),
        startsAtEpochSeconds = kickoff?.epochSeconds ?: 0, day = local?.date?.toString() ?: row.str("date").orEmpty(),
        leagueId = leagueId, homeId = row.number("home_id") ?: 0, awayId = row.number("away_id") ?: 0,
        source = FootballSource.SportApi, upcoming = upcoming,
    )
}

internal fun parseSportApiEvents(rows: List<*>): List<FootballEvent> = rows.mapNotNull { item ->
    val row = item.obj() ?: return@mapNotNull null
    val kind = row.str("event_type")?.takeIf(String::isNotBlank) ?: return@mapNotNull null
    FootballEvent(kind, row.str("team_side").orEmpty(), row.str("player_name").orEmpty(),
        row.str("minute") ?: row.number("minute")?.toString().orEmpty(), row.str("extra_info"))
}.sortedWith(compareBy<FootballEvent> {
    it.minute.takeWhile(Char::isDigit).toIntOrNull() ?: Int.MAX_VALUE
}.thenBy {
    it.minute.substringAfter('+', "").takeWhile(Char::isDigit).toIntOrNull() ?: 0
})

internal fun parseSportApiTeams(root: Map<String, Any?>?): List<FootballFavourite>? {
    val rows = ((root?.get("data").obj() ?: root)?.get("teams") as? List<*>) ?: return null
    return rows.mapNotNull { entry ->
        val team = entry.obj() ?: return@mapNotNull null
        val id = team.number("id")?.takeIf { it > 0 } ?: return@mapNotNull null
        val name = team.str("name")?.takeIf(String::isNotBlank) ?: return@mapNotNull null
        val logo = sportTeamLogo(team.str("logo_file"))
        FootballFavourite(id, name, logo)
    }
}

internal class SportApiClient(private val key: String?) {
    private suspend fun response(path: String): Map<String, Any?>? {
        val base = if (key == null) AuraKeys.AURA_SPORTS_URL else SportApiBase
        val headers = if (key == null) emptyMap() else mapOf("X-Api-Key" to key)
        return Net.text("$base/$path", headers)
            ?.let { Json.parse(it).obj() }?.takeIf { it["success"] == true }
    }

    private suspend fun data(path: String): List<*>? = response(path)?.get("data") as? List<*>

    suspend fun teamLogo(teamId: Long): String? =
        sportTeamLogo(response("teams/$teamId")?.get("team").obj()?.str("logo_file"))

    suspend fun teams(leagueId: Long): List<FootballFavourite>? = parseSportApiTeams(response("leagues/$leagueId"))

    suspend fun fixtures(day: String): List<FootballMatch>? =
        data("fixtures/date/$day")?.mapNotNull { it.obj()?.let { row -> parseSportApiMatch(row) } }

    suspend fun events(fixtureId: Long): List<FootballEvent>? =
        data("fixtures/$fixtureId/events")?.let(::parseSportApiEvents)

    suspend fun leagues(): List<FootballFavourite>? = data("leagues")?.flatMap { country ->
        country.obj()?.get("leagues").list().mapNotNull { entry ->
            val league = entry.obj() ?: return@mapNotNull null
            val id = league.number("id")?.takeIf { it > 0 } ?: return@mapNotNull null
            val name = league.str("name")?.takeIf(String::isNotBlank) ?: return@mapNotNull null
            if (league["has_fixtures"] == false) null else FootballFavourite(id, name, null)
        }
    }?.distinctBy { it.id }?.sortedWith(compareBy<FootballFavourite> { sportApiLeagueRank(it.id) }.thenBy { it.name.lowercase() })
}
