package no.aura.box

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.TimeZone
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import kotlinx.datetime.todayIn
import no.aura.os.v2.tmdb.Json
import no.aura.os.v2.tmdb.list
import no.aura.os.v2.tmdb.obj
import no.aura.os.v2.tmdb.str
import kotlin.time.Clock
import kotlin.time.Instant

private const val FootballBase = "https://api.sportmonks.com/v3/football"

internal data class FootballMatch(
    val id: Long, val league: String, val home: String, val away: String,
    val score: String, val status: String, val live: Boolean, val finished: Boolean,
    val homeLogo: String? = null, val awayLogo: String? = null,
    val homeCode: String = home.take(3).uppercase(), val awayCode: String = away.take(3).uppercase(),
    val startsAtEpochSeconds: Long = 0, val day: String = "",
    val leagueId: Long = 0, val homeId: Long = 0, val awayId: Long = 0,
)

internal data class FootballStation(val name: String, val logo: String?, val local: Boolean)
internal data class FootballFavourite(val id: Long, val name: String, val logo: String?)
internal data class FootballSearchResult(val items: List<FootballFavourite>, val failed: Boolean = false)

/** The TV app's rule for the Home sports card: favourite teams first, then favourite leagues; live, then upcoming, then results. */
internal fun selectFavouriteMatch(matches: List<FootballMatch>, teamIds: Set<Long>, leagueIds: Set<Long>): FootballMatch? = matches
    .mapNotNull { match ->
        val teamMatch = match.homeId in teamIds || match.awayId in teamIds
        val leagueMatch = match.leagueId in leagueIds
        if (!teamMatch && !leagueMatch) null else match to if (teamMatch) 0 else 1
    }
    .sortedWith(compareBy<Pair<FootballMatch, Int>> { it.second }
        .thenBy { (match) -> when { match.live -> 0; !match.finished -> 1; else -> 2 } }
        .thenBy { (match) -> if (match.finished) -match.startsAtEpochSeconds else match.startsAtEpochSeconds }
        .thenBy { (match) -> match.id })
    .firstOrNull()?.first

/** Up to five upcoming fixtures. The next fixture involving a followed team leads. */
internal fun featuredFootballMatches(matches: List<FootballMatch>, followed: Set<Long>, now: Long): List<FootballMatch> {
    val upcoming = matches.filter { !it.live && !it.finished && it.startsAtEpochSeconds >= now }
        .distinctBy { it.id }.sortedWith(compareBy<FootballMatch> { it.startsAtEpochSeconds }.thenBy { it.id })
    val first = upcoming.firstOrNull { it.homeId in followed || it.awayId in followed }
    return (listOfNotNull(first) + upcoming.filter { it.id != first?.id }).take(5)
}

internal fun parseFootballFavourite(row: Map<String, Any?>): FootballFavourite? {
    val id = (row["id"] as? Double)?.toLong()?.takeIf { it > 0 } ?: return null
    val name = row.str("name")?.trim() ?: return null
    return FootballFavourite(id, name, row.logo())
}

private fun Map<String, Any?>.long(k: String): Long? = (this[k] as? Double)?.toLong()
private fun Map<String, Any?>.logo() = str("image_path")?.takeIf { it.startsWith("https://cdn.sportmonks.com/") }

/** One Sportmonks v3 fixture (same reading as the TV app's parseSportmonksMatch). */
internal fun parseSportmonksMatch(row: Map<String, Any?>): FootballMatch? {
    val id = row.long("id")?.takeIf { it > 0 } ?: return null
    val teams = row["participants"].list().mapNotNull { it.obj() }
    fun team(side: String) = teams.firstOrNull { it["meta"].obj()?.str("location") == side }
    val home = team("home") ?: return null
    val away = team("away") ?: return null
    val scores = row["scores"].list().mapNotNull { it.obj() }.filter { it.str("description") == "CURRENT" }
    fun score(team: Map<String, Any?>): Int? = scores.firstOrNull { it.long("participant_id") == team.long("id") }
        ?.get("score").obj()?.let { (it["goals"] as? Double)?.toInt() }?.takeIf { it >= 0 }
    val a = score(home)
    val b = score(away)
    val stateId = (row["state_id"] as? Double)?.toInt() ?: 0
    val live = stateId in setOf(2, 3, 4, 6, 7, 9, 10, 20, 21, 22)
    val finished = stateId in setOf(5, 8, 11)
    val startTimestamp = row.long("starting_at_timestamp")?.takeIf { it > 0 }
    val local = startTimestamp?.let { Instant.fromEpochSeconds(it).toLocalDateTime(TimeZone.currentSystemDefault()) }
    val start = local?.let { "${it.hour.toString().padStart(2, '0')}:${it.minute.toString().padStart(2, '0')}" }
    val minute = row["periods"].list().mapNotNull { it.obj() }.lastOrNull { it["ticking"] == true }
        ?.let { (it["minutes"] as? Double)?.toInt() }?.takeIf { it in 1..150 }
    val status = when {
        live -> if (stateId == 3) t("Half-time") else minute?.let { "$it′" } ?: t("Live")
        finished -> t("Full time")
        stateId == 1 -> start ?: t("Scheduled")
        else -> row["state"].obj()?.str("name") ?: start ?: t("Status unknown")
    }
    val league = row["league"].obj()
    return FootballMatch(
        id, league?.str("name").orEmpty(), home.str("name").orEmpty(), away.str("name").orEmpty(),
        if (a != null && b != null) "$a – $b" else "–", status, live, finished, home.logo(), away.logo(),
        home.str("short_code") ?: home.str("name").orEmpty().take(3).uppercase(),
        away.str("short_code") ?: away.str("name").orEmpty().take(3).uppercase(),
        startTimestamp ?: 0, local?.date?.toString().orEmpty(),
        league?.long("id") ?: 0, home.long("id") ?: 0, away.long("id") ?: 0,
    )
}

