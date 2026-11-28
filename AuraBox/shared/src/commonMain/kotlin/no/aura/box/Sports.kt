package no.aura.box

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.TimeZone
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock
import kotlin.time.Instant


internal enum class FootballSource { SportApi, Euro }

internal data class FootballMatch(
    val id: Long, val league: String, val home: String, val away: String,
    val score: String, val status: String, val live: Boolean, val finished: Boolean,
    val homeLogo: String? = null, val awayLogo: String? = null,
    val homeCode: String = home.take(3).uppercase(), val awayCode: String = away.take(3).uppercase(),
    val startsAtEpochSeconds: Long = 0, val day: String = "",
    val leagueId: Long = 0, val homeId: Long = 0, val awayId: Long = 0,
    val kickoff: String? = null, val minute: String? = null, val halfTime: Boolean = false,
    val source: FootballSource = FootballSource.SportApi, val upcoming: Boolean = !live && !finished,
)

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
    val upcoming = matches.filter { it.upcoming && it.startsAtEpochSeconds >= now }
        .distinctBy { it.id }.sortedWith(compareBy<FootballMatch> { it.startsAtEpochSeconds }.thenBy { it.id })
    val first = upcoming.firstOrNull { it.homeId in followed || it.awayId in followed }
    return (listOfNotNull(first) + upcoming.filter { it.id != first?.id }).take(5)
}

internal class Sports(private val platform: AuraPlatform) {
    var matches by mutableStateOf<List<FootballMatch>?>(null)
        private set
    var failed by mutableStateOf(false)
        private set
    private var sportApiKey by mutableStateOf(platform.store.getSecret(SportApiKeyName)?.takeIf(String::isNotBlank))
    val usesSportApi get() = sportApiKey != null || AuraKeys.AURA_SPORTS_URL.isNotEmpty()
    val euro = EuroFixtures(platform)
    val configured get() = usesSportApi || euro.configured
    var alertsEnabled by mutableStateOf(platform.store.get("football.alerts.enabled") != "false")
        private set
    var followedAlerts by mutableStateOf(platform.store.get("football.alerts.followed") != "false")
        private set
    private var alertMatches by mutableStateOf(readAlertIds("matches"))
    private var alertLeagues by mutableStateOf(readAlertIds("leagues"))
    private fun readAlertIds(kind: String) =
        platform.store.get("football.alerts.$kind").orEmpty().split(',').mapNotNull(String::toLongOrNull).toSet()
    fun setAlerts(enabled: Boolean) {
        alertsEnabled = enabled
        platform.store.put("football.alerts.enabled", enabled.toString())
    }
    fun updateFollowedAlerts(enabled: Boolean) {
        followedAlerts = enabled
        platform.store.put("football.alerts.followed", enabled.toString())
    }
    fun matchAlerts(id: Long) = id in alertMatches
    fun leagueAlerts(id: Long) = id in alertLeagues
    fun toggleMatchAlerts(id: Long) {
        alertMatches = if (matchAlerts(id)) alertMatches - id else alertMatches + id
        platform.store.put("football.alerts.matches", alertMatches.joinToString(","))
    }
    fun toggleLeagueAlerts(id: Long) {
        alertLeagues = if (leagueAlerts(id)) alertLeagues - id else alertLeagues + id
        platform.store.put("football.alerts.leagues", alertLeagues.joinToString(","))
    }
    fun shouldAlert(match: FootballMatch) = matchAlerts(match.id) || leagueAlerts(match.leagueId) ||
        (followedAlerts && favoriteTeams.any { it.id == match.homeId || it.id == match.awayId })

    private val refreshLock = Mutex()
    private data class ScheduleDay(val readAt: Long, val matches: List<FootballMatch>)
    private val sportApiSchedule = mutableMapOf<String, ScheduleDay>()
    private var sportApiFailureUntil = 0L
    var providerLeagues by mutableStateOf<List<FootballFavourite>?>(null)
        private set
    var providerRevision by mutableStateOf(0)
        private set
    private var providerSelection by mutableStateOf(readProviderSelection())
    val selectedSportApiLeagues get() = providerSelection
    var favoriteTeams by mutableStateOf(readFavourites("football.sportapi.teams"))
        private set
    var favoriteLeagues by mutableStateOf(readFavourites("football.sportapi.leagues"))
        private set

    // Stored as one "id<TAB>name<TAB>logo" line per favourite.
    private fun readFavourites(key: String) = platform.store.get(key).orEmpty().lines().mapNotNull { line ->
        val p = line.split('\t'); val id = p.getOrNull(0)?.toLongOrNull() ?: return@mapNotNull null
        FootballFavourite(id, p.getOrNull(1).orEmpty(), p.getOrNull(2)?.takeIf { it.startsWith("https://") })
    }
    private fun saveFavourites(key: String, values: List<FootballFavourite>) =
        platform.store.put(key, values.joinToString("\n") { "${it.id}\t${it.name.replace('\t', ' ').replace('\n', ' ')}\t${it.logo.orEmpty()}" })

