package no.aura.box.ui

import no.aura.box.t
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.Tv
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import no.aura.box.*
import no.aura.box.resources.Res
import no.aura.box.resources.hero_football
import no.aura.os.v2.tmdb.MediaType
import no.aura.os.v2.tmdb.TitleRef
import no.aura.os.v2.tmdb.TmdbResult
import no.aura.os.v2.tmdb.TmdbTitle
import org.jetbrains.compose.resources.painterResource

/** A page body: one vertical list with the page gutter. */
@Composable
internal fun PageColumn(state: androidx.compose.foundation.lazy.LazyListState = androidx.compose.foundation.lazy.rememberLazyListState(), content: LazyListScope.() -> Unit) {
    LazyColumn(Modifier.fillMaxSize(), state = state, verticalArrangement = Arrangement.spacedBy(18.dp),
        contentPadding = PaddingValues(top = 4.dp, bottom = 32.dp), content = content)
}

@Composable
internal fun StatusText(text: String) = Text(text, color = Color.LightGray, fontSize = 15.sp)

// ---- Hjem ------------------------------------------------------------------------

@Composable
internal fun HomePage(catalog: Sections?, genres: Map<Int, String>, sports: Sports, sportsEnabled: Boolean, ampEnabled: Boolean, library: Library, onRetry: () -> Unit, open: (TmdbTitle) -> Unit, openGenre: (WheelGenre, List<MediaType>) -> Unit, openSports: () -> Unit) {
    val movies = titles(catalog?.movies)
    val series = titles(catalog?.series)
    val heroes = remember(movies, series) { homeHeroItems(movies, series) }
    val popular = remember(movies, series, heroes) { mostViewed(movies, series, skip = heroes) }
    val list = androidx.compose.foundation.lazy.rememberLazyListState()
    val extensions = LocalPlatform.current.extensions?.takeIf { ampEnabled }
    // The hero arrives with the rows below it; without this the list stays anchored on a row and the hero sits above the screen.
    LaunchedEffect(heroes.isNotEmpty()) { if (heroes.isNotEmpty()) list.scrollToItem(0) }
    PageColumn(list) {
        if (heroes.isNotEmpty()) item("hero") { HomeHeroCarousel(heroes, genres, library.liked, { library.toggleLiked(it.ref.key) }, open) }
        val homeGenres = genreWheel(genres.filterKeys { it < 10759 || it == 10770 }, MediaType.MOVIE)
        if (homeGenres.isNotEmpty()) item("genres") {
            HomeCategories(listOf(WheelGenre(0, t("Trending"))) + homeGenres) {
                if (it.id != 0) openGenre(it, listOf(MediaType.MOVIE, MediaType.TV))
            }
        }
        if (popular.isNotEmpty()) item("most-viewed") { HomePosters(popular, open) }
        extensions?.let { ext -> item("continue") { if (LocalMetrics.current.compact) ext.ContinueRow(open = open) } }
        if (sportsEnabled) sports.favouriteMatch?.let { fav -> item("favourite-match") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SectionTitle(t("Your match"))
                MatchCard(fav, Modifier.widthIn(max = 420.dp).fillMaxWidth(), openSports)
            }
        } }
        val live = if (sportsEnabled) sports.matches.orEmpty().filter { it.live } else emptyList()
        if (live.isNotEmpty()) item("live") {
            Shelf(t("Live now")) { items(live.take(10), key = { it.id }) { MatchCard(it, Modifier.width(260.dp), openSports) } }
        }
        if (movies.isNotEmpty()) item("movies") { ContentRow(t("Trending movies"), movies, portrait = false, open = open) }
        if (series.isNotEmpty()) item("series") { ContentRow(t("Trending series"), series, portrait = false, open = open) }
        val failure = (catalog?.movies as? TmdbResult.Failure) ?: (catalog?.series as? TmdbResult.Failure)
        if (failure != null || heroes.isEmpty() && popular.isEmpty()) item("status") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                StatusText(failure?.error?.message() ?: if (catalog == null) t("Loading titles from TMDB …") else t("No titles found."))
                if (catalog != null) Pill(t("Try again"), onClick = onRetry)
            }
        }
    }
}