/**
 * Football from Sportmonks: the schedule from yesterday to a week ahead, plus live
 * scores. The key is the one from local.properties, or one typed in Settings.
 * Favourite teams/leagues, TV region and TV stations work as in the TV app's FootballSettings.
 */
internal class Sports(private val platform: AuraPlatform) {
    var matches by mutableStateOf<List<FootballMatch>?>(null)
        private set
    var failed by mutableStateOf(false)
        private set
    private var scheduledAt = 0L
    private var scheduled = emptyList<FootballMatch>()

    private val token: String?
        get() = platform.store.getSecret("sportmonks")?.takeIf { it.isNotBlank() } ?: AuraKeys.SPORTMONKS_API_KEY.takeIf { it.isNotBlank() }
    val configured get() = token != null
    val usesOwnKey get() = platform.store.getSecret("sportmonks")?.isNotBlank() == true

    var region by mutableStateOf(platform.store.get("football.region") ?: "NO")
        private set
    var international by mutableStateOf(platform.store.get("football.international") != "false")
        private set
    var favoriteTeams by mutableStateOf(readFavourites("football.teams"))
        private set
    var favoriteLeagues by mutableStateOf(readFavourites("football.leagues"))
        private set
    var displayLeagues by mutableStateOf(readFavourites("football.display_leagues"))
        private set
    var hasDisplayLeagueSelection by mutableStateOf(platform.store.get("football.display_leagues_set") == "true")
        private set
    private val stationCache = mutableMapOf<String, List<FootballStation>>()

    // Stored as one "id<TAB>name<TAB>logo" line per favourite.
    private fun readFavourites(key: String) = platform.store.get(key).orEmpty().lines().mapNotNull { line ->
        val p = line.split('\t'); val id = p.getOrNull(0)?.toLongOrNull() ?: return@mapNotNull null
        FootballFavourite(id, p.getOrNull(1).orEmpty(), p.getOrNull(2)?.takeIf { it.startsWith("https://cdn.sportmonks.com/") })
    }
    private fun saveFavourites(key: String, values: List<FootballFavourite>) =
        platform.store.put(key, values.joinToString("\n") { "${it.id}\t${it.name.replace('\t', ' ').replace('\n', ' ')}\t${it.logo.orEmpty()}" })

    fun toggleTeam(value: FootballFavourite) {
        favoriteTeams = if (favoriteTeams.any { it.id == value.id }) favoriteTeams.filterNot { it.id == value.id } else favoriteTeams + value
        saveFavourites("football.teams", favoriteTeams)
    }
    fun toggleLeague(value: FootballFavourite) {
        favoriteLeagues = if (favoriteLeagues.any { it.id == value.id }) favoriteLeagues.filterNot { it.id == value.id } else favoriteLeagues + value
        saveFavourites("football.leagues", favoriteLeagues)
    }
    fun toggleDisplayLeague(value: FootballFavourite) {
        displayLeagues = if (displayLeagues.any { it.id == value.id }) displayLeagues.filterNot { it.id == value.id } else displayLeagues + value
        hasDisplayLeagueSelection = true
        saveFavourites("football.display_leagues", displayLeagues)
        platform.store.put("football.display_leagues_set", "true")
    }
    fun showAllLeagues() {
        displayLeagues = emptyList(); hasDisplayLeagueSelection = false
        saveFavourites("football.display_leagues", emptyList())
        platform.store.put("football.display_leagues_set", "false")
    }
    fun toggleInternational() { international = !international; platform.store.put("football.international", international.toString()) }
    fun region(code: String) { region = code; platform.store.put("football.region", code) }