    fun toggleTeam(value: FootballFavourite) {
        favoriteTeams = toggled(favoriteTeams, value)
        saveFavourites("football.sportapi.teams", favoriteTeams)
    }
    fun toggleLeague(value: FootballFavourite) {
        favoriteLeagues = toggled(favoriteLeagues, value)
        saveFavourites("football.sportapi.leagues", favoriteLeagues)
    }
    private fun toggled(items: List<FootballFavourite>, value: FootballFavourite) =
        if (items.any { it.id == value.id }) items.filterNot { it.id == value.id } else items + value

    private fun readProviderSelection(): Set<Long> =
        platform.store.get("football.sportapi.leagues.display")?.split(',')?.mapNotNull(String::toLongOrNull)?.toSet()
            ?: defaultProviderSelection()
    fun reloadProfilePreferences() {
        alertsEnabled = platform.store.get("football.alerts.enabled") != "false"
        followedAlerts = platform.store.get("football.alerts.followed") != "false"
        alertMatches = readAlertIds("matches")
        alertLeagues = readAlertIds("leagues")
        providerSelection = readProviderSelection()
        favoriteTeams = readFavourites("football.sportapi.teams")
        favoriteLeagues = readFavourites("football.sportapi.leagues")
        providerRevision++
    }

    private fun defaultProviderSelection() = (preferredSportApiLeagues.map { it.id } + EuroLeagueId).toSet()

    fun toggleSportApiLeague(id: Long) {
        providerSelection = if (id in providerSelection) providerSelection - id else providerSelection + id
        platform.store.put("football.sportapi.leagues.display", providerSelection.joinToString(","))
    }

    fun resetSportApiLeagues() {
        providerSelection = defaultProviderSelection()
        platform.store.put("football.sportapi.leagues.display", providerSelection.joinToString(","))
    }

    fun included(match: FootballMatch): Boolean = match.leagueId in providerSelection

    val favouriteMatch: FootballMatch?
        get() = selectFavouriteMatch(matches.orEmpty().filter(::included).filter { it.source != FootballSource.Euro },
            favoriteTeams.mapTo(HashSet()) { it.id }, favoriteLeagues.mapTo(HashSet()) { it.id })

    private val teamSearchLock = Mutex()
    private var teamSearchRevision = -1
    private val teamsByLeague = mutableMapOf<Long, List<FootballFavourite>>()

    suspend fun searchTeams(query: String): FootballSearchResult = teamSearchLock.withLock {
        val clean = query.trim().takeIf { it.length >= 2 } ?: return@withLock FootballSearchResult(emptyList())
        val current = client ?: return@withLock FootballSearchResult(emptyList(), failed = true)
        val revision = providerRevision
        if (teamSearchRevision != revision) {
            teamsByLeague.clear()
            teamSearchRevision = revision
        }
        val leagueIds = (providerSelection + preferredSportApiLeagues.map { it.id })
            .filter { it != EuroLeagueId }.sortedBy(::sportApiLeagueRank)
        for (id in leagueIds) {
            if (id in teamsByLeague) continue
            val teams = current.teams(id)
            if (revision != providerRevision) return@withLock FootballSearchResult(emptyList())
            if (teams != null) teamsByLeague[id] = teams
        }
        val fixtureTeams = matches.orEmpty().filter { it.source == FootballSource.SportApi }.flatMap {
            listOf(FootballFavourite(it.homeId, it.home, it.homeLogo), FootballFavourite(it.awayId, it.away, it.awayLogo))
        }
        val results = (favoriteTeams + fixtureTeams + teamsByLeague.values.flatten())
            .filter { it.id > 0 && it.name.contains(clean, ignoreCase = true) }
            .distinctBy { it.id }.take(20)
        FootballSearchResult(results, failed = results.isEmpty() && teamsByLeague.isEmpty())
    }

    suspend fun searchLeagues(query: String): FootballSearchResult {
        val clean = query.trim().takeIf { it.length >= 2 } ?: return FootballSearchResult(emptyList())
        val leagues = loadProviderLeagues() ?: return FootballSearchResult(emptyList(), failed = true)
        return FootballSearchResult(leagues.filter { it.name.contains(clean, ignoreCase = true) }.take(20))
    }

    private val client get() = if (usesSportApi) SportApiClient(sportApiKey) else null

