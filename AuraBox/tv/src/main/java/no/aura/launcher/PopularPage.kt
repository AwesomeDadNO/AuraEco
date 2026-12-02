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
    var retry by remember { mutableIntStateOf(0) }
    val profiles = LocalProfiles.current
    LaunchedEffect(retry, I18n.language, profiles?.active) { page = Catalog.popularEditorialPage(profiles) }
    LaunchedEffect(I18n.language) {
        genres = Catalog.genres(MediaType.MOVIE)
        tvGenres = Catalog.genres(MediaType.TV)
    }
    val featured = (listOfNotNull(page?.hero) + page?.shelves.orEmpty().flatMap { it.items })
        .filter { it.backdropPath != null }.distinctBy { it.ref.key }.take(4)
    LazyColumn(
        state = listState,
        verticalArrangement = Arrangement.spacedBy(16.dp),
        contentPadding = PaddingValues(bottom = 28.dp),
    ) {
        item("hero") {
            if (featured.isNotEmpty()) {
                HomeHeroCarousel(featured, tvGenres + genres, menu, entry, { onFocused(it, null) },
                    listState, liked, onLike, categoryFocus, onOpen = onOpen)
            } else PageHero(null, "POPULÆRT NÅ", genres, menu, entry, { onFocused(it, null) }, onOpen,
                listState = listState)
        }
        page?.shelves.orEmpty().forEach { shelf ->
            item(shelf.id) {
                EditorialPosterShelf(shelf, menu, null, { requester, title -> onFocused(requester, title) }, onOpen)
            }
        }
        if (page != null && page?.shelves.isNullOrEmpty()) item("empty") {
            Text("Kunne ikke laste populært og nytt.", color = Color.LightGray)
            Pill(t("Try again")) { retry++ }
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