    val favouriteMatch: FootballMatch?
        get() = selectFavouriteMatch(matches.orEmpty(), favoriteTeams.mapTo(HashSet()) { it.id }, favoriteLeagues.mapTo(HashSet()) { it.id })

    suspend fun searchTeams(query: String) = search("teams", query)
    suspend fun searchLeagues(query: String) = search("leagues", query)
    private suspend fun search(kind: String, query: String): FootballSearchResult {
        val clean = query.trim().takeIf { it.length >= 2 } ?: return FootballSearchResult(emptyList())
        val token = token ?: return FootballSearchResult(emptyList(), failed = true)
        val root = Net.text("$FootballBase/$kind/search/${Net.encode(clean)}?per_page=20", mapOf("Authorization" to token))
            ?.let { Json.parse(it).obj() } ?: return FootballSearchResult(emptyList(), failed = true)
        // Sportmonks answers 200 without "data" when nothing matches (also outside the subscription): no error.
        val rows = root["data"] as? List<*> ?: return FootballSearchResult(emptyList(), failed = root["message"] == null)
        return FootballSearchResult(rows.mapNotNull { it.obj()?.let(::parseFootballFavourite) }.distinctBy { it.id })
    }

    /** TV stations showing a match: the chosen region first, international ones if switched on (TV app's stations()). */
    suspend fun stations(id: Long): List<FootballStation>? {
        val key = "$id:$region:$international"
        stationCache[key]?.let { return it }
        val token = token ?: return null
        val rows = rows("$FootballBase/tv-stations/fixtures/$id?include=countries&per_page=50", token) ?: return null
        val names = mapOf("NO" to "Norway", "SE" to "Sweden", "DK" to "Denmark", "GB" to "United Kingdom")
        return rows.mapNotNull { station ->
            val name = station.str("name") ?: return@mapNotNull null
            val local = station["countries"].list().mapNotNull { it.obj() }.any { c ->
                c.str("iso2").equals(region, true) || c.str("iso_2").equals(region, true) || c.str("name").equals(names[region], true)
            }
            FootballStation(name, station.logo(), local).takeIf { local || international }
        }.sortedByDescending { it.local }.distinctBy { it.name.lowercase() }.also { stationCache[key] = it }
    }

    fun saveKey(value: String): Boolean {
        val clean = value.trim()
        if (clean.isNotEmpty() && !clean.all { it.isLetterOrDigit() || it in "._-" }) return false
        platform.store.putSecret("sportmonks", clean.ifEmpty { null })
        matches = null; scheduled = emptyList(); scheduledAt = 0
        return true
    }

    private suspend fun rows(url: String, token: String): List<Map<String, Any?>>? {
        val out = mutableListOf<Map<String, Any?>>()
        var page = 1
        repeat(10) {
            val sep = if ('?' in url) '&' else '?'
            val root = Net.text("$url${sep}page=$page", mapOf("Authorization" to token))?.let { Json.parse(it).obj() }
                ?: return out.takeIf { it.isNotEmpty() }
            out += root["data"].list().mapNotNull { it.obj() }
            val pagination = root["pagination"].obj() ?: return out
            if (pagination["has_more"] != true) return out
            page++
        }
        return out
    }

    suspend fun refresh() {
        val token = token ?: return
        val include = "participants;scores;league;state;periods"
        val now = Clock.System.now().toEpochMilliseconds()
        if (now - scheduledAt >= 300_000) {
            val today = Clock.System.todayIn(TimeZone.currentSystemDefault())
            val from = today.minus(1, DateTimeUnit.DAY)
            val to = today.plus(7, DateTimeUnit.DAY)
            val fixtures = rows("$FootballBase/fixtures/between/$from/$to?include=$include&per_page=50", token)
            if (fixtures != null) { scheduled = fixtures.mapNotNull(::parseSportmonksMatch); scheduledAt = now }
        }
        val live = Net.text("$FootballBase/livescores/inplay?include=$include", mapOf("Authorization" to token))
            ?.let { Json.parse(it).obj()?.get("data").list().mapNotNull { r -> r.obj()?.let(::parseSportmonksMatch) } }
        failed = live == null && scheduled.isEmpty()
        matches = ((live.orEmpty()) + scheduled).distinctBy { it.id }.sortedWith(
            compareBy<FootballMatch> { when { it.live -> 0; !it.finished -> 1; else -> 2 } }
                .thenBy { if (it.finished) -it.startsAtEpochSeconds else it.startsAtEpochSeconds })
    }
}