// ---- Populært og nytt, Filmer, TV-serier -------------------------------------------

private class Rows(val hero: TmdbTitle?, val rows: List<Pair<String, List<TmdbTitle>>>)

@Composable
internal fun PopularPage(genres: Map<Int, String>, library: Library, open: (TmdbTitle) -> Unit, openGenre: (WheelGenre, List<MediaType>) -> Unit) {
    var data by remember { mutableStateOf<Rows?>(null) }
    LaunchedEffect(Unit) {
        data = coroutineScope {
            val pm = async { titles(Catalog.browse(MediaType.MOVIE, null, false)) }
            val pt = async { titles(Catalog.browse(MediaType.TV, null, false)) }
            val lm = async { titles(Catalog.browse(MediaType.MOVIE, null, true)) }
            val lt = async { titles(Catalog.browse(MediaType.TV, null, true)) }
            val movies = pm.await()
            Rows(movies.firstOrNull { it.backdropPath != null }, listOf(
                t("Popular movies") to movies, t("Popular series") to pt.await(), t("New movies") to lm.await(), t("New series") to lt.await()))
        }
    }
    val rows = data
    PageColumn {
        val featured = (listOfNotNull(rows?.hero) + rows?.rows.orEmpty().flatMap { it.second })
            .filter { it.backdropPath != null }.distinctBy { it.ref.key }.take(4)
        if (featured.isNotEmpty()) item("featured") {
            HomeHeroCarousel(featured, genres, library.liked, { library.toggleLiked(it.ref.key) }, open)
        }
        val choices = genreWheel(genres.filterKeys { it < 10759 || it == 10770 }, MediaType.MOVIE)
        if (choices.isNotEmpty()) item("genres") {
            HomeCategories(choices) { openGenre(it, listOf(MediaType.MOVIE, MediaType.TV)) }
        }
        if (rows == null) item("loading") { StatusText(t("Loading …")) }
        else rows.rows.forEach { (label, titles) ->
            if (titles.isNotEmpty()) item(label) { HomePosters(titles, open, label) }
        }
    }
}

@Composable
internal fun ComingSoonPage(genres: Map<Int, String>, library: Library, open: (TmdbTitle) -> Unit) {
    var filter by remember { mutableStateOf<MediaType?>(null) }
    var data by remember { mutableStateOf<Sections?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    LaunchedEffect(I18n.language, retry) { data = Catalog.upcoming() }
    val result = data
    val day = today()
    val movies = titles(result?.movies).filter { it.date?.let { date -> date > day } == true }
    val shows = titles(result?.series).filter { it.date?.let { date -> date > day } == true }
    fun featured(items: List<TmdbTitle>) = items.filter { it.backdropPath != null || it.posterPath != null }
    val movieHeroes = featured(movies)
    val showHeroes = featured(shows)
    val hero = when (filter) {
        MediaType.MOVIE -> movieHeroes.take(4)
        MediaType.TV -> showHeroes.take(4)
        null -> (0..1).flatMap { i -> listOfNotNull(movieHeroes.getOrNull(i), showHeroes.getOrNull(i)) }
    }
    val visible = when (filter) {
        MediaType.MOVIE -> movies
        MediaType.TV -> shows
        null -> (movies + shows).sortedBy { it.date }
    }
    PageColumn {
        if (hero.isNotEmpty()) item("coming-soon-hero") {
            HomeHeroCarousel(hero, genres, library.liked, { library.toggleLiked(it.ref.key) }, open, showReleaseDate = true)
        }
        item("release-filter") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterButton(t("All"), filter == null) { filter = null }
                FilterButton(t("Movies"), filter == MediaType.MOVIE) { filter = MediaType.MOVIE }
                FilterButton(t("TV Shows"), filter == MediaType.TV) { filter = MediaType.TV }
            }
        }
        if (result == null) item("loading") { StatusText(t("Loading …")) }
        else if (visible.isEmpty()) {
            val failures = when (filter) {
                MediaType.MOVIE -> listOfNotNull(result.movies as? TmdbResult.Failure)
                MediaType.TV -> listOfNotNull(result.series as? TmdbResult.Failure)
                null -> listOfNotNull(result.movies as? TmdbResult.Failure, result.series as? TmdbResult.Failure)
            }
            item("empty") {
                if (failures.isEmpty()) StatusText(t("No upcoming releases"))
                else Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatusText(failures.first().error.message())
                    Pill(t("Retry")) { data = null; retry++ }
                }
            }
        } else {
            if (filter != MediaType.TV && movies.isNotEmpty()) item("upcoming-movies") {
                HomePosters(movies.sortedBy { it.date }, open, t("Movies"))
            }
            if (filter != MediaType.MOVIE && shows.isNotEmpty()) item("upcoming-shows") {
                HomePosters(shows.sortedBy { it.date }, open, t("TV Shows"))
            }
        }
    }
}