    fun saveSportApiKey(value: String): Boolean {
        val clean = value.trim()
        if (clean.length > 256 || !clean.all { it.isLetterOrDigit() || it in "._-" }) return false
        val newKey = clean.ifEmpty { null }
        if (sportApiKey == newKey) return true
        platform.store.putSecret(SportApiKeyName, newKey)
        sportApiKey = newKey
        providerLeagues = null
        matches = null
        failed = false
        providerRevision++
        return true
    }

    suspend fun loadProviderLeagues(): List<FootballFavourite>? {
        val revision = providerRevision
        providerLeagues?.let { return it }
        val leagues = client?.leagues() ?: return null
        if (revision != providerRevision) return null
        providerLeagues = leagues
        return leagues
    }

    private val crestLock = Mutex()
    private data class CrestLookup(val url: String?, val checkedAt: Long)
    private val crests = mutableMapOf<Pair<Int, Long>, CrestLookup>()

    suspend fun teamLogo(teamId: Long): String? = crestLock.withLock {
        if (teamId <= 0) return@withLock null
        val current = client ?: return@withLock null
        val key = providerRevision to teamId
        val now = Clock.System.now().toEpochMilliseconds()
        crests[key]?.takeIf { now - it.checkedAt < if (it.url == null) 300_000 else 86_400_000 }
            ?.let { return@withLock it.url }
        val logo = current.teamLogo(teamId)
        if (crests.size >= 400) crests.remove(crests.entries.minBy { it.value.checkedAt }.key)
        crests[key] = CrestLookup(logo, now)
        logo
    }

    private val eventLock = Mutex()
    private data class CachedEvents(val readAt: Long, val data: List<FootballEvent>?)
    private val eventCache = mutableMapOf<Pair<Int, Long>, CachedEvents>()

    suspend fun events(match: FootballMatch): List<FootballEvent>? = eventLock.withLock {
        if (match.source != FootballSource.SportApi || (!match.live && !match.finished)) return@withLock null
        val revision = providerRevision
        val key = revision to match.id
        val now = Clock.System.now().toEpochMilliseconds()
        val cached = eventCache[key]
        if (cached != null && now - cached.readAt < if (match.finished && cached.data != null) 3_600_000 else 120_000) {
            return@withLock cached.data
        }
        val events = client?.events(match.id)
        if (eventCache.size >= 160) eventCache.remove(eventCache.entries.minBy { it.value.readAt }.key)
        if (providerRevision == revision) eventCache[key] = CachedEvents(now, events ?: cached?.data)
        events ?: cached?.data
    }

    private var refreshedSportApiRevision = -1

    suspend fun refresh() = refreshLock.withLock {
        val revision = providerRevision
        val now = Clock.System.now()
        val euroMatches = euro.matches()
        val currentClient = client
        val result = if (currentClient != null) {
            if (refreshedSportApiRevision != revision) {
                refreshedSportApiRevision = revision
                sportApiSchedule.clear()
                sportApiFailureUntil = 0L
            }
            refreshSportApi(currentClient, now)
        } else null
        if (revision == providerRevision) {
            failed = result == null && (euroMatches == null || !euro.configured)
            matches = (result.orEmpty() + euroMatches.orEmpty())
                .distinctBy { it.source to it.id }
                .sortedWith(compareBy<FootballMatch> { when { it.live -> 0; it.upcoming -> 1; else -> 2 } }
                    .thenBy { if (it.finished) -it.startsAtEpochSeconds else it.startsAtEpochSeconds })
        }
    }

    private suspend fun refreshSportApi(client: SportApiClient, now: Instant): List<FootballMatch>? {
        // The date endpoint is UTC-based. Include yesterday for late live games and recent results.
        val today = now.toLocalDateTime(TimeZone.UTC).date
        val dates = (0..8).map { today.plus(it - 1, DateTimeUnit.DAY) }.map { it.toString() }
        val nowMs = now.toEpochMilliseconds()
        sportApiSchedule.keys.retainAll(dates.toSet())
        for ((index, date) in dates.withIndex()) {
            if (nowMs < sportApiFailureUntil) break
            val cached = sportApiSchedule[date]
            val live = cached?.matches.orEmpty().any {
                included(it) && (it.live || (it.upcoming && it.startsAtEpochSeconds in (now.epochSeconds - 2 * 3600)..(now.epochSeconds + 300)))
            }
            val interval = when {
                index <= 2 && live -> 120_000L
                index == 1 -> 15 * 60_000L
                else -> 3 * 60 * 60_000L
            }
            if (cached == null || nowMs - cached.readAt >= interval) {
                val fixtures = client.fixtures(date)
                if (fixtures == null) {
                    sportApiFailureUntil = nowMs + 60_000L
                    break
                }
                sportApiSchedule[date] = ScheduleDay(nowMs, fixtures)
            }
        }
        return sportApiSchedule.takeIf { it.isNotEmpty() }?.values?.flatMap { it.matches }
    }
}
