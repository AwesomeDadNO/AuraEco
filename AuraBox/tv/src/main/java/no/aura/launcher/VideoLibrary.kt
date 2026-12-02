package no.aura.launcher

import no.aura.box.t

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.lazy.LazyListState
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.withPermit
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import no.aura.os.v2.tmdb.MediaType
import no.aura.os.v2.tmdb.TmdbPage
import no.aura.os.v2.tmdb.TmdbResult
import no.aura.os.v2.tmdb.TmdbTitle

internal enum class WatchlistFilter { ALL, MOVIES, TV }

internal fun filterWatchlistKeys(keys: Set<String>, filter: WatchlistFilter): Set<String> = keys
    .mapNotNull { key -> no.aura.os.v2.tmdb.TitleRef.parse(key)?.let { key to it.type } }
    .filter { (_, type) -> when (filter) {
        WatchlistFilter.ALL -> true
        WatchlistFilter.MOVIES -> type == MediaType.MOVIE
        WatchlistFilter.TV -> type == MediaType.TV
    } }
    .mapTo(linkedSetOf()) { it.first }

@Composable
internal fun VideoLibrary(
    menu: FocusRequester,
    entry: FocusRequester,
    listState: LazyListState,
    fixedType: MediaType? = null,
    animeEnabled: Boolean = true,
    continueItems: List<ResumeItem> = emptyList(),
    serverItems: List<TmdbTitle> = emptyList(),
    liked: Set<String> = emptySet(),
    onLike: (TmdbTitle) -> Unit = {},
    categoryFocus: FocusRequester? = null,
    onFocused: (FocusRequester, TmdbTitle?) -> Unit,
    onOpen: (TmdbTitle) -> Unit,
) {
    val profiles = LocalProfiles.current
    val type = fixedType ?: MediaType.MOVIE
    val mediaContinue = remember(continueItems, type) { selectMediaContinue(continueItems, type) }
    var continueTitles by remember(type, mediaContinue) { mutableStateOf<List<TmdbTitle>>(emptyList()) }
    var page by remember(type, mediaContinue, serverItems) { mutableStateOf<EditorialPage?>(null) }
    var genres by remember(type) { mutableStateOf<Map<Int, String>>(emptyMap()) }
    var openGenre by remember(type) { mutableStateOf<WheelGenre?>(null) }
    var returnGenre by remember(type) { mutableStateOf<Int?>(null) }
    val wheelState = androidx.compose.foundation.lazy.rememberLazyListState()
    var retry by remember { mutableIntStateOf(0) }
    LaunchedEffect(type, mediaContinue, serverItems, retry) {
        continueTitles = kotlinx.coroutines.coroutineScope {
            mediaContinue.map { item -> async { resumeTitle(item) } }.mapNotNull { it.await() }
        }
        page = Catalog.mediaEditorialPage(type, continueTitles, serverItems, profiles)
    }
    LaunchedEffect(type) { genres = Catalog.genres(type) }
    openGenre?.let { genre ->
        GenreBrowse(genre, listOf(type), menu, entry, { onFocused(it, null) }, onBack = { returnGenre = genre.id; openGenre = null }, onOpen = onOpen)
        return
    }
    // One fixed hero: Aura Recommended number one for this page's kind.
    val hero = page?.hero
    LazyColumn(state = listState, verticalArrangement = Arrangement.spacedBy(16.dp), contentPadding = PaddingValues(bottom = 28.dp)) {
        val featured = (listOfNotNull(hero) + page?.shelves.orEmpty()
            .filter { it.layout == EditorialShelfLayout.POSTER }.flatMap { it.items })
            .filter { it.backdropPath != null }.distinctBy { it.ref.key }.take(4)
        item("hero") {
            if (fixedType != null && categoryFocus != null && featured.isNotEmpty()) {
                HomeHeroCarousel(featured, genres, menu, entry, { onFocused(it, null) }, listState, liked, onLike, categoryFocus, onOpen = onOpen)
            } else PageHero(hero, "AURA RECOMMENDED", genres, menu, entry, { onFocused(it, hero) }, onOpen, listState = listState)
        }
        item("genres") {
            if (fixedType != null) {
                val choices = genreWheel(genres, type, animeEnabled)
                androidx.compose.foundation.lazy.LazyRow(state = wheelState, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(choices.size) { index ->
                        val genre = choices[index]
                        val focus = remember(genre.id) { FocusRequester() }
                        if (returnGenre == genre.id) LaunchedEffect(genre.id) {
                            withFrameNanos { }
                            runCatching { focus.requestFocus() }
                            returnGenre = null
                        }
                        FilterButton(genre.name, selected = false, modifier = Modifier.focusRequester(focus)
                            .focusProperties { if (index == 0) left = menu }
                            .onFocusChanged { if (it.isFocused) onFocused(focus, null) }) { openGenre = genre }
                    }
                }
            } else GenreWheel(genreWheel(genres, type, animeEnabled), menu, { onFocused(it, null) }, wheelState, returnGenre, { returnGenre = null }) { openGenre = it }
        }
        // The genre wheel replaces the old row of genre cards.
        page?.shelves.orEmpty().filter { it.layout != EditorialShelfLayout.GENRE }.forEach { shelf ->
            item(shelf.id) {
                val focused: (FocusRequester, TmdbTitle) -> Unit = { requester, title -> onFocused(requester, title) }
                when (shelf.layout) {
                    EditorialShelfLayout.LANDSCAPE -> EditorialLandscapeShelf(shelf, menu, null, focused, onOpen)
                    else -> EditorialPosterShelf(shelf, menu, null, focused, onOpen)
                }
            }
        }
        if (page != null && page?.shelves.isNullOrEmpty()) item("empty") {
            Text("Kunne ikke laste ${if (type == MediaType.MOVIE) "filmer" else "TV-serier"}.", color = Color.LightGray)
            Pill(t("Try again")) { retry++ }
        }
    }
}