@Composable
internal fun MediaPage(type: MediaType, genres: Map<Int, String>, library: Library, open: (TmdbTitle) -> Unit, openGenre: (WheelGenre, List<MediaType>) -> Unit) {
    var data by remember(type) { mutableStateOf<Rows?>(null) }
    var typeGenres by remember(type) { mutableStateOf<Map<Int, String>>(emptyMap()) }
    LaunchedEffect(type) { typeGenres = Catalog.genres(type) }
    LaunchedEffect(type) {
        val shelves = if (type == MediaType.MOVIE) listOf(t("Comedy") to 35, t("Documentaries") to 99, t("Western") to 37, t("Gangster") to 80)
        else listOf(t("Comedy") to 35, t("Documentaries") to 99, t("Crime") to 80, t("Drama") to 18)
        data = coroutineScope {
            val recommended = async { titles(Catalog.browse(type, null, false)) }
            val latest = async { titles(Catalog.browse(type, null, true)) }
            val genreRows = shelves.map { (name, id) -> name to async { titles(Catalog.browse(type, id, false)) } }
            val primary = recommended.await()
            Rows(primary.firstOrNull { it.backdropPath != null },
                listOf(t("Recommended for you") to primary.drop(1), t("New today") to latest.await()) + genreRows.map { (n, d) -> n to d.await() })
        }
    }
    val rows = data
    PageColumn {
        val featured = (listOfNotNull(rows?.hero) + rows?.rows.orEmpty().flatMap { it.second })
            .filter { it.backdropPath != null }.distinctBy { it.ref.key }.take(4)
        if (featured.isNotEmpty()) item("featured") {
            HomeHeroCarousel(featured, genres, library.liked, { library.toggleLiked(it.ref.key) }, open)
        }
        if (typeGenres.isNotEmpty()) item("categories") {
            HomeCategories(listOf(WheelGenre(0, t("Trending"))) + genreWheel(typeGenres, type)) {
                if (it.id != 0) openGenre(it, listOf(type))
            }
        }
        if (rows == null) item("loading") { StatusText(if (Catalog.configured) t("Loading …") else no.aura.os.v2.tmdb.TmdbError.NOT_CONFIGURED.message()) }
        else rows.rows.forEach { (name, titles) ->
            if (titles.isNotEmpty()) item(name) { HomePosters(titles, open, name) }
        }
    }
}

