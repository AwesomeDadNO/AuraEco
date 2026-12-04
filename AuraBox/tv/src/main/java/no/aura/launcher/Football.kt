package no.aura.launcher

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.material3.AlertDialog
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import coil.compose.AsyncImage
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Sensors
import androidx.compose.material.icons.outlined.SportsSoccer
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import no.aura.os.v2.mediaserver.MediaRequest
import no.aura.os.v2.mediaserver.UrlConnectionMediaHttp
import no.aura.cortex.AndroidKeystoreStorage
import no.aura.plugins.iptv.IptvChannelWithEpg
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

internal val LocalFootball = staticCompositionLocalOf<FootballSettings?> { null }
private suspend fun footballJson(url: String, headers: Map<String, String>): JSONObject? {
    return try {
        val reply = UrlConnectionMediaHttp(maxBody = 2 * 1024 * 1024).send(MediaRequest("GET", url, headers))
        if (reply.code in 200..299) JSONObject(reply.body.orEmpty()) else null
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (_: Exception) {
        null
    }
}

private const val FootballBase = "https://api.sportmonks.com/v3/football"

internal data class FootballMatch(
    val id: Long, val league: String, val home: String, val away: String,
    val score: String, val status: String, val live: Boolean, val finished: Boolean,
    val homeLogo: String? = null, val awayLogo: String? = null, val leagueLogo: String? = null,
    val homeCode: String = home.take(3).uppercase(), val awayCode: String = away.take(3).uppercase(),
    val leagueId: Long = 0, val homeId: Long = 0, val awayId: Long = 0,
    val startsAtEpochSeconds: Long = 0,
)

internal fun selectFavouriteMatch(
    matches: List<FootballMatch>,
    teamIds: Set<Long>,
    leagueIds: Set<Long>,
): FootballMatch? = matches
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

internal data class FootballStation(val name: String, val logo: String?, val local: Boolean)
internal data class FootballFavourite(val id: Long, val name: String, val logo: String?)
internal data class FootballSearchResult(val items: List<FootballFavourite>, val failed: Boolean = false)
internal enum class FootballSearchState { MISSING_TOKEN, ERROR, EMPTY, RESULTS }

internal fun footballSearchState(configured: Boolean, attempted: Boolean, failed: Boolean, count: Int): FootballSearchState = when {
    !configured -> FootballSearchState.MISSING_TOKEN
    attempted && failed -> FootballSearchState.ERROR
    attempted && count == 0 -> FootballSearchState.EMPTY
    else -> FootballSearchState.RESULTS
}
private fun JSONObject.logo() = optString("image_path").takeIf { it.startsWith("https://cdn.sportmonks.com/") }

internal fun nextSportmonksPage(root: JSONObject): Int? {
    val pagination = root.optJSONObject("pagination") ?: return null
    if (!pagination.optBoolean("has_more", false)) return null
    return pagination.optInt("next_page").takeIf { it > 0 }
        ?: (pagination.optInt("current_page", 0) + 1).takeIf { it > 1 }
}

private suspend fun sportmonksRows(url: String, headers: Map<String, String>): JSONArray? {
    val combined = JSONArray()
    var page = 1
    repeat(20) {
        val separator = if ('?' in url) '&' else '?'
        val root = footballJson("$url${separator}page=$page", headers) ?: return if (combined.length() == 0) null else combined
        val rows = root.optJSONArray("data") ?: return if (combined.length() == 0) null else combined
        rows.objects().forEach(combined::put)
        page = nextSportmonksPage(root) ?: return combined
    }
    return combined
}

internal fun parseFootballFavourite(row: JSONObject): FootballFavourite? {
    val id = row.optLong("id").takeIf { it > 0 } ?: return null
    val name = row.optString("name").trim().takeIf(String::isNotEmpty) ?: return null
    return FootballFavourite(id, name, row.logo())
}

internal class FootballSettings(context: Context) {
    private val prefs = context.getSharedPreferences("aura_football", 0)
    private val secrets = AndroidKeystoreStorage(context, "aura_football")
    init {
        if (secrets.get("token").isNullOrBlank() && BuildConfig.SPORTMONKS_API_KEY.isNotBlank()) {
            secrets.put("token", BuildConfig.SPORTMONKS_API_KEY)
        }
    }
    var configured by mutableStateOf(secrets.get("token") != null)
        private set
    var region by mutableStateOf(prefs.getString("region", "NO") ?: "NO")
        private set
    var international by mutableStateOf(prefs.getBoolean("international", true))
        private set
    var favoriteTeams by mutableStateOf(readFavourites("favorite_teams"))
        private set
    var favoriteLeagues by mutableStateOf(readFavourites("favorite_leagues"))
        private set
    var matches by mutableStateOf<List<FootballMatch>?>(null)
        private set
    var unavailable by mutableStateOf(false)
        private set
    private var scheduled: List<FootballMatch> = emptyList()
    private val stationCache = mutableMapOf<String, List<FootballStation>>()
    private var cachedDay: LocalDate? = null
    private var scheduledAt = 0L
    var sourceRevision by mutableIntStateOf(0)
        private set

    private fun readFavourites(key: String): List<FootballFavourite> = runCatching {
        val rows = JSONArray(prefs.getString(key, "[]"))
        rows.objects().mapNotNull(::parseFootballFavourite)
    }.getOrDefault(emptyList())

    private fun saveFavourites(key: String, values: List<FootballFavourite>) {
        val rows = JSONArray(values.map { favourite ->
            JSONObject().put("id", favourite.id).put("name", favourite.name)
                .put("image_path", favourite.logo.orEmpty())
        })
        prefs.edit().putString(key, rows.toString()).apply()
    }

    fun toggleTeam(value: FootballFavourite) {
        favoriteTeams = if (favoriteTeams.any { it.id == value.id }) favoriteTeams.filterNot { it.id == value.id }
        else favoriteTeams + value
        saveFavourites("favorite_teams", favoriteTeams)
    }

    fun toggleLeague(value: FootballFavourite) {
        favoriteLeagues = if (favoriteLeagues.any { it.id == value.id }) favoriteLeagues.filterNot { it.id == value.id }
        else favoriteLeagues + value
        saveFavourites("favorite_leagues", favoriteLeagues)
    }

    suspend fun searchTeams(query: String): FootballSearchResult = search("teams", query)
    suspend fun searchLeagues(query: String): FootballSearchResult = search("leagues", query)

    private suspend fun search(kind: String, query: String): FootballSearchResult {
        val clean = query.trim().takeIf { it.length >= 2 } ?: return FootballSearchResult(emptyList())
        val token = secrets.get("token") ?: return FootballSearchResult(emptyList(), failed = true)
        val root = footballJson("$FootballBase/$kind/search/${Uri.encode(clean)}?per_page=20",
            mapOf("Authorization" to token)) ?: return FootballSearchResult(emptyList(), failed = true)
        // Sportmonks answers 200 without "data" when nothing matches, including
        // teams outside the leagues the subscription covers. That is no error.
        val rows = root.optJSONArray("data")
            ?: return FootballSearchResult(emptyList(), failed = !root.has("message"))
        return FootballSearchResult(rows.objects().mapNotNull(::parseFootballFavourite).distinctBy { it.id })
    }

    fun toggleInternational() {
        international = !international
        prefs.edit().putBoolean("international", international).apply()
    }

    fun region(code: String) {
        region = code
        prefs.edit().putString("region", code).apply()
    }

    fun save(value: String): Boolean {
        val token = value.trim()
        if (!token.matches(Regex("[A-Za-z0-9_.-]{16,512}"))) return false
        return runCatching {
            secrets.put("token", token)
            configured = true
            resetMatches()
            sourceRevision++
            true
        }.getOrDefault(false)
    }

    fun clear() {
        secrets.remove("token")
        configured = false
        resetMatches()
        unavailable = false
        sourceRevision++
    }

    private fun resetMatches() {
        matches = null
        scheduled = emptyList()
        cachedDay = null
        scheduledAt = 0L
        stationCache.clear()
    }

    suspend fun refresh() {
        val token = secrets.get("token") ?: return
        val revision = sourceRevision
        val headers = mapOf("Authorization" to token)
        val include = "participants;scores;league;state;periods"
        val today = LocalDate.now()
        val now = android.os.SystemClock.elapsedRealtime()
        if (cachedDay != today || now - scheduledAt >= 300_000) {
            val from = today.minusDays(3)
            val to = today.plusDays(7)
            val fixtures = sportmonksRows("$FootballBase/fixtures/between/$from/$to?include=$include&per_page=50", headers)
            if (revision != sourceRevision) return
            if (fixtures != null) {
                scheduled = fixtures.objects().mapNotNull(::parseSportmonksMatch)
                cachedDay = today
                scheduledAt = now
            }
        }
        // Live scores only while a match may be on (started up to 2.5 h ago or
        // starting within 10 min); otherwise the schedule is enough.
        val nowSeconds = System.currentTimeMillis() / 1000
        val maybeLive = matches.orEmpty().any { it.live } || scheduled.any {
            it.startsAtEpochSeconds in (nowSeconds - 150 * 60)..(nowSeconds + 10 * 60)
        }
        if (!maybeLive && cachedDay == today) {
            matches = scheduled
            return
        }
        val live = footballJson("$FootballBase/livescores/inplay?include=$include", headers)?.optJSONArray("data")
        if (revision != sourceRevision) return
        unavailable = live == null && cachedDay != today
        if (live != null || cachedDay == today) {
            val updates = live.objects().mapNotNull(::parseSportmonksMatch)
            matches = (updates + scheduled.takeIf { cachedDay == today }.orEmpty()).distinctBy { it.id }
        }
    }

    suspend fun stations(id: Long, regionCode: String, includeInternational: Boolean): List<FootballStation>? {
        val cacheKey = "$id:$regionCode:$includeInternational"
        if (stationCache.containsKey(cacheKey)) return stationCache[cacheKey]
        val token = secrets.get("token") ?: return null
        val result = sportmonksRows("$FootballBase/tv-stations/fixtures/$id?include=countries&per_page=50",
            mapOf("Authorization" to token)) ?: return null
        val names = mapOf("NO" to "Norway", "SE" to "Sweden", "DK" to "Denmark", "GB" to "United Kingdom")
        return result.objects().mapNotNull { station ->
            val name = station.optString("name").takeIf(String::isNotBlank) ?: return@mapNotNull null
            val local = station.optJSONArray("countries").objects().any { country ->
                country.optString("iso2").equals(regionCode, true) ||
                    country.optString("iso_2").equals(regionCode, true) ||
                    country.optString("name").equals(names[regionCode], true)
            }
            FootballStation(name, station.logo(), local).takeIf { local || includeInternational }
        }.sortedByDescending { it.local }.distinctBy { it.name.lowercase(Locale.ROOT) }
            .also { stationCache[cacheKey] = it }

    }
}

private fun JSONArray?.objects(): List<JSONObject> =
    (0 until (this?.length() ?: 0)).mapNotNull { this?.optJSONObject(it) }

internal fun parseSportmonksMatch(row: JSONObject): FootballMatch? {
    val id = row.optLong("id").takeIf { it > 0 } ?: return null
    val teams = row.optJSONArray("participants").objects()
    fun team(side: String) = teams.firstOrNull { it.optJSONObject("meta")?.optString("location") == side }
    val home = team("home") ?: return null
    val away = team("away") ?: return null
    val scores = row.optJSONArray("scores").objects().filter { it.optString("description") == "CURRENT" }
    fun score(team: JSONObject): Int? = scores.firstOrNull { it.optLong("participant_id") == team.optLong("id") }
        ?.optJSONObject("score")?.optInt("goals", -1)?.takeIf { it >= 0 }
    val a = score(home)
    val b = score(away)
    val state = row.optJSONObject("state")
    val stateId = row.optInt("state_id")
    val live = stateId in setOf(2, 3, 4, 6, 7, 9, 10, 20, 21, 22)
    val finished = stateId in setOf(5, 8, 11)
    val startTimestamp = row.optLong("starting_at_timestamp").takeIf { it > 0 }
    val start = startTimestamp?.let {
        DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault()).format(Instant.ofEpochSecond(it))
    }
    val minute = row.optJSONArray("periods").objects().lastOrNull { it.optBoolean("ticking") }
        ?.optInt("minutes", 0)?.takeIf { it in 1..150 }
    val status = when {
        live -> if (stateId == 3) "Pause" else minute?.let { "$it′" } ?: "Direkte"
        finished -> "Slutt"
        stateId == 1 -> start ?: "Planlagt"
        else -> state?.optString("name")?.takeIf(String::isNotBlank) ?: start ?: "Status ukjent"
    }
    val league = row.optJSONObject("league")
    return FootballMatch(id, league?.optString("name").orEmpty(), home.optString("name"),
        away.optString("name"), if (a != null && b != null) "$a – $b" else "–", status, live, finished,
        home.logo(), away.logo(), league?.logo(),
        home.optString("short_code").takeIf { it.isNotBlank() } ?: home.optString("name").take(3).uppercase(),
        away.optString("short_code").takeIf { it.isNotBlank() } ?: away.optString("name").take(3).uppercase(),
        league?.optLong("id") ?: 0, home.optLong("id"), away.optLong("id"), startTimestamp ?: 0)
}