@Composable
internal fun WatchlistPage(
    saved: Set<String>, isLikes: Boolean, menu: FocusRequester, entry: FocusRequester,
    genres: Map<Int, String>, liked: Set<String>, onLike: (TmdbTitle) -> Unit, categoryFocus: FocusRequester,
    onFocused: (FocusRequester) -> Unit, onBrowse: () -> Unit,
    continueItems: List<ResumeItem>, onResume: (ResumeItem) -> Unit, sync: (() -> Unit)? = null, onOpen: (TmdbTitle) -> Unit,
) {
    val profiles = LocalProfiles.current
    var filter by rememberSaveable { mutableStateOf(WatchlistFilter.ALL) }
    val filteredSaved = remember(saved, filter, isLikes) { if (isLikes) filterWatchlistKeys(saved, filter) else saved.toList() }
    var limit by remember(filteredSaved, isLikes) { mutableIntStateOf(14) }
    val resolved = remember(saved, isLikes) { mutableStateMapOf<String, TmdbTitle?>() }
    val visibleKeys = remember(filteredSaved, limit) { if (isLikes) filteredSaved.take(limit) else filteredSaved }
    LaunchedEffect(visibleKeys) {
        // Four lookups at a time instead of one after another: a list of 14
        // titles loads in about a quarter of the time.
        val slots = kotlinx.coroutines.sync.Semaphore(4)
        kotlinx.coroutines.coroutineScope {
            for (key in visibleKeys) {
                if (resolved.containsKey(key)) continue
                launch {
                    val ref = no.aura.os.v2.tmdb.TitleRef.parse(key)
                    val detail = ref?.let { slots.withPermit { (Catalog.details(it) as? TmdbResult.Ok)?.value } }
                    resolved[key] = if (ref != null && detail != null && profiles?.canWatchTitle(detail) != false) {
                        TmdbTitle(ref, detail.title, detail.overview, detail.posterPath, detail.backdropPath,
                            detail.date, detail.voteAverage, detail.voteCount, emptyList())
                    } else null
                }
            }
        }
    }
    val loaded = visibleKeys.mapNotNull(resolved::get)
    val loading = visibleKeys.any { !resolved.containsKey(it) }
    val featured = loaded.filter { isLikes && it.backdropPath != null }.take(4)
    val canFocus = if (isLikes) loaded.isNotEmpty() || !loading else !loading
    LaunchedEffect(canFocus) {
        if (canFocus) { withFrameNanos { }; runCatching { entry.requestFocus() } }
    }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (featured.isNotEmpty()) item("featured") {
            HomeHeroCarousel(featured, genres, menu, entry, onFocused, liked = liked,
                onLike = onLike, categoryFocus = categoryFocus, onOpen = onOpen)
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(if (isLikes) t("Liked") else t("My List"), fontSize = 34.sp, fontWeight = FontWeight.ExtraBold)
                if (sync != null) Pill(t("Sync now"), onClick = sync)
            }
        }
        if (isLikes) item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterButton(t("All"), filter == WatchlistFilter.ALL, modifier = Modifier.then(if (featured.isEmpty()) Modifier.focusRequester(entry) else Modifier).focusProperties { left = menu }) { filter = WatchlistFilter.ALL }
                FilterButton(t("Movies"), filter == WatchlistFilter.MOVIES) { filter = WatchlistFilter.MOVIES }
                FilterButton(t("TV Shows"), filter == WatchlistFilter.TV) { filter = WatchlistFilter.TV }
            }
        }
        if (loaded.isEmpty()) item {
            Text(when {
                loading -> "Henter Min liste …"
                filteredSaved.isEmpty() && saved.isNotEmpty() -> "Ingen titler i dette filteret."
                saved.isEmpty() -> if (isLikes) "Filmer og serier du liker, vises her." else "Legg til en film eller serie fra detaljsiden."
                else -> "Kunne ikke laste de lagrede titlene."
            }, color = Color.LightGray)
            if (!loading && visibleKeys.size == filteredSaved.size) Pill(t("Explore movies and TV shows"),
                modifier = if (isLikes) Modifier else Modifier.focusRequester(entry).focusProperties { left = menu }, onClick = onBrowse)
        } else if (!isLikes) {
            val (movies, series) = loaded.partition { it.ref.type == MediaType.MOVIE }
            val rows = listOf(t("My List") to listOf(no.aura.box.mixedWatchlist(movies, series)),
                t("Movies") to movies.chunked(25), t("TV Shows") to series.chunked(25))
            rows.forEach { (label, batches) ->
                batches.forEachIndexed { index, batch ->
                    item {
                        ContentRow(if (index == 0 && label != t("My List")) label else "", batch, menu,
                            if (label == t("My List")) entry else null,
                            { requester, _ -> onFocused(requester) }, portrait = true, open = onOpen)
                    }
                }
            }
        } else loaded.chunked(7).forEach { batch ->
            item {
                ContentRow("", batch, menu, null,
                    { requester, _ -> onFocused(requester) }, portrait = true, open = onOpen)
            }
        }
        if (continueItems.isNotEmpty()) item("continue-watching") {
            ContinueRow(continueItems, menu, onFocused, onResume)
        }
        if (visibleKeys.size < filteredSaved.size) item {
            Pill(t("Show more"), modifier = Modifier
                .then(if (loaded.isEmpty()) Modifier.focusRequester(entry) else Modifier)
                .focusProperties { left = menu }) { limit += 14 }
        }
    }
}
