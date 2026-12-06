package no.aura.launcher

import no.aura.box.t

import no.aura.box.I18n
import kotlinx.coroutines.launch

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.focus.focusProperties
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import kotlinx.coroutines.async
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import no.aura.os.v2.tmdb.MediaType
import no.aura.os.v2.tmdb.TmdbTitle

internal fun popularShelfIds(): List<String> =
    listOf("popular_movies", "popular_tv", "latest_movies", "latest_tv")

@Composable
internal fun PopularPage(
    menu: FocusRequester,
    entry: FocusRequester,
    listState: LazyListState,
    liked: Set<String>,
    onLike: (TmdbTitle) -> Unit,
    categoryFocus: FocusRequester,
    onFocused: (FocusRequester, TmdbTitle?) -> Unit,
    onOpen: (TmdbTitle) -> Unit,
) {
    var page by remember { mutableStateOf<EditorialPage?>(null) }
    var genres by remember { mutableStateOf<Map<Int, String>>(emptyMap()) }
    var tvGenres by remember { mutableStateOf<Map<Int, String>>(emptyMap()) }
    var selectedGenreId by remember { mutableIntStateOf(0) }
    var sortMode by remember { mutableIntStateOf(0) }
    val categoryScroll = androidx.compose.foundation.lazy.rememberLazyListState()
    var retry by remember { mutableIntStateOf(0) }
    val profiles = LocalProfiles.current
    LaunchedEffect(retry, I18n.language, profiles?.active) { page = Catalog.popularEditorialPage(profiles) }
    LaunchedEffect(I18n.language) {
        genres = Catalog.genres(MediaType.MOVIE)
        tvGenres = Catalog.genres(MediaType.TV)
    }
    val choices = genreWheel(genres.filterKeys { it < 10759 || it == 10770 }, MediaType.MOVIE, true)
    val activeGenre = choices.firstOrNull { it.id == selectedGenreId }
    var genreShelves by remember(activeGenre?.id, I18n.language, profiles?.active) {
        mutableStateOf<List<EditorialShelf>?>(null)
    }
    LaunchedEffect(activeGenre?.id, I18n.language, profiles?.active) {
        if (activeGenre != null) {
            genreShelves = kotlinx.coroutines.coroutineScope {
                listOf(MediaType.MOVIE, MediaType.TV).flatMap { type ->
                    val id = if (type == MediaType.TV) tvGenreFor(activeGenre.id) else activeGenre.id
                    listOf(false, true).map { latest ->
                        val shelfId = "${type.name.lowercase()}_${if (latest) "new" else "pop"}_${activeGenre.id}"
                        val label = if (type == MediaType.MOVIE) {
                            if (latest) t("New movies") else t("Popular movies")
                        } else {
                            if (latest) t("New series") else t("Popular series")
                        }
                        Triple(shelfId, label, async { titles(Catalog.browse(type, id, latest, profiles)) })
                    }
                }.map { (shelfId, label, deferred) -> EditorialShelf(shelfId, label, deferred.await()) }
            }
        }
    }
    val rawShelves = if (activeGenre == null) page?.shelves else genreShelves
    val visibleShelves = remember(rawShelves, sortMode) {
        rawShelves?.filterIndexed { idx, _ ->
            when (sortMode) {
                1 -> if (activeGenre == null) idx == 0 || idx == 1 else idx % 2 == 0
                2 -> if (activeGenre == null) idx == 2 || idx == 3 else idx % 2 == 1
                else -> true
            }
        }
    }
    val heroItems = if (activeGenre == null) {
        listOfNotNull(page?.hero) + page?.shelves.orEmpty().flatMap { it.items }
    } else {
        genreShelves.orEmpty().flatMap { it.items }.ifEmpty {
            listOfNotNull(page?.hero) + page?.shelves.orEmpty().flatMap { it.items }
        }
    }
    val featured = heroItems.filter { it.backdropPath != null }.distinctBy { it.ref.key }.take(4)
    LazyColumn(
        state = listState,
        verticalArrangement = Arrangement.spacedBy(16.dp),
        contentPadding = PaddingValues(bottom = 28.dp),
    ) {
        item("hero") {
            if (featured.isNotEmpty()) {
                HomeHeroCarousel(featured, tvGenres + genres, menu, entry, { onFocused(it, null) },
                    listState, liked, onLike, categoryFocus, compact = activeGenre != null, onOpen = onOpen)
            } else PageHero(null, t("New & Popular").uppercase(), genres, menu, entry, { onFocused(it, null) }, onOpen,
                listState = listState)
        }
        if (choices.isNotEmpty()) item("genres") {
            androidx.compose.foundation.lazy.LazyRow(state = categoryScroll, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val allChoices = listOf(WheelGenre(0, t("All"))) + choices
                items(allChoices.size) { idx ->
                    val option = allChoices[idx]
                    val focus = if (idx == 0) categoryFocus else remember(option.id) { FocusRequester() }
                    FilterButton(
                        option.name,
                        selected = (activeGenre?.id ?: 0) == option.id,
                        modifier = Modifier
                            .focusRequester(focus)
                            .focusProperties { if (idx == 0) left = menu }
                            .onFocusChanged { if (it.isFocused) onFocused(focus, null) },
                    ) { selectedGenreId = option.id }
                }
            }
        }
        item("sort-tabs") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(0 to t("All"), 1 to t("Trending"), 2 to t("New today")).forEachIndexed { i, (mode, label) ->
                    val focus = remember(mode) { FocusRequester() }
                    FilterButton(
                        label,
                        selected = sortMode == mode,
                        modifier = Modifier
                            .focusRequester(focus)
                            .focusProperties { if (i == 0) left = menu }
                            .onFocusChanged { if (it.isFocused) onFocused(focus, null) },
                    ) { sortMode = mode }
                }
            }
        }
        if (visibleShelves == null) {
            item("loading") {
                Text(if (activeGenre != null) t("Loading %s …", activeGenre.name) else t("Loading …"), color = Color.LightGray)
            }
        } else if (visibleShelves.all { it.items.isEmpty() }) {
            item("empty") {
                Text(t("No titles found."), color = Color.LightGray)
                if (activeGenre == null) Pill(t("Try again")) { retry++ }
            }
        } else {
            visibleShelves.filter { it.items.isNotEmpty() }.forEach { shelf ->
                item("${shelf.id}_$sortMode") {
                    EditorialPosterShelf(shelf, menu, null, { requester, title -> onFocused(requester, title) }, onOpen)
                }
            }
        }
    }
}