@Composable
private fun LibraryLayout(data: Rows?, label: String, genres: Map<Int, String>, wheel: List<WheelGenre>, open: (TmdbTitle) -> Unit, openGenre: (WheelGenre) -> Unit) {
    val list = androidx.compose.foundation.lazy.rememberLazyListState()
    LaunchedEffect(data != null, wheel.isNotEmpty()) { list.scrollToItem(0) }
    PageColumn(list) {
        item("hero") { PageHero(data?.hero, label, genres, open) }
        item("genres") { GenreWheel(wheel, onOpen = openGenre) }
        if (data == null) item("loading") { StatusText(if (Catalog.configured) t("Loading …") else no.aura.os.v2.tmdb.TmdbError.NOT_CONFIGURED.message()) }
        else data.rows.forEach { (name, items) -> if (items.isNotEmpty()) item(name) { ContentRow(name, items, portrait = true, open = open) } }
    }
}

// ---- Min liste og Likte ------------------------------------------------------------

@Composable
internal fun SavedPage(title: String, keys: Set<String>, empty: String, genres: Map<Int, String>, library: Library, open: (TmdbTitle) -> Unit) {
    var items by remember(keys) { mutableStateOf<List<TmdbTitle>?>(null) }
    LaunchedEffect(keys) {
        items = coroutineScope {
            keys.mapNotNull(TitleRef::parse).map { ref -> async { (Catalog.details(ref) as? TmdbResult.Ok)?.value?.asTitle() } }
                .mapNotNull { it.await() }
        }
    }
    PageColumn {
        val loaded = items
        val featured = loaded.orEmpty().filter { it.backdropPath != null }.take(4)
        if (featured.isNotEmpty()) item("featured") {
            HomeHeroCarousel(featured, genres, library.liked, { library.toggleLiked(it.ref.key) }, open)
        }
        when {
            keys.isEmpty() -> item("empty") { SectionTitle(title); StatusText(empty) }
            loaded == null -> item("loading") { SectionTitle(title); StatusText(t("Loading …")) }
            loaded.isEmpty() -> item("empty") { SectionTitle(title); StatusText(t("No titles found.")) }
            else -> loaded.chunked(12).forEachIndexed { index, batch ->
                item(index) { HomePosters(batch, open, if (index == 0) title else "") }
            }
        }
    }
}

// ---- Søk -------------------------------------------------------------------------

@Composable
internal fun SearchPage(query: String, onQuery: (String) -> Unit, open: (TmdbTitle) -> Unit) {
    val term = query.trim()
    var results by remember(term) { mutableStateOf<Sections?>(null) }
    LaunchedEffect(term) {
        if (term.length >= 2) { delay(350); results = Catalog.search(term) }
    }
    PageColumn {
        val movies = titles(results?.movies)
        val series = titles(results?.series)
        if (movies.isNotEmpty()) item("movies") { ContentRow(t("Movies"), movies, portrait = true, open = open) }
        if (series.isNotEmpty()) item("series") { ContentRow(t("Series"), series, portrait = true, open = open) }
        if (movies.isEmpty() && series.isEmpty() && term.length >= 2) item("status") {
            val failure = (results?.movies as? TmdbResult.Failure) ?: (results?.series as? TmdbResult.Failure)
            StatusText(failure?.error?.message() ?: if (results == null) t("Searching …") else t("No results."))
        }
    }
}

// ---- Sport -----------------------------------------------------------------------

