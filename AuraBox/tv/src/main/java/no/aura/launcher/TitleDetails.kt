package no.aura.launcher

import no.aura.box.t

import no.aura.box.I18n

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.focusGroup
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.Icon
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import no.aura.os.v2.mediaserver.ServerPlayback
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import no.aura.os.v2.tmdb.MediaType
import no.aura.os.v2.tmdb.TmdbDetails
import no.aura.os.v2.tmdb.TmdbEpisode
import no.aura.os.v2.tmdb.TmdbImages
import no.aura.os.v2.tmdb.TmdbResult
import no.aura.os.v2.tmdb.TmdbTitle

@Composable
internal fun TitleDetails(
    item: TmdbTitle, settings: PlaybackSettings, resume: ResumeItem?, loved: Boolean, onLove: () -> Unit, saved: Boolean, imported: Boolean, onWatchlist: () -> Unit,
    nav: FocusRequester, primary: FocusRequester, modifier: Modifier,
    onRelated: (TmdbTitle) -> Unit, onClose: () -> Unit, onQueue: (PlaySelection) -> Unit,
    onPlay: (PlaySelection, Pair<ServerMatch, ServerPlayback>?) -> Unit,
) {
    key(item.ref) {
        val context = LocalContext.current
        val profiles = LocalProfiles.current
        val isChild = profiles?.isChild == true
        val videoSourceConnected = settings.videoSourceConnected(item.ref)
        val servers = LocalMediaServers.current
        val serverMatches = rememberServerMatches(item)
        val history = LocalViewingHistory.current
        val watched = history?.watched.orEmpty()
        val listState = rememberLazyListState()
        val scope = rememberCoroutineScope()

        val firstSeason = remember { FocusRequester() }
        val seasonWatched = remember { FocusRequester() }
        val firstEpisode = remember { FocusRequester() }
        var result by remember { mutableStateOf<TmdbResult<TmdbDetails>?>(null) }
        val detail = (result as? TmdbResult.Ok)?.value
        val rating by produceState<String?>(null, detail?.imdbId) { value = tomatoRating(detail?.imdbId) }
        val lastLocal = remember { history?.items?.firstOrNull { it.ref == item.ref } }
        var retry by remember { mutableIntStateOf(0) }
        var availability by remember { mutableStateOf<Availability?>(null) }
        var availabilityLoaded by remember { mutableStateOf(false) }
        var season by remember { mutableIntStateOf(resume?.season ?: lastLocal?.season ?: 1) }
        var selectedEpisode by remember(season) { mutableStateOf<TmdbEpisode?>(null) }
        var episodeResult by remember(season) { mutableStateOf<TmdbResult<List<TmdbEpisode>>?>(null) }
        var episodeRetry by remember(season) { mutableIntStateOf(0) }
        var pendingPlay by remember(resume?.id) { mutableStateOf(resume?.let {
            PlaySelection(item.ref, item.title, it.season, it.episode, it.artwork, it.position, it.progress)
        }) }
        val installed = remember(availability) { installedProviders(context, availability?.providers.orEmpty()) }
        var expandedSynopsis by remember { mutableStateOf(false) }
        var message by remember { mutableStateOf<String?>(null) }
        val episodes = (episodeResult as? TmdbResult.Ok)?.value.orEmpty()
        val seasonCount = detail?.seasons ?: 0
        val episode = selectedEpisode ?: episodes.firstOrNull { season == (resume ?: lastLocal)?.season && it.number == (resume ?: lastLocal)?.episode } ?: episodes.firstOrNull()

        LaunchedEffect(item.ref, retry, I18n.language) { result = Catalog.details(item.ref) }
        LaunchedEffect(item.ref) {
            availability = Catalog.availability(item.ref, "NO")
            availabilityLoaded = true
        }
        LaunchedEffect(item.ref, seasonCount > 0, season, episodeRetry, I18n.language) {
            if (seasonCount > 0) episodeResult = Catalog.episodes(item.ref, season)
        }
        fun launchApp(app: InstalledWatchProvider): Boolean =
            !isChild && runCatching { context.startActivity(app.intent) }.isSuccess

        fun selection(number: Int? = episode?.number): PlaySelection {
            val still = episodes.firstOrNull { it.number == number }?.stillPath ?: detail?.backdropPath ?: item.backdropPath
            return PlaySelection(item.ref, item.title, season.takeIf { number != null }, number,
                artwork = TmdbImages.url(TmdbImages.HERO, still ?: detail?.posterPath ?: item.posterPath))
        }

        fun watchKey(number: Int?) = resumeKey(item.ref, season, number)

        LaunchedEffect(pendingPlay, settings.initialized, videoSourceConnected, availabilityLoaded,
            episode?.number, result, episodeResult, servers?.ready) {
            val requested = pendingPlay ?: return@LaunchedEffect
            if (isChild) {
                if (result == null) return@LaunchedEffect
                if (profiles?.canWatchTitle(detail, item.genreIds) != true) {
                    pendingPlay = null
                    return@LaunchedEffect
                }
            }
            if (!settings.initialized || servers?.ready == false) return@LaunchedEffect
            val target = if (requested.episode == null && item.ref.type == MediaType.TV) selection() else requested
            val needEpisode = item.ref.type == MediaType.TV && target.episode == null
            if (needEpisode && (videoSourceConnected || servers?.accounts?.isNotEmpty() == true) &&
                (result == null || (seasonCount > 0 && episodeResult == null))) return@LaunchedEffect
            val local = if (!needEpisode && servers != null) {
                servers.open(servers.matches(item), target.season, target.episode)
            } else null
            when {
                local != null -> onPlay(target, local)
                videoSourceConnected && !needEpisode -> onPlay(target, null)
                videoSourceConnected -> message = t("No episode is available to play in AuraBox.")
                !availabilityLoaded -> return@LaunchedEffect
                !isChild && installed.any(::launchApp) -> Unit
                else -> message = when {
                    availability == null -> t("Could not check which services offer this title.")
                    installed.isEmpty() -> t("Connect a media server or add a source in AuraStore to watch.")
                    else -> t("Could not open an available service.")
                }
            }
            pendingPlay = null
        }

        androidx.activity.compose.BackHandler(onBack = onClose)
        if (profiles?.canWatchTitle(detail, item.genreIds) == false) {
            Box(modifier.fillMaxWidth().background(Night), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(if (result == null) t("Checking age rating …") else t("This title is unavailable for this profile."))
                    Pill(t("Back"), modifier = Modifier.focusRequester(primary), onClick = onClose)
                    LaunchedEffect(Unit) { withFrameNanos { }; runCatching { primary.requestFocus() } }
                }
            }
        } else {
            val related by produceState(emptyList<TmdbTitle>(), detail, isChild) {
                val candidates = (detail?.recommendations.orEmpty() + detail?.similar.orEmpty())
                    .distinctBy { it.ref }.filter { it.ref != item.ref }
                value = Catalog.allowedForProfile(candidates, profiles)
            }
            Box(modifier.fillMaxWidth()) {
                val backdrop = detail?.backdropPath ?: item.backdropPath
                AsyncImage(TmdbImages.url(TmdbImages.HERO, backdrop), null,
                    Modifier.align(Alignment.TopEnd).fillMaxWidth().height(440.dp),
                    contentScale = ContentScale.Crop)
                Box(Modifier.fillMaxWidth().height(440.dp)
                    .background(Brush.horizontalGradient(listOf(Night, Night.copy(alpha = .65f), Color.Transparent)))
                    .background(Brush.verticalGradient(0f to Color.Transparent, .45f to Color.Transparent, 1f to Night)))
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 66.dp, bottom = 40.dp),
                    verticalArrangement = Arrangement.spacedBy(17.dp),
                ) {
                        item("hero") {
                            Row(Modifier.focusGroup(),
                                horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
                                val poster = detail?.posterPath ?: item.posterPath
                                if (poster != null) AsyncImage(TmdbImages.url(TmdbImages.DETAIL_POSTER, poster), null,
                                    Modifier.width(145.dp).aspectRatio(2f / 3f).clip(RoundedCornerShape(10.dp)),
                                    contentScale = ContentScale.Crop)
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Text(detail?.title ?: item.title, fontSize = 44.sp, lineHeight = 47.sp, fontWeight = FontWeight.ExtraBold,
                                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp),
                                        verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                        listOfNotNull(
                                            detail?.runtimeMinutes?.takeIf { it > 0 }?.let { if (it >= 60) "${it / 60} t ${it % 60} min" else "$it min" },
                                            detail?.certification?.takeIf(String::isNotBlank),
                                            detail?.date ?: item.date,
                                        ).plus(detail?.genres.orEmpty().take(4)).forEach { DetailTag(it) }
                                    }
                                    rating?.let { Text("Rotten Tomatoes $it", color = Color.LightGray) }
                                    val synopsis = detail?.overview ?: item.overview
                                    if (synopsis.isNotBlank()) Text(synopsis, maxLines = if (expandedSynopsis) Int.MAX_VALUE else 3,
                                        overflow = TextOverflow.Ellipsis, color = Color(0xFFE2E6EA))
                                    val episodeKey = watchKey(episode?.number)
                                    val savedPosition = history?.items?.firstOrNull { it.episodeKey == episodeKey }
                                    val preferredServer by produceState<String?>(null, serverMatches, season, episode?.number) {
                                        value = null
                                        value = serverMatches.firstOrNull {
                                            servers?.playableMatch(it, season, episode?.number) == true
                                        }?.account?.kind?.title
                                    }
                                    Row(Modifier.focusGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                        val label = when {
                                            savedPosition != null && episode != null -> "${t("Continue watching")} S${season}E${episode.number}"
                                            savedPosition != null -> t("Continue watching")
                                            preferredServer != null -> t("Play from %s", preferredServer.orEmpty())
                                            episode != null -> "Spill av S${season}E${episode.number}"
                                            else -> t("Play")
                                        }
                                        val watchApp = installed.firstOrNull().takeUnless { isChild || savedPosition != null }
                                        fun playInAuraBox() {
                                            val target = selection()
                                            pendingPlay = savedPosition?.let {
                                                target.copy(startMs = it.position, startFraction = it.progress)
                                            } ?: target
                                        }

                                        DetailPlay(
                                            label = if (watchApp == null) label else t("Open app:"),
                                            modifier = Modifier.focusRequester(primary).focusProperties {
                                                left = nav
                                                if (seasonCount > 0) down = firstSeason
                                            },
                                            server = preferredServer.takeIf { watchApp == null },
                                            provider = watchApp?.provider,
                                        ) {
                                            if (watchApp == null) playInAuraBox()
                                            else if (!launchApp(watchApp)) message = t("Could not open an available service.")
                                        }
                                        if (watchApp != null && (preferredServer != null || videoSourceConnected)) {
                                            DetailPlay(
                                                label = if (preferredServer != null || savedPosition != null) label else t("Watch now"),
                                                modifier = Modifier,
                                                server = preferredServer,
                                                primary = false,
                                                open = ::playInAuraBox,
                                            )
                                        }
                                        if ((item.ref.type == MediaType.MOVIE || episode != null) &&
                                            (!isChild || profiles?.canWatchTitle(detail, item.genreIds) == true)) {
                                            DetailAction(Icons.Outlined.PlaylistAdd, t("Add to queue")) { onQueue(selection()) }
                                        }
                                        if (item.ref.type == MediaType.MOVIE || episode != null) {
                                            val seen = episodeKey in watched
                                            DetailAction(Icons.Outlined.Check, if (seen) "Merk som usett" else "Merk som sett", seen) {
                                                history?.mark(episodeKey, !seen)
                                            }
                                        }
                                        DetailAction(if (loved) Icons.Outlined.Favorite else Icons.Outlined.FavoriteBorder,
                                            if (loved) "Fjern liker" else "Liker", loved, open = onLove)
                                        DetailAction(if (saved || imported) Icons.Outlined.Bookmark else Icons.Outlined.BookmarkBorder,
                                            if (saved) "Fjern fra Min liste" else "Lagre i Min liste", saved || imported, open = onWatchlist)
                                        detail?.trailerKey?.takeUnless { isChild }?.let { trailer ->
                                            DetailAction(Icons.Outlined.SmartDisplay, "Trailer") {
                                                val intent = Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://www.youtube.com/watch?v=$trailer"))
                                                if (runCatching { context.startActivity(intent) }.isFailure) message = "Fant ingen app som kan åpne traileren."
                                            }
                                        }
                                        if (synopsis.isNotBlank()) DetailAction(Icons.Outlined.Info,
                                            if (expandedSynopsis) "Vis mindre" else "Vis hele beskrivelsen", expandedSynopsis) {
                                            expandedSynopsis = !expandedSynopsis
                                        }
                                    }
                                    if (pendingPlay != null) Text(t("Finding a playback source …"), color = Color.LightGray)
                                    ServerBadges(serverMatches)
                                    (result as? TmdbResult.Failure)?.let { failure ->
                                        Text(failure.error.message(), color = Color.LightGray)
                                        Pill(t("Reload details")) { retry++ }
                                    }
                                }
                            }
                        }
                        if (seasonCount > 0) {
                            item("seasons") {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    DetailHeading("Sesonger")
                                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        items((1..seasonCount).toList(), key = { it }) { number ->
                                            val modifier = if (number == 1) Modifier.focusRequester(firstSeason) else Modifier
                                            SeasonTile(number, detail?.seasonPosters?.get(number) ?: detail?.posterPath, number == season,
                                                modifier = modifier.focusProperties {
                                                    up = primary
                                                    if (episodes.isNotEmpty()) down = if (history != null) seasonWatched else firstEpisode
                                                }) { season = number }
                                        }
                                    }
                                }
                            }
                            item("episodes") {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        verticalAlignment = Alignment.CenterVertically) {
                                        DetailHeading("Episoder")
                                        if (episodes.isNotEmpty() && history != null) {
                                            val keys = episodes.map { watchKey(it.number) }
                                            val allSeen = keys.all { it in watched }
                                            Pill(t(if (allSeen) "Mark season as unwatched" else "Mark season as watched"),
                                                modifier = Modifier.focusRequester(seasonWatched).focusProperties {
                                                    up = firstSeason
                                                    down = firstEpisode
                                                }) {
                                                history.mark(keys, !allSeen)
                                            }
                                        }
                                    }
                                    if (episodes.isEmpty()) {
                                        val failure = episodeResult as? TmdbResult.Failure
                                        Text(failure?.error?.message() ?: if (episodeResult == null) "Henter episoder …" else "Ingen episoder funnet.")
                                        if (failure != null) Pill(t("Try again")) { episodeRetry++ }
                                    } else key(season) {
                                        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                            items(episodes, key = { it.number }) { entry ->
                                                val modifier = if (entry.number == episodes.first().number) Modifier.focusRequester(firstEpisode) else Modifier
                                                EpisodeTile(entry, modifier.focusProperties {
                                                    up = if (history != null) seasonWatched else firstSeason
                                                    if (entry.number == episodes.first().number) left = nav
                                                }, watched = watchKey(entry.number) in watched, onFocused = { selectedEpisode = entry }) {
                                                    selectedEpisode = entry
                                                    pendingPlay = selection(entry.number)
                                                }
                                            }
                                        }
                                        selectedEpisode?.overview?.takeIf(String::isNotBlank)?.let { overview ->
                                            Text(overview, color = Color.LightGray, maxLines = 3, overflow = TextOverflow.Ellipsis)
                                        }
                                    }
                                }
                            }
                        }
                        if (!isChild) item("availability") {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                DetailHeading("Hvor kan jeg se den?")
                                val providers = availability?.providers.orEmpty()
                                if (providers.isNotEmpty()) {
                                    Text("Norge · Tilgjengelighetsdata fra JustWatch via TMDB", color = Color.LightGray, fontSize = 12.sp)
                                    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        items(providers, key = { it.id }) { provider ->
                                            val app = installed.firstOrNull { it.provider.id == provider.id }
                                            ProviderTile(provider, if (app == null) null else { {
                                                if (!launchApp(app)) message = "Kunne ikke åpne ${provider.name}."
                                            } })
                                        }
                                    }
                                } else Text(
                                    if (!availabilityLoaded) "Sjekker tilgjengelighet …"
                                    else if (availability == null) "Kunne ikke sjekke tilgjengelighet."
                                    else "Ingen leverandører oppført for Norge.",
                                    color = Color.LightGray,
                                )
                            }
                        }
                        val cast = detail?.cast.orEmpty()
                        if (cast.isNotEmpty()) item("cast") {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                DetailHeading("Medvirkende")
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    items(cast, key = { it.id }) { person ->
                                        var focused by remember { mutableStateOf(false) }
                                        val shape = RoundedCornerShape(8.dp)
                                        Column(Modifier.width(98.dp).onFocusChanged { focused = it.isFocused }.focusable()
                                            .border(1.dp, if (focused) Orange else Color.Transparent, shape).padding(4.dp),
                                            horizontalAlignment = Alignment.CenterHorizontally) {
                                            AsyncImage(TmdbImages.url(TmdbImages.PROFILE, person.profilePath), null,
                                                Modifier.size(66.dp).clip(CircleShape).background(SurfaceColor),
                                                contentScale = ContentScale.Crop)
                                            Text(person.name, fontWeight = FontWeight.Bold, fontSize = 12.sp, maxLines = 2)
                                            Text(person.role, color = Color.LightGray, fontSize = 11.sp, maxLines = 2)
                                        }
                                    }
                                }
                            }
                        }
                        if (related.isNotEmpty()) item("related") {
                            ContentRow(t("Similar titles"), related, nav, null, { _, _ -> }, portrait = true, open = onRelated)
                        }
                    }
                }
            LaunchedEffect(Unit) { withFrameNanos { }; runCatching { primary.requestFocus() } }
            message?.let { text ->
                AlertDialog(onDismissRequest = { message = null }, title = { Text(t("Playback")) },
                    text = { Text(text) }, confirmButton = { Pill(t("Close")) { message = null } })
            }
        }
    }
}