private val broadcasterAliases = listOf(
    listOf("tv 2 play", "tv 2 sport", "tv2 play", "tv2 sport", "tv 2 direkte"),
    listOf("viaplay", "via sport", "v sport", "vsport", "viasport"),
    listOf("nrk", "nrk1", "nrk2"),
    listOf("max", "hbo max", "eurosport"),
    listOf("tod", "tod tv", "todtv"),
    listOf("bein sports", "bein sports connect"),
)

internal fun broadcasterApp(context: Context, station: String): Intent? {
    val name = station.lowercase(Locale.ROOT)
    val group = broadcasterAliases.firstOrNull { aliases ->
        aliases.any { name == it || name.startsWith("$it ") }
    } ?: return null
    val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
    return context.packageManager.queryIntentActivities(launcher, 0).firstNotNullOfOrNull { app ->
        val label = app.loadLabel(context.packageManager).toString().lowercase(Locale.ROOT)
        if (group.any { label == it || label.startsWith("$it ") })
            context.packageManager.getLeanbackLaunchIntentForPackage(app.activityInfo.packageName) else null
    }
}

@Composable
internal fun FootballPreferences(settings: FootballSettings) {
    var editing by remember { mutableStateOf(false) }
    var secret by remember { mutableStateOf("") }
    var invalid by remember { mutableStateOf(false) }
    Text(if (settings.configured) "Sportmonks-nøkkel lagret" else "Ingen Sportmonks-nøkkel · demomodus")
    if (editing) {
        SettingsField("Sportmonks API-nøkkel", secret, { secret = it.take(512) }, secret = true)
        if (invalid) Text("Sjekk at API-nøkkelen er komplett.")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("Lagre") {
                invalid = !settings.save(secret)
                if (!invalid) { editing = false; secret = "" }
            }
            Pill("Avbryt") { editing = false; secret = ""; invalid = false }
        }
    } else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Pill(if (settings.configured) "Bytt API-nøkkel" else "Legg inn API-nøkkel") { editing = true }
        if (settings.configured) Pill("Fjern nøkkel") { settings.clear() }
    }
    Pill(if (settings.international) "Internasjonale tilbydere på" else "Internasjonale tilbydere av",
        primary = settings.international) { settings.toggleInternational() }
    Text("Prioritert TV-region")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        mapOf("NO" to "Norge", "SE" to "Sverige", "DK" to "Danmark", "GB" to "Storbritannia").forEach { (code, label) ->
            Pill(label, primary = settings.region == code) { settings.region(code) }
        }
    }
    FootballFavouriteSearch("Favorittligaer", settings.favoriteLeagues, settings::searchLeagues, settings::toggleLeague)
    FootballFavouriteSearch("Favorittlag", settings.favoriteTeams, settings::searchTeams, settings::toggleTeam)
}