@Composable
internal fun SportsPage(sports: Sports, openSettings: () -> Unit) {
    var selectedLeague by remember { mutableStateOf<Long?>(null) }
    var matchDetails by remember { mutableStateOf<Long?>(null) }
    var now by remember { mutableLongStateOf(kotlin.time.Clock.System.now().epochSeconds) }
    LaunchedEffect(sports.configured) {
        while (sports.configured) {
            sports.refresh()
            now = kotlin.time.Clock.System.now().epochSeconds
            delay(60_000)
        }
    }
    val matches = sports.matches.orEmpty()
    val allowed = sports.displayLeagues.mapTo(HashSet()) { it.id }
    val visible = matches.filter { !sports.hasDisplayLeagueSelection || it.leagueId in allowed }
    val leagues = visible.distinctBy { it.leagueId }.sortedBy { it.league.lowercase() }
    val league = selectedLeague?.takeIf { id -> leagues.any { it.leagueId == id } }
    val featured = featuredFootballMatches(matches, sports.favoriteTeams.mapTo(HashSet()) { it.id }, now)
    val shown = visible.filter { league == null || it.leagueId == league }
    PageColumn {
        if (featured.isNotEmpty()) item("featured") {
            SportFeatured(featured, { matchDetails = it.id })
        }
        if (leagues.isNotEmpty()) item("leagues") {
            androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item("all") { FilterButton(t("All leagues"), league == null, selectedColor = Color(0xFFF9F8FF)) { selectedLeague = null } }
                items(leagues, key = { it.leagueId }) { match ->
                    FilterButton(match.league, match.leagueId == league, selectedColor = Color(0xFFF9F8FF)) { selectedLeague = match.leagueId }
                }
            }
        }
        if (!sports.configured) item("setup") {
            StatusText("Sportmonks-nøkkel mangler. Legg den inn under Innstillinger.")
            Pill(t("Open settings"), onClick = openSettings)
        } else if (shown.isEmpty()) item("status") {
            StatusText(when {
                sports.failed -> t("Could not load matches from Sportmonks.")
                sports.matches == null -> t("Loading matches …")
                else -> "Ingen kamper her akkurat nå."
            })
        }
        val groups = listOf(
            t("Live") to shown.filter { it.live }.sortedBy { it.startsAtEpochSeconds },
            t("Upcoming") to shown.filter { !it.live && !it.finished && it.startsAtEpochSeconds >= now }.sortedBy { it.startsAtEpochSeconds },
            t("Results") to shown.filter { it.finished }.sortedByDescending { it.startsAtEpochSeconds },
        )
        groups.forEachIndexed { index, (title, games) ->
            if (games.isNotEmpty()) item("games-$index") {
                Shelf(title) {
                    items(games, key = { it.id }) { match ->
                        MatchCard(match, Modifier.width(280.dp).aspectRatio(16f / 9f)) { matchDetails = match.id }
                    }
                }
            }
        }
    }
    matches.firstOrNull { it.id == matchDetails }?.let { match ->
        AlertDialog(onDismissRequest = { matchDetails = null }, title = { Text("${match.home} – ${match.away}") },
            text = { Column { Text("${match.league} · ${match.status}"); Stations(sports, match) } },
            confirmButton = { TextButton(onClick = { matchDetails = null }) { Text(t("Close")) } })
    }
}