@Composable
internal fun ComingSoonPage(
    menu: FocusRequester, entry: FocusRequester, listState: LazyListState, liked: Set<String>,
    onLike: (TmdbTitle) -> Unit, parentCategory: FocusRequester, onFocused: (FocusRequester) -> Unit,
    watchlist: Set<String>, onOpen: (TmdbTitle) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var calendar by remember { mutableStateOf(false) }
    var data by remember { mutableStateOf<Sections?>(null) }
    var genres by remember { mutableStateOf<Map<Int, String>>(emptyMap()) }
    var type by remember { mutableStateOf<MediaType?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    val firstFilter = remember { FocusRequester() }
    val profiles = LocalProfiles.current
    LaunchedEffect(retry, I18n.language, profiles?.active) { data = Catalog.upcoming(profiles) }
    LaunchedEffect(I18n.language) { genres = Catalog.genres(MediaType.TV) + Catalog.genres(MediaType.MOVIE) }
    val today = java.time.LocalDate.now().toString()
    val movies = data?.movies?.let(::titles).orEmpty().filter { it.date.orEmpty() > today }
    val series = data?.series?.let(::titles).orEmpty().filter { it.date.orEmpty() > today }
    val movieHero = movies.filter { it.backdropPath != null || it.posterPath != null }
    val seriesHero = series.filter { it.backdropPath != null || it.posterPath != null }
    val hero = when (type) {
        MediaType.MOVIE -> movieHero.take(4)
        MediaType.TV -> seriesHero.take(4)
        null -> (0..1).flatMap { index -> listOfNotNull(movieHero.getOrNull(index), seriesHero.getOrNull(index)) }
    }
    val shown = (when (type) {
        MediaType.MOVIE -> movies
        MediaType.TV -> series
        null -> movies + series
    }).sortedBy { it.date }
    LazyColumn(state = listState, verticalArrangement = Arrangement.spacedBy(16.dp),
        contentPadding = PaddingValues(bottom = 28.dp)) {
        item("filters") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(null to t("All"), MediaType.MOVIE to t("Movies"), MediaType.TV to t("TV Shows")).forEachIndexed { i, (choice, title) ->
                    FilterButton(title, !calendar && type == choice, modifier = if (i == 0) Modifier.focusRequester(firstFilter)
                        .then(if (calendar || hero.isEmpty()) Modifier.focusRequester(entry) else Modifier)
                        .focusProperties { left = menu; up = parentCategory } else Modifier) { calendar = false; type = choice }
                }
                FilterButton(no.aura.box.t("Release calendar"), calendar) { calendar = true }
            }
        }
        if (calendar) {
            item("release-calendar") {
                no.aura.box.ui.WatchlistReleaseCalendar(watchlist, { profiles?.canWatch(it) != false }, openKey = { key ->
                    scope.launch {
                        val ref = no.aura.os.v2.tmdb.TitleRef.parse(key) ?: return@launch
                        val detail = (Catalog.details(ref) as? no.aura.os.v2.tmdb.TmdbResult.Ok)?.value ?: return@launch
                        if (profiles?.canWatch(detail.certification) != false) {
                            onOpen(TmdbTitle(ref, detail.title, detail.overview, detail.posterPath, detail.backdropPath,
                                detail.date, detail.voteAverage, detail.voteCount, emptyList()))
                        }
                    }
                })
            }
            return@LazyColumn
        }
        if (hero.isNotEmpty()) item("hero") {
            HomeHeroCarousel(hero, genres, menu, entry, onFocused, listState, liked, onLike, firstFilter, onOpen = onOpen)
        }
        if (type != MediaType.TV && movies.isNotEmpty()) item("upcoming-movies") {
            EditorialPosterShelf(EditorialShelf("future-movies", t("Movies"), movies.sortedBy { it.date }), menu, null,
                { requester, _ -> onFocused(requester) }, onOpen)
        }
        if (type != MediaType.MOVIE && series.isNotEmpty()) item("upcoming-series") {
            EditorialPosterShelf(EditorialShelf("future-series", "Serier", series.sortedBy { it.date }), menu, null,
                { requester, _ -> onFocused(requester) }, onOpen)
        }
        if (shown.isEmpty()) item("empty") {
            Text(if (data == null) "Henter kommende titler …" else "Ingen kommende titler tilgjengelig.", color = Color.LightGray)
            if (data != null) Pill(t("Try again")) { data = null; retry++ }
        }
    }
}