@Composable
private fun FootballFavouriteSearch(
    title: String,
    selected: List<FootballFavourite>,
    search: suspend (String) -> FootballSearchResult,
    toggle: (FootballFavourite) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<FootballFavourite>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var attempted by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val configured = LocalFootball.current?.configured == true
    Text(title, fontWeight = FontWeight.Bold)
    TvSettingsField("Søk", query, { query = it.take(60) })
    LaunchedEffect(query) {
        val clean = query.trim()
        if (clean.length < 2) { results = emptyList(); loading = false; attempted = false; failed = false; return@LaunchedEffect }
        loading = true
        delay(300)
        val reply = search(clean)
        results = reply.items
        failed = reply.failed
        attempted = true
        loading = false
    }
    if (selected.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        selected.take(6).forEach { favourite ->
            Pill("${favourite.name}  ×", primary = true) { toggle(favourite) }
        }
    }
    if (loading) Text("Søker …", color = Color.LightGray)
    else when (footballSearchState(configured, attempted, failed, results.size)) {
        FootballSearchState.MISSING_TOKEN -> if (query.trim().length >= 2) Text("Sportmonks-nøkkel mangler.", color = Orange)
        FootballSearchState.ERROR -> Text("Kunne ikke søke hos Sportmonks. Sjekk nøkkelen og abonnementet.", color = Orange)
        FootballSearchState.EMPTY -> Text("Ingen treff. Sportmonks-abonnementet dekker bare noen ligaer, " +
            "så laget kan mangle der.", color = Color.LightGray)
        FootballSearchState.RESULTS -> Unit
    }
    results.filterNot { result -> selected.any { it.id == result.id } }.take(6).forEach { result ->
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (result.logo != null) AsyncImage(result.logo, null, Modifier.size(26.dp))
            Text(result.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Pill("Legg til") { toggle(result) }
        }
    }
}