@Composable
private fun SeasonTile(number: Int, poster: String?, selected: Boolean, modifier: Modifier, select: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(10.dp)
    Box(modifier.width(88.dp).aspectRatio(2f / 3f).clip(shape).background(SurfaceColor)
        .border(if (focused || selected) 2.dp else 1.dp, if (focused || selected) Orange else Color(0x3FFFFFFF), shape)
        .onFocusChanged { focused = it.isFocused }.clickable(onClick = select), contentAlignment = Alignment.BottomStart) {
        AsyncImage(TmdbImages.url(TmdbImages.DETAIL_POSTER, poster), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, Night))))
        Text(t("Season %s", number), Modifier.padding(8.dp), fontSize = 12.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun DetailTag(text: String) {
    Text(text, Modifier.background(Color(0x300E171C), RoundedCornerShape(5.dp))
        .padding(horizontal = 7.dp, vertical = 3.dp), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
}

@Composable
private fun DetailPlay(
    label: String, modifier: Modifier, server: String? = null, provider: WatchProvider? = null,
    primary: Boolean = true, open: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    var logoFailed by remember(provider?.logo) { mutableStateOf(false) }
    val ink = if (primary) Night else Color.White
    Row(modifier.height(37.dp).clip(CircleShape)
        .then(if (primary) Modifier.background(Brush.horizontalGradient(listOf(Color(0xFFFF9742), Color(0xFFFF761C))))
            else Modifier.background(SurfaceColor))
        .border(2.dp, if (focused) { if (primary) Night else Orange } else Color.Transparent, CircleShape)
        .onFocusChanged { focused = it.isFocused }.clickable(onClick = open)
        .padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        val logo = no.aura.box.mediaServerLogo(server)
        if (logo != null) Icon(logo, null, Modifier.size(18.dp), tint = Color.Unspecified)
        else if (provider == null) Icon(Icons.Outlined.PlayArrow, null, Modifier.size(18.dp), tint = ink)
        val showProviderLogo = provider?.logo != null && !logoFailed
        val caption = if (provider != null && !showProviderLogo) "$label ${provider.name}" else label
        Text(caption, color = ink, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        if (provider != null && showProviderLogo) {
            AsyncImage(
                model = provider.logo,
                contentDescription = provider.name,
                modifier = Modifier.size(25.dp).clip(RoundedCornerShape(5.dp)),
                onError = { logoFailed = true },
            )
        }
    }
}

@Composable
private fun DetailAction(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, active: Boolean = false, modifier: Modifier = Modifier, open: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Box(modifier.size(37.dp).clip(CircleShape).background(Color(0x58435460))
        .border(2.dp, if (focused) Orange else Color.Transparent, CircleShape)
        .onFocusChanged { focused = it.isFocused }.clickable(onClickLabel = label, onClick = open),
        contentAlignment = Alignment.Center) {
        Icon(icon, label, Modifier.size(19.dp), tint = if (active || focused) Orange else Color.White)
    }
}

@Composable
private fun DetailHeading(label: String) {
    Text(label, fontSize = 22.sp, fontWeight = FontWeight.Bold)
}

@Composable
private fun EpisodeTile(episode: TmdbEpisode, modifier: Modifier, watched: Boolean, onFocused: () -> Unit, onOpen: () -> Unit) {
    val shape = RoundedCornerShape(10.dp)
    var focused by remember { mutableStateOf(false) }
    Box(modifier.width(184.dp).aspectRatio(16f / 9f).clip(shape).background(SurfaceColor)
        .onFocusChanged { focused = it.isFocused; if (it.isFocused) onFocused() }
        .clickable(onClick = onOpen)
        .border(2.dp, if (focused) Orange else Color.Transparent, shape),
        contentAlignment = Alignment.BottomStart) {
        AsyncImage(TmdbImages.url(TmdbImages.STILL, episode.stillPath), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, Night))))
        Column(Modifier.padding(8.dp)) {
            Text("Episode ${episode.number}${if (watched) " · ✓ Sett" else ""}", color = Orange, fontSize = 11.sp)
            Text(episode.name, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            episode.airDate?.takeIf(String::isNotBlank)?.let { date ->
                Text(if (date > java.time.LocalDate.now().toString()) "${t("Coming soon")} · $date" else date,
                    color = Color.LightGray, fontSize = 11.sp, maxLines = 1)
            }
        }
    }
}

@Composable
private fun ProviderTile(provider: WatchProvider, open: (() -> Unit)?) {
    val shape = RoundedCornerShape(10.dp)
    var focused by remember { mutableStateOf(false) }
    val action = if (open == null) Modifier.focusable() else Modifier.clickable(onClick = open)
    Row(Modifier.clip(shape).background(SurfaceColor).onFocusChanged { focused = it.isFocused }.then(action)
        .border(2.dp, if (focused) Orange else Color.Transparent, shape).padding(7.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        AsyncImage(provider.logo, null, Modifier.size(34.dp).clip(shape))
        Column {
            Text(provider.name, fontWeight = FontWeight.Bold)
            val status = if (open == null) provider.offers else provider.offers + "Installert"
            Text(status.joinToString(" · "), color = Color.LightGray, fontSize = 11.sp)
        }
    }
}

private data class InstalledWatchProvider(val provider: WatchProvider, val intent: Intent)

private fun installedProviders(context: Context, providers: List<WatchProvider>): List<InstalledWatchProvider> {
    val manager = context.packageManager
    val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
    val apps = manager.queryIntentActivities(launcher, 0)
    fun normalized(name: String) = name.lowercase(java.util.Locale.ROOT).filter { it.isLetterOrDigit() || it == '+' }
    return providers.mapNotNull { provider ->
        val packages = when (provider.id) {
            8 -> listOf("com.netflix.ninja")
            9, 119 -> listOf("com.amazon.amazonvideo.livingroom")
            337 -> listOf("com.disney.disneyplus")
            1899, 384 -> listOf("com.wbd.stream")
            350 -> listOf("com.apple.atve.androidtv.appletv")
            else -> emptyList()
        }
        val labelPackages = apps.filter { normalized(it.loadLabel(manager).toString()) == normalized(provider.name) }
            .map { it.activityInfo.packageName }
        (packages + labelPackages).firstNotNullOfOrNull { manager.getLeanbackLaunchIntentForPackage(it) }
            ?.let { InstalledWatchProvider(provider, it) }
    }
}
