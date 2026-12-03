package no.aura.box.ui

import no.aura.box.t
import no.aura.box.Device
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.focus.onFocusChanged

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.Icon
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.onPreviewKeyEvent
import coil3.compose.AsyncImage
import no.aura.box.Availability
import no.aura.box.Catalog
import no.aura.box.Library
import no.aura.box.LocalPlatform
import no.aura.box.PlatformBackHandler
import no.aura.box.message
import no.aura.os.v2.tmdb.*

/** Runtime as "1 t 52 min". */
internal fun runtimeLabel(minutes: Int): String = if (minutes >= 60) t("%s h %s min", minutes / 60, minutes % 60) else t("%s min", minutes)

/**
 * A title's page: backdrop, facts, overview, trailer, where to watch, seasons and episodes, cast and related titles.
 * The TV app plays from media servers and streams here; this build shows the trailer and where the title streams instead.
 */
@Composable
internal fun TitleDetails(
    item: TmdbTitle,
    library: Library,
    onRelated: (TmdbTitle) -> Unit,
    onClose: () -> Unit,
    allowDetails: ((TmdbDetails) -> Boolean)? = null,
    allowPlayback: Boolean = true,
) {
    val metrics = LocalMetrics.current
    val uri = LocalUriHandler.current
    var details by remember(item.ref) { mutableStateOf<TmdbResult<TmdbDetails>?>(null) }
    var availability by remember(item.ref) { mutableStateOf<Availability?>(null) }
    val extensions = LocalPlatform.current.extensions
    val resumeEpisode = if (allowPlayback) extensions?.resumeEpisode(item.ref) else null
    var episodeChosen by remember(item.ref) { mutableStateOf(false) }
    var selectedSeason by remember(item.ref) { mutableIntStateOf(1) }
    var selectedEpisode by remember(item.ref) { mutableIntStateOf(1) }
    var episodes by remember(item.ref, selectedSeason) { mutableStateOf<TmdbResult<List<TmdbEpisode>>?>(null) }
    var episodePrompt by remember(item.ref) { mutableStateOf<Pair<Int, TmdbEpisode>?>(null) }
    LaunchedEffect(item.ref, resumeEpisode) {
        if (!episodeChosen && resumeEpisode != null) {
            selectedSeason = resumeEpisode.first
            selectedEpisode = resumeEpisode.second
            episodeChosen = true
        }
    }
    LaunchedEffect(item.ref) { details = Catalog.details(item.ref) }
    LaunchedEffect(item.ref, allowDetails == null) { if (allowDetails == null) availability = Catalog.availability(item.ref, "NO") }
    LaunchedEffect(item.ref, selectedSeason, item.ref.type) {
        if (item.ref.type == MediaType.TV) episodes = Catalog.episodes(item.ref, selectedSeason)
    }
    val d = (details as? TmdbResult.Ok)?.value
    PlatformBackHandler(true, onClose)
    if (allowDetails != null && (d == null || !allowDetails(d))) {
        Column(Modifier.padding(metrics.gutter), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Pill(t("Back"), onClick = onClose)
            StatusText(t(if (details == null) "Loading …" else "No child-rated titles are available."))
        }
        return
    }
    val auraProfile = no.aura.box.LocalAuraRemoteProfile.current
    val history = LocalPlatform.current.store

    val device = LocalPlatform.current.device
    val close by rememberUpdatedState(onClose)
    val backGesture = if (device == Device.TV) Modifier else Modifier.pointerInput(item.ref) {
        awaitEachGesture {
            val first = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (first.position.x > 36.dp.toPx()) return@awaitEachGesture
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val pointer = event.changes.firstOrNull { it.id == first.id } ?: break
                val delta = pointer.position - first.position
                if (kotlin.math.abs(delta.y) > 32.dp.toPx()) break
                if (delta.x > 80.dp.toPx()) {
                    pointer.consume()
                    close()
                    break
                }
            } while (pointer.pressed)
        }
    }
    val trackpadBack = if (device != Device.DESKTOP) Modifier else Modifier.pointerInput(item.ref) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.type != PointerEventType.Scroll) continue
                val pointer = event.changes.firstOrNull() ?: continue
                val delta = pointer.scrollDelta
                if (pointer.position.x <= 36.dp.toPx() && delta.x < -kotlin.math.abs(delta.y)) {
                    pointer.consume()
                    close()
                    break
                }
            }
        }
    }
    Box(Modifier.fillMaxSize().then(backGesture).then(trackpadBack).background(Night)) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 36.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            item("top") {
                Box(Modifier.fillMaxWidth().height(metrics.heroHeight + 60.dp)) {
                    AsyncImage(TmdbImages.url(TmdbImages.HERO, d?.backdropPath ?: item.backdropPath ?: item.posterPath), null,
                        Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Night.copy(alpha = .35f), .55f to Night.copy(alpha = .25f), 1f to Night)))
                    Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to Night.copy(alpha = .9f), .6f to Color.Transparent)))
                    Column(Modifier.align(Alignment.BottomStart).padding(horizontal = metrics.gutter).widthIn(max = 720.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(if (item.ref.type == MediaType.MOVIE) "FILM" else "SERIE", color = Orange, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        Text(d?.title ?: item.title, fontSize = if (metrics.compact) 30.sp else 44.sp, fontWeight = FontWeight.ExtraBold, lineHeight = 48.sp)
                        d?.tagline?.let { Text(it, color = Color(0xFFD4DADD), fontSize = 15.sp) }
                        val runtime = d?.runtimeMinutes ?: (episodes as? TmdbResult.Ok)?.value
                            ?.firstOrNull { it.number == selectedEpisode }?.runtimeMinutes
                        val facts = listOfNotNull(
                            runtime?.takeIf { it > 0 }?.let(::runtimeLabel),
                            d?.certification?.takeIf(String::isNotBlank),
                            (d?.date ?: item.date)?.takeIf(String::isNotBlank),
                        ) + d?.genres.orEmpty().take(3)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            facts.forEach { fact ->
                                Text(fact, Modifier.clip(CircleShape).background(Color.Black.copy(alpha = .40f))
                                    .padding(horizontal = 12.dp, vertical = 5.dp), color = Color.White, fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
            if (allowPlayback) extensions?.let { ext ->
                item("watch") {
                    val selected = (episodes as? TmdbResult.Ok)?.value?.firstOrNull { it.number == selectedEpisode }
                    Box(Modifier.padding(horizontal = metrics.gutter)) {
                        ext.WatchActions(
                            item.ref, d?.title ?: item.title, d?.year ?: item.year, d?.seasons,
                            season = selectedSeason.takeIf { item.ref.type == MediaType.TV },
                            episode = selectedEpisode.takeIf { item.ref.type == MediaType.TV },
                            episodeTitle = selected?.name,
                            artwork = d?.posterPath?.let { TmdbImages.url(TmdbImages.DETAIL_POSTER, it) },
                        )
                    }
                }
            }
            item("actions") {
                FlowRow(Modifier.padding(horizontal = metrics.gutter), horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    val trailer = d?.trailerKey
                    if (allowDetails == null && trailer != null) Pill(t("Watch trailer"), Icons.Outlined.PlayArrow) {
                        runCatching { uri.openUri("https://www.youtube.com/watch?v=$trailer") }
                    }
                    val saved = item.ref.key in library.saved
                    Pill(if (saved) t("In My List") else t("My List"), if (saved) Icons.Outlined.Check else Icons.Outlined.Add) {
                        library.toggleSaved(item.ref.key)
                        if (!saved) extensions?.watchlistAdded(item.ref)
                    }
                    val liked = item.ref.key in library.liked
                    Pill(if (liked) t("Liked") else t("Like"), if (liked) Icons.Outlined.Favorite else Icons.Outlined.FavoriteBorder) { library.toggleLiked(item.ref.key) }
                    if (allowDetails == null) d?.imdbId?.let { id -> Pill("IMDb", Icons.Outlined.OpenInNew) { runCatching { uri.openUri("https://www.imdb.com/title/$id/") } } }
                    if (device == Device.TV || allowDetails != null) Pill(t("Back"), Icons.AutoMirrored.Outlined.ArrowBack, onClick = onClose)
                }
            }
            val failure = details as? TmdbResult.Failure
            if (failure != null) item("error") { Text(failure.error.message(), Modifier.padding(horizontal = metrics.gutter), color = Color.LightGray) }
            val overview = d?.overview?.ifBlank { null } ?: item.overview.ifBlank { null }
            if (overview != null) item("overview") {
                Text(overview, Modifier.padding(horizontal = metrics.gutter).widthIn(max = 820.dp), fontSize = 16.sp, lineHeight = 23.sp, color = Color(0xFFE2E7EA))
            }
            availability?.providers?.takeIf { it.isNotEmpty() }?.let { providers ->
                item("where") {
                    Column(Modifier.padding(horizontal = metrics.gutter), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SectionTitle(t("Where to watch (Norway)"))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            providers.take(12).forEach { p ->
                                Row(Modifier.clip(RoundedCornerShape(10.dp)).background(SurfaceColor).padding(8.dp),
                                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    AsyncImage(p.logo, null, Modifier.size(30.dp).clip(RoundedCornerShape(6.dp)))
                                    Column {
                                        Text(p.name, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                        Text(p.offers.distinct().joinToString(", "), fontSize = 11.sp, color = Color.LightGray)
                                    }
                                }
                            }
                        }
                        Text("Kilde: JustWatch via TMDB", fontSize = 11.sp, color = Color.Gray)
                    }
                }
            }
            if (allowPlayback && d != null && d.ref.type == MediaType.TV && (d.seasons ?: 0) > 0) item("seasons") {
                Seasons(d, library, episodes, selectedSeason, selectedEpisode, LocalPlatform.current.hasMouse,
                    onSeason = { episodeChosen = true; selectedSeason = it; selectedEpisode = 1 },
                    onEpisode = { episodeChosen = true; selectedEpisode = it },
                    onTouchPlay = { episodePrompt = selectedSeason to it },
                    onDirectPlay = { ep ->
                        episodeChosen = true
                        selectedEpisode = ep.number
                        extensions?.playEpisode(item.ref, d.title, d.year ?: item.year, selectedSeason,
                            ep.number, ep.name, d.posterPath?.let { path -> TmdbImages.url(TmdbImages.DETAIL_POSTER, path) }, history, syncSimkl = extensions.syncSimklPlayback, auraProfile = auraProfile)
                    })
            }
            if (d != null && d.cast.isNotEmpty()) item("cast") {
                Box(Modifier.padding(horizontal = metrics.gutter)) {
                    Shelf(t("Cast")) {
                        items(d.cast, key = { it.id }) { person ->
                            Column(Modifier.width(96.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                AsyncImage(TmdbImages.url(TmdbImages.PROFILE, person.profilePath), person.name,
                                    Modifier.size(80.dp).clip(CircleShape).background(SurfaceColor), contentScale = ContentScale.Crop)
                                Text(person.name, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(person.role, fontSize = 11.sp, color = Color.LightGray, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
            if (d != null && d.crew.isNotEmpty()) item("crew") {
                Text(d.crew.take(6).joinToString("   ") { "${it.role}: ${it.name}" }, Modifier.padding(horizontal = metrics.gutter),
                    fontSize = 13.sp, color = Color.LightGray)
            }
            if (allowDetails == null && d != null) item("recommended") { Box(Modifier.padding(horizontal = metrics.gutter)) { ContentRow(t("Recommended"), d.recommendations, open = onRelated) } }
            if (allowDetails == null && d != null) item("similar") { Box(Modifier.padding(horizontal = metrics.gutter)) { ContentRow(t("Similar"), d.similar, open = onRelated) } }
        }
        episodePrompt?.let { (seasonNumber, ep) ->
            AlertDialog(
                onDismissRequest = { episodePrompt = null },
                title = { Text(ep.name.ifBlank { "${t("Episode")} ${ep.number}" }) },
                text = { Text("${t("Season %s", seasonNumber)} · ${t("Episode")} ${ep.number}") },
                confirmButton = {
                    TextButton(onClick = {
                        selectedSeason = seasonNumber
                        episodeChosen = true
                        selectedEpisode = ep.number
                        extensions?.playEpisode(item.ref, d?.title ?: item.title, d?.year ?: item.year, seasonNumber,
                            ep.number, ep.name, d?.posterPath?.let { TmdbImages.url(TmdbImages.DETAIL_POSTER, it) }, history, syncSimkl = extensions.syncSimklPlayback, auraProfile = auraProfile)
                        episodePrompt = null
                    }) { Text(t("Play now"), color = Orange) }
                },
                dismissButton = { TextButton(onClick = { episodePrompt = null }) { Text(t("Cancel")) } },
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Seasons(
    d: TmdbDetails,
    library: Library,
    episodes: TmdbResult<List<TmdbEpisode>>?,
    season: Int,
    selectedEpisode: Int,
    hasMouse: Boolean,
    onSeason: (Int) -> Unit,
    onEpisode: (Int) -> Unit,
    onTouchPlay: (TmdbEpisode) -> Unit,
    onDirectPlay: (TmdbEpisode) -> Unit,
) {
    val metrics = LocalMetrics.current
    Column(Modifier.padding(horizontal = metrics.gutter), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionTitle(t("Seasons and episodes"))
        Shelf(t("Seasons")) {
            items((1..(d.seasons ?: 1)).toList(), key = { it }) { n ->
                val shape = RoundedCornerShape(10.dp)
                Column(Modifier.width(126.dp).clickable { onSeason(n) }, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(shape)
                        .background(SurfaceColor).border(2.dp, if (n == season) Orange else Color(0x44FFFFFF), shape)) {
                        AsyncImage(TmdbImages.url(TmdbImages.DETAIL_POSTER, d.seasonPosters[n] ?: d.posterPath), null,
                            Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, Night))))
                        Text(t("Season %s", n), Modifier.align(Alignment.BottomStart).padding(9.dp),
                            color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
        val seasonKeys = (episodes as? TmdbResult.Ok)?.value.orEmpty().map { episodeWatchKey(d.ref, season, it.number) }
        if (seasonKeys.isNotEmpty()) {
            val seen = seasonKeys.all { it in library.watchedEpisodes }
            Pill(t(if (seen) "Mark season as unwatched" else "Mark season as watched"), Icons.Outlined.Check) {
                library.markEpisodes(seasonKeys, !seen)
            }
        }
        var focusedEpisode by remember(season) { mutableStateOf<TmdbEpisode?>(null) }
        when (val e = episodes) {
            null -> Text("Henter episoder …", color = Color.LightGray)
            is TmdbResult.Failure -> Text(e.error.message(), color = Color.LightGray)
            is TmdbResult.Ok -> Shelf(t("Episodes")) {
                items(e.value, key = { it.number }) { ep ->
                    val key = episodeWatchKey(d.ref, season, ep.number)
                    val watched = key in library.watchedEpisodes
                    val shape = RoundedCornerShape(10.dp)
                    Column(Modifier.width(240.dp)
                        .onFocusChanged { if (it.hasFocus) focusedEpisode = ep }
                        .combinedClickable(
                            onClick = { focusedEpisode = ep; if (hasMouse) onEpisode(ep.number) else onTouchPlay(ep) },
                            onDoubleClick = if (hasMouse) ({ onEpisode(ep.number); onDirectPlay(ep) }) else null,
                        )
                        .onPreviewKeyEvent { event ->
                            if (hasMouse && event.type == KeyEventType.KeyDown && event.key == Key.Enter) {
                                onEpisode(ep.number); onDirectPlay(ep); true
                            } else false
                        }
                        .focusable(enabled = hasMouse), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(shape).background(SurfaceColor)
                            .border(2.dp, if (ep.number == selectedEpisode) Orange else Color.Transparent, shape)) {
                            AsyncImage(TmdbImages.url(TmdbImages.STILL, ep.stillPath), null,
                                Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, Night.copy(alpha = .94f)))))
                            Row(Modifier.align(Alignment.TopEnd).padding(7.dp).clip(CircleShape)
                                .background(Color(0xD91A2227)).border(1.dp, if (watched) Orange else Color(0x70FFFFFF), CircleShape)
                                .clickable { library.toggleEpisodeWatched(key) }
                                .padding(horizontal = 9.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                Icon(if (watched) Icons.Outlined.CheckCircle else Icons.Outlined.Check, null,
                                    Modifier.size(14.dp), tint = if (watched) Orange else Color.White)
                                Text(if (watched) t("Watched") else t("Mark as watched"), fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold)
                            }
                            Column(Modifier.align(Alignment.BottomStart).padding(9.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text("${t("Episode")} ${ep.number}${if (watched) " · ✓ ${t("Watched")}" else ""}",
                                    color = Orange, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                Text(ep.name, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        Text(listOfNotNull(ep.airDate, ep.runtimeMinutes?.let(::runtimeLabel)).joinToString(" • "),
                            fontSize = 11.sp, color = Color.LightGray, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        focusedEpisode?.overview?.takeIf(String::isNotBlank)?.let { overview ->
            Text(overview, color = Color.LightGray, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
    }
}

private fun episodeWatchKey(ref: TitleRef, season: Int, episode: Int) = "${ref.key}:s$season:e$episode"