@Composable
internal fun SportsPage(menu: FocusRequester, entry: FocusRequester, openSettings: () -> Unit) {
    val settings = LocalFootball.current ?: return
    var selectedLeague by remember { mutableStateOf<Long?>(null) }
    var matchDetails by remember { mutableStateOf<Long?>(null) }
    val matches = settings.matches.orEmpty()
    val leagues = matches.distinctBy { it.leagueId }.sortedBy { it.league.lowercase() }
    val league = selectedLeague?.takeIf { id -> leagues.any { it.leagueId == id } }
    val now = Instant.now().epochSecond
    val featured = featuredFootballMatches(matches, settings.favoriteTeams.mapTo(HashSet()) { it.id }, now)
    val shown = matches.filter { league == null || it.leagueId == league }
    val groups = listOf(
        "Direkte" to shown.filter { it.live }.sortedBy { it.startsAtEpochSeconds },
        "Kommende" to shown.filter { !it.live && !it.finished && it.startsAtEpochSeconds >= now }.sortedBy { it.startsAtEpochSeconds },
        "Resultater" to shown.filter { it.finished }.sortedByDescending { it.startsAtEpochSeconds },
    )
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(14.dp),
        contentPadding = PaddingValues(bottom = 18.dp)) {
        item("featured") {
            if (featured.isNotEmpty()) SportFeatured(featured, { matchDetails = it.id }, menu, entry)
            else BoxWithConstraints(Modifier.fillMaxWidth()) {
                Box(Modifier.fillMaxWidth().height((maxWidth * .427f).coerceIn(160.dp, 420.dp))
                    .clip(RoundedCornerShape(22.dp)).background(SurfaceColor)) {
                    Image(painterResource(R.drawable.hero_football), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
                        .2f to Color.Transparent, 1f to Night.copy(alpha = .94f))))
                    Column(Modifier.align(Alignment.BottomStart).padding(18.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                        Text("AuraSports", fontSize = 23.sp, fontWeight = FontWeight.Bold)
                        Text(when {
                            !settings.configured -> "Koble til Sportmonks for å se de neste kampene."
                            settings.unavailable -> "Sportmonks svarer ikke."
                            settings.matches == null -> "Henter fotballkamper …"
                            else -> "Ingen kommende kamper."
                        })
                        if (leagues.isEmpty()) Pill("Sportinnstillinger", modifier = Modifier.focusRequester(entry)
                            .focusProperties { left = menu }, onClick = openSettings)
                    }
                }
            }
        }
        if (leagues.isNotEmpty()) item("leagues") {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item("all") {
                    FilterButton("Alle ligaer", league == null, modifier = Modifier
                        .then(if (featured.isEmpty()) Modifier.focusRequester(entry) else Modifier)
                        .focusProperties { left = menu }) { selectedLeague = null }
                }
                items(leagues, key = { it.leagueId }) { match ->
                    FilterButton(match.league, match.leagueId == league) { selectedLeague = match.leagueId }
                }
            }
        }
        groups.forEachIndexed { index, (title, games) ->
            if (games.isNotEmpty()) item("games-$index") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(title, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        itemsIndexed(games, key = { _, match -> match.id }) { index, match ->
                            FootballCard(match, Modifier.width(250.dp).aspectRatio(16f / 9f).focusProperties { if (index == 0) left = menu }) {
                                matchDetails = match.id
                            }
                        }
                    }
                }
            }
        }
        if (leagues.isNotEmpty() && groups.all { it.second.isEmpty() }) item("status") {
            Text(when {
                !settings.configured -> "Legg inn Sportmonks-nøkkelen i Sportinnstillinger."
                settings.unavailable -> "Sportmonks svarer ikke."
                settings.matches == null -> "Henter fotballkamper …"
                else -> "Ingen kamper i denne visningen."
            })
        }
        if (leagues.isNotEmpty()) item("actions") {
            Pill("Sportinnstillinger", modifier = Modifier.focusProperties { left = menu }, onClick = openSettings)
        }
    }
    matches.firstOrNull { it.id == matchDetails }?.let { match ->
        AlertDialog(onDismissRequest = { matchDetails = null }, title = { Text("${match.home} – ${match.away}") },
            text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${match.league} · ${match.status}")
                FootballProviderRow(match, settings)
            } }, confirmButton = { Pill("Lukk") { matchDetails = null } })
    }
}