@Composable
private fun SportFeatured(matches: List<FootballMatch>, onOpen: (FootballMatch) -> Unit ) {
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
                 .onFocusChanged { focused = it.isFocused }.clickable { onOpen(current) }) {
                Image(painterResource(Res.drawable.hero_football), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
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
                        Text(listOf(current.day, current.status).filter(String::isNotBlank).joinToString(" · "), color = Color(0xFFF9F8FF), fontSize = 13.sp)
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


/** Where a match is shown on TV (Sportmonks TV stations for the chosen region). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun Stations(sports: Sports, match: FootballMatch) {
    var stations by remember(match.id, sports.region, sports.international) { mutableStateOf<List<FootballStation>?>(null) }
    LaunchedEffect(match.id, sports.region, sports.international) { stations = sports.stations(match.id).orEmpty() }
    val list = stations
    val uri = androidx.compose.ui.platform.LocalUriHandler.current
    Column(Modifier.padding(start = 12.dp, top = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        when {
            list == null -> Text("Henter TV-kanaler …", color = Color.LightGray, fontSize = 12.sp)
            list.isEmpty() -> Text("Ingen TV-kanaler oppgitt.", color = Color.LightGray, fontSize = 12.sp)
            else -> FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                list.take(8).forEach { st ->
                    val link = providerLink(st.name)
                    TooltipBox(TooltipDefaults.rememberPlainTooltipPositionProvider(),
                        { PlainTooltip { Text(st.name + if (st.local) "" else t(" (international)")) } }, rememberTooltipState()) {
                        Box(Modifier.size(44.dp).clip(RoundedCornerShape(10.dp)).background(SurfaceColor)
                            .then(if (link != null) Modifier.clickable { runCatching { uri.openUri(link) } } else Modifier), contentAlignment = Alignment.Center) {
                            if (st.logo != null) AsyncImage(st.logo, st.name, Modifier.size(30.dp), contentScale = ContentScale.Fit)
                            else Icon(Icons.Outlined.Tv, st.name, tint = Color.White)
                        }
                    }
                }
            }
        }
    }
}

private fun providerLink(name: String): String? {
    val n = name.lowercase()
    return when {
        "tv 2" in n || "tv2" in n -> "https://play.tv2.no/"
        "viaplay" in n -> "https://viaplay.no/"
        "max" == n || "hbo" in n -> "https://play.max.com/"
        "dazn" in n -> "https://www.dazn.com/"
        "prime" in n || "amazon" in n -> "https://www.primevideo.com/"
        "disney" in n -> "https://www.disneyplus.com/"
        "discovery" in n -> "https://www.discoveryplus.com/"
        "sky sport" in n -> "https://www.skysports.com/watch"
        "tnt sports" in n -> "https://www.tntsports.co.uk/"
        "espn" in n -> "https://www.espn.com/watch/"
        "canal+" in n || "canal plus" in n -> "https://www.canalplus.com/"
        else -> "https://www.google.com/search?q=" + no.aura.box.Net.encode(name + " official")
    }
}

@Composable
internal fun MatchCard(match: FootballMatch, modifier: Modifier, onClick: (() -> Unit)? = null) {
    val (source, lit) = rememberHighlight()
    val shape = RoundedCornerShape(10.dp)
    Column(modifier.clip(shape).background(SurfaceColor)
        .border(1.dp, if (lit && onClick != null) Orange else Color(0x33FFFFFF), shape)
        .then(if (onClick != null) Modifier.hoverable(source).clickable(interactionSource = source, indication = LocalIndication.current, onClick = onClick) else Modifier)
        .padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(match.league, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Text(if (match.live || match.finished) match.status else listOf(match.day, match.status).filter { it.isNotBlank() }.joinToString(" "),
                color = if (match.live) Orange else Color.LightGray, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Team(match.home, match.homeLogo, Modifier.weight(1f))
            Text(match.score, fontSize = 22.sp, fontWeight = FontWeight.ExtraBold, modifier = Modifier.padding(horizontal = 10.dp))
            Team(match.away, match.awayLogo, Modifier.weight(1f), end = true)
        }
    }
}

@Composable
private fun Team(name: String, logo: String?, modifier: Modifier, end: Boolean = false) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = if (end) Arrangement.spacedBy(8.dp, Alignment.End) else Arrangement.spacedBy(8.dp)) {
        if (!end && logo != null) AsyncImage(logo, null, Modifier.size(26.dp))
        Text(name, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (end && logo != null) AsyncImage(logo, null, Modifier.size(26.dp))
    }
}

// ---- Alle apper (Android) --------------------------------------------------------

@Composable
internal fun AppsPage(apps: AppCatalog) {
    var list by remember { mutableStateOf<List<AppEntry>?>(null) }
    LaunchedEffect(apps) { list = apps.list() }
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("Alle apper", fontSize = 30.sp, fontWeight = FontWeight.ExtraBold)
        val loaded = list
        if (loaded == null) StatusText("Henter apper …")
        else LazyVerticalGrid(GridCells.Adaptive(112.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp), contentPadding = PaddingValues(bottom = 32.dp)) {
            items(loaded, key = { it.id }) { app ->
                val (source, lit) = rememberHighlight()
                Column(Modifier.clip(RoundedCornerShape(12.dp)).background(if (lit) SurfaceColor else Color.Transparent)
                    .hoverable(source).clickable(onClickLabel = t("Start %s", app.label)) { apps.launch(app.id) }.padding(10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val icon = app.icon
                    if (icon != null) Image(icon, null, Modifier.size(56.dp)) else Icon(Icons.Outlined.Apps, null, Modifier.size(56.dp))
                    Text(app.label, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

// ---- Innstillinger ---------------------------------------------------------------

@Composable
internal fun SettingsPage(platform: AuraPlatform, weather: LocalWeather, sports: Sports, sportsEnabled: Boolean, ampEnabled: Boolean,
    onSportsEnabled: (Boolean) -> Unit, onAmpEnabled: (Boolean) -> Unit, onWeatherChanged: () -> Unit) {
    PageColumn {
        item("title") { Text("Innstillinger", fontSize = 30.sp, fontWeight = FontWeight.ExtraBold) }
        item("modules") {
            SettingsCard(t("Modules")) {
                ModuleSwitch(t("Sports"), sportsEnabled, onSportsEnabled)
                if (platform.extensions != null) ModuleSwitch(t("AuraAmp and music features"), ampEnabled, onAmpEnabled)
            }
        }
        item("language") {
            SettingsCard(t("Language")) {
                Text(t("App language. Movie and series titles and descriptions follow it too."), color = Color.LightGray, fontSize = 13.sp)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Language.entries.forEach { l ->
                        FilterButton(l.native, I18n.language == l) { I18n.language = l; platform.store.put("language", l.code) }
                    }
                }
            }
        }
        item("weather") {
            SettingsCard(t("Weather by the clock")) {
                var city by remember { mutableStateOf(weather.city) }
                Text(if (platform.locationSupported) t("Empty city = the device's location (if allowed), otherwise the time zone's city.")
                    else t("Empty city = the city of the device's time zone."), color = Color.LightGray, fontSize = 13.sp)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(city, { city = it.take(80) }, Modifier.widthIn(max = 360.dp), label = { Text("By") }, singleLine = true)
                    Pill(t("Save")) { weather.city = city; onWeatherChanged() }
                }
                if (platform.locationSupported) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Pill(t("Use device location")) {
                        weather.city = ""
                        if (platform.requestLocationPermission()) onWeatherChanged()
                    }
                    if (weather.city.isBlank()) Text(t("Location is used automatically when permission is allowed."), color = Color.LightGray, fontSize = 12.sp)
                }
                weather.place?.let { Text(t("Showing the weather for: %s", it), fontSize = 13.sp) }
            }
        }
        item("sports") {
            SettingsCard(t("Sports (Sportmonks)")) {
                var key by remember { mutableStateOf("") }
                var saved by remember { mutableStateOf<Boolean?>(null) }
                Text(when {
                    sports.usesOwnKey -> t("Using your own key.")
                    sports.configured -> t("Using the key from the build's local.properties.")
                    else -> t("No key. The Sports page stays empty until a key is added.")
                }, color = Color.LightGray, fontSize = 13.sp)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(key, { key = it.take(120) }, Modifier.widthIn(max = 360.dp), label = { Text("Egen API-nøkkel (tom = fjern)") },
                        singleLine = true, visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation())
                    Pill(t("Save")) { saved = sports.saveKey(key); if (saved == true) key = "" }
                }
                if (saved == false) Text("Ugyldig nøkkel.", color = Orange, fontSize = 13.sp)
                FilterButton(if (sports.international) t("International broadcasters on") else t("International broadcasters off"), sports.international) { sports.toggleInternational() }
                Text("Prioritert TV-region", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    mapOf("NO" to t("Norway"), "SE" to t("Sweden"), "DK" to t("Denmark"), "GB" to t("United Kingdom")).forEach { (code, label) ->
                        FilterButton(label, sports.region == code) { sports.region(code) }
                    }
                }
                FavouriteSearch(t("Leagues shown on the Sports page"), sports.configured, sports.displayLeagues, sports::searchLeagues, sports::toggleDisplayLeague)
                if (sports.hasDisplayLeagueSelection) Pill(t("Show all leagues")) { sports.showAllLeagues() }
                FavouriteSearch(t("Favourite leagues"), sports.configured, sports.favoriteLeagues, sports::searchLeagues, sports::toggleLeague)
                FavouriteSearch(t("Favourite teams"), sports.configured, sports.favoriteTeams, sports::searchTeams, sports::toggleTeam)
            }
        }
        platform.extensions?.let { ext -> item("integrations") { ext.SettingsSections(ampEnabled) } }
        item("services") {
            SettingsCard(t("Services")) {
                Text(if (Catalog.configured) t("TMDB: configured") else t("TMDB: TMDB_READ_TOKEN is missing"), fontSize = 14.sp)
                Text("Vær: Open-Meteo (ingen nøkkel)", fontSize = 14.sp)
            }
        }
        item("about") {
            SettingsCard(t("About this version")) {
                Text(t("AuraBox for %s. Built from AuraOS for Android TV.", t(platform.device.label)), fontSize = 14.sp)
                if (platform.notAvailable.isNotEmpty()) {
                    Text("Ikke med i denne versjonen:", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    platform.notAvailable.forEach { Text("• $it", fontSize = 13.sp, color = Color.LightGray) }
                }
            }
        }
    }
}

@Composable
private fun ModuleSwitch(title: String, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        Text(title, fontSize = 15.sp, fontWeight = FontWeight.Medium)
        androidx.compose.material3.Switch(checked = enabled, onCheckedChange = onChange)
    }
}

@Composable
private fun FavouriteSearch(title: String, configured: Boolean, selected: List<FootballFavourite>,
    search: suspend (String) -> FootballSearchResult, toggle: (FootballFavourite) -> Unit) {
    var query by remember { mutableStateOf("") }
    var result by remember { mutableStateOf<FootballSearchResult?>(null) }
    var loading by remember { mutableStateOf(false) }
    LaunchedEffect(query) {
        val clean = query.trim()
        if (clean.length < 2) { result = null; loading = false; return@LaunchedEffect }
        loading = true; delay(300); result = search(clean); loading = false
    }
    Text(title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    if (selected.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        selected.forEach { f -> Pill("${f.name}  ×", primary = true) { toggle(f) } }
    }
    OutlinedTextField(query, { query = it.take(60) }, Modifier.widthIn(max = 360.dp), label = { Text("Søk") }, singleLine = true)
    val r = result
    when {
        loading -> Text("Søker …", color = Color.LightGray, fontSize = 13.sp)
        query.trim().length >= 2 && !configured -> Text("Sportmonks-nøkkel mangler.", color = Orange, fontSize = 13.sp)
        r != null && r.failed -> Text("Kunne ikke søke hos Sportmonks. Sjekk nøkkelen og abonnementet.", color = Orange, fontSize = 13.sp)
        r != null && r.items.isEmpty() -> Text("Ingen treff. Sportmonks-abonnementet dekker bare noen ligaer, så laget kan mangle der.", color = Color.LightGray, fontSize = 13.sp)
    }
    r?.items.orEmpty().filterNot { x -> selected.any { it.id == x.id } }.take(6).forEach { x ->
        Row(Modifier.widthIn(max = 520.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (x.logo != null) AsyncImage(x.logo, null, Modifier.size(26.dp))
            Text(x.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Pill(t("Add")) { toggle(x) }
        }
    }
}

@Composable
private fun SettingsCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.widthIn(max = 760.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(SurfaceColor).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(title, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        content()
    }
}