@Composable
private fun SportFeatured(matches: List<FootballMatch>, onOpen: (FootballMatch) -> Unit , menu: FocusRequester, entry: FocusRequester) {
    var selected by remember(matches.first().id) { mutableLongStateOf(matches.first().id) }
    val current = matches.firstOrNull { it.id == selected } ?: matches.first()
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val peek = if (matches.size > 1) maxWidth * .17f else 0.dp
        val height = ((maxWidth - peek) * .515f).coerceIn(160.dp, 520.dp)
        val shape = RoundedCornerShape(22.dp)
        Box(Modifier.fillMaxWidth().height(height + 20.dp)) {
            val index = matches.indexOf(current)
            for (step in minOf(2, matches.lastIndex) downTo 1) {
                val match = matches[(index + step) % matches.size]
                Box(Modifier.align(Alignment.BottomEnd).padding(end = if (step == 1 && matches.size > 2) peek * .48f else 0.dp, bottom = 18.dp)
                    .width(peek + 60.dp).height(height * (if (step == 1) .85f else .75f)).clip(shape)
                    .background(if (step == 1) SurfaceColor else Night).clickable { selected = match.id }) {
                    AsyncImage(match.homeLogo ?: match.awayLogo, match.home, Modifier.align(Alignment.CenterEnd).padding(end = 12.dp)
                        .width(peek * .46f).aspectRatio(1f), contentScale = ContentScale.Fit)
                }
            }
            var focused by remember { mutableStateOf(false) }
            Box(Modifier.align(Alignment.BottomStart).padding(end = peek).fillMaxWidth().height(height).clip(shape)
                .background(SurfaceColor).border(2.dp, if (focused) Orange else Color.Transparent, shape)
                 .focusRequester(entry).focusProperties { left = menu }.onFocusChanged { focused = it.isFocused }.clickable { onOpen(current) }) {
                Image(painterResource(R.drawable.hero_football), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
                    0f to Night.copy(alpha = .54f), .46f to Night.copy(alpha = .24f), 1f to Night.copy(alpha = .94f))))
                Text(current.league, Modifier.align(Alignment.TopStart).padding(16.dp)
                    .clip(CircleShape).background(Night.copy(alpha = .56f)).padding(horizontal = 12.dp, vertical = 5.dp),
                    fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(Modifier.align(Alignment.BottomStart).padding(16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    current.homeLogo?.let { AsyncImage(it, null, Modifier.size(38.dp), contentScale = ContentScale.Fit) }
                    current.awayLogo?.let { AsyncImage(it, null, Modifier.size(38.dp), contentScale = ContentScale.Fit) }
                    Column {
                        Text("${current.home} – ${current.away}", fontSize = 18.sp, fontWeight = FontWeight.SemiBold,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(footballStartLabel(current), color = Color(0xFFF9F8FF), fontSize = 13.sp)
                    }
                }
            }
            if (matches.size > 1) Row(Modifier.align(Alignment.TopEnd), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                matches.forEachIndexed { dot, match ->
                    Box(Modifier.size(15.dp).clip(CircleShape).clickable(onClickLabel = "Kamp ${dot + 1}: ${match.home} – ${match.away}") {
                        selected = match.id
                    }, contentAlignment = Alignment.Center) {
                        Box(Modifier.size(if (match.id == current.id) 7.dp else 5.dp)
                            .background(Color.White.copy(alpha = if (match.id == current.id) 1f else .36f), CircleShape))
                    }
                }
            }
        }
    }
}


private val footballDateFormat = DateTimeFormatter.ofPattern("EEE d. MMM", Locale.forLanguageTag("nb-NO"))

private fun footballStartLabel(match: FootballMatch): String {
    if (match.startsAtEpochSeconds <= 0) return match.status
    val date = Instant.ofEpochSecond(match.startsAtEpochSeconds).atZone(ZoneId.systemDefault())
    return "${footballDateFormat.format(date)} · ${match.status}"
}

@Composable
private fun FootballCard(match: FootballMatch, modifier: Modifier, open: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(10.dp)
    Column(modifier.clip(shape).background(SurfaceColor)
        .border(if (focused) 2.dp else 1.dp, if (focused) Orange else Color(0x405F7B86), shape)
        .onFocusChanged { focused = it.hasFocus }.clickable(onClick = open).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                if (match.leagueLogo != null) AsyncImage(match.leagueLogo, null, Modifier.size(18.dp))
                else Icon(Icons.Outlined.SportsSoccer, null, Modifier.size(15.dp), tint = Color.LightGray)
                Text(match.league, color = Color.LightGray, fontSize = 11.sp, maxLines = 1)
            }
            Text(if (match.live) "●  ${match.status}" else if (match.finished) match.status else footballStartLabel(match),
                color = if (match.live) Orange else Color.LightGray, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }
        Row(Modifier.fillMaxWidth().height(57.dp), horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            TeamMark(match.home, match.homeCode, match.homeLogo, Modifier.weight(1f))
            Text(match.score, fontSize = 28.sp, lineHeight = 33.sp, fontWeight = FontWeight.ExtraBold)
            TeamMark(match.away, match.awayCode, match.awayLogo, Modifier.weight(1f))
        }
    }
}

@Composable
private fun FootballProviderRow(match: FootballMatch, settings: FootballSettings) {
    val context = LocalContext.current
    var stations by remember(match.id, settings.region, settings.international) { mutableStateOf<List<FootballStation>?>(null) }
    var loaded by remember(match.id, settings.region, settings.international) { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    LaunchedEffect(match.id, settings.region, settings.international, settings.sourceRevision, retry) {
        loaded = false
        stations = if (match.id > 0) settings.stations(match.id, settings.region, settings.international) else emptyList()
        loaded = true
    }
    val available = stations.orEmpty().take(6)
    val iptvRepo = LocalIptvRepository.current
    val iptvChannels = iptvRepo?.channels.orEmpty()
    val liveLauncher = LocalLiveChannelLauncher.current
    val matchingIptv = remember(available, match, iptvChannels) {
        if (iptvRepo == null || iptvChannels.isEmpty()) null
        else {
            available.firstNotNullOfOrNull { station -> iptvRepo.findChannelForQuery(station.name) }
                ?: iptvRepo.findChannelForQuery(match.home)
                ?: iptvRepo.findChannelForQuery(match.away)
        }
    }

    if (matchingIptv != null) {
        Row(
            Modifier.fillMaxWidth().padding(top = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Outlined.Sensors, contentDescription = null, tint = Orange, modifier = Modifier.size(16.dp))
            Text("Direkte på ${matchingIptv.channel.name}", color = Orange, fontWeight = FontWeight.Bold, fontSize = 12.sp)
            Pill("Spill av", primary = true) {
                liveLauncher(matchingIptv)
            }
        }
    }
    if (!loaded) Text("Henter tilbydere …", color = Color.LightGray, fontSize = 11.sp)
    else if (stations == null) Pill("Prøv tilbydere igjen") { retry++ }
    else if (available.isNotEmpty()) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text("Tilbydere", color = Color.LightGray, fontSize = 11.sp)
        available.forEach { station ->
            val app = remember(station.name) { broadcasterApp(context, station.name) }
            val icon = remember(app) { app?.component?.packageName?.let {
                runCatching { context.packageManager.getApplicationIcon(it) }.getOrNull()
            } }
            var providerFocused by remember { mutableStateOf(false) }
            Box(Modifier.size(30.dp)
                .border(2.dp, if (providerFocused) Orange else Color.Transparent, RoundedCornerShape(10.dp))
                .onFocusChanged { providerFocused = it.isFocused }
                .then(if (app != null) Modifier.clickable(onClickLabel = "Åpne ${station.name}") {
                    runCatching { context.startActivity(app) }
                } else Modifier), contentAlignment = Alignment.Center) {
                if (station.logo != null || icon != null) AsyncImage(station.logo ?: icon, station.name,
                    Modifier.size(24.dp).alpha(if (app == null) .42f else 1f))
                else Text(station.name.take(3).uppercase(), color = Color.LightGray, fontSize = 8.sp,
                    fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun TeamMark(name: String, code: String, logo: String?, modifier: Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        if (logo != null) AsyncImage(logo, null, Modifier.size(28.dp))
        else Text(code, fontSize = 14.sp, color = Color(0xFFB1CFDB), fontWeight = FontWeight.ExtraBold)
        Text(name, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 11.sp)
    }
}

@Composable
internal fun RefreshFootball(settings: FootballSettings) {
    LaunchedEffect(settings.sourceRevision, settings.configured) {
        if (!settings.configured) return@LaunchedEffect
        while (true) {
            settings.refresh()
            delay(60_000)
        }
    }
}
