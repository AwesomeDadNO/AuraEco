package no.aura.launcher

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.core.content.edit
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import no.aura.box.SharedAuraAmp
import no.aura.box.SharedAuraAmpSidebar
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import no.aura.box.ReleaseNotificationBell
import no.aura.box.I18n
import no.aura.box.t
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import coil.compose.AsyncImage
import no.aura.os.v2.tmdb.MediaType
import no.aura.os.v2.tmdb.TitleRef
import no.aura.os.v2.tmdb.TmdbImages
import no.aura.os.v2.tmdb.TmdbResult
import no.aura.os.v2.tmdb.TmdbTitle

class MainActivity : ComponentActivity() {
    private var resumeCount by mutableIntStateOf(0)

    private var homeRequest by mutableIntStateOf(0)
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.hasCategory(Intent.CATEGORY_HOME)) homeRequest++
    }

    private var interaction by mutableIntStateOf(0)
    override fun onUserInteraction() {
        super.onUserInteraction()
        interaction++
    }

    override fun onResume() {
        super.onResume()
        resumeCount++
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        no.aura.os.v2.tmdb.UrlConnectionTmdbHttp.DiskCache.dir = java.io.File(cacheDir, "tmdb")
        setContent {
            TvViewport {
                MaterialTheme(colorScheme = darkColorScheme(primary = Orange),
                        typography = Typography().let { defaults ->
                            val family = FontFamily(
                                Font(R.font.poppins_regular, FontWeight.Normal),
                                Font(R.font.poppins_semibold, FontWeight.SemiBold),
                                Font(R.font.poppins_bold, FontWeight.Bold),
                            )
                            defaults.copy(bodyLarge = defaults.bodyLarge.copy(fontFamily = family))
                        }) {
                    val context = LocalContext.current
                    val musicPlatform = remember(context.applicationContext) { TvMusicPlatform(context.applicationContext) }
                    val servers = remember(context) { MediaServers(context) }
                    val simkl = remember(context) { Simkl(context) }
                    val profiles = remember(context) { Profiles(context) }
                    val amp = remember(context) { AmpConnections(context.applicationContext, profiles) }
                    val amc = remember(context) { AmcConnection(context.applicationContext) }
                    val auraCore = remember(context) { createAuraCore(context.applicationContext) }
                    val sports = remember(context) { FootballSettings(context.applicationContext) }
                    val modules = remember(context) { ModuleSettings(context.applicationContext) }
                    musicPlatform.extensions.Startup(modules.flags.amp && profiles.active == "main")
                    LaunchedEffect(servers) { servers.refresh() }
                    LaunchedEffect(simkl) { if (simkl.connected) simkl.sync() }
                    LaunchedEffect(amc, profiles.active) {
                        if (profiles.active == "main" && amc.connected) {
                            amc.refresh()
                            amc.refreshMusicState()
                            amc.events()
                        }
                    }
                    CompositionLocalProvider(LocalContentColor provides Color.White, LocalMediaServers provides servers,
                        LocalSimkl provides simkl, LocalProfiles provides profiles, LocalAmp provides amp, LocalAmc provides amc,
                        LocalFootball provides sports, LocalAuraCore provides auraCore) {
                        key(profiles.active) {
                            val history = remember { ViewingHistory(context, profiles) }
                            CompositionLocalProvider(LocalViewingHistory provides history) {
                                val player = remember { AmpPlayer(context.applicationContext, servers, amp) }
                                DisposableEffect(player) {
                                    if (profiles.active == "main") amp.player = player
                                    onDispose {
                                        if (amp.player === player) amp.player = null
                                        player.release()
                                    }
                                }
                                LaunchedEffect(player.request) { if (player.request > 0) player.load(player.request) }
                                LaunchedEffect(player.advance) { if (player.advance > 0) player.next(automatic = true) }
                                // A lambda, so a key press only wakes what reads it (the AuraAmp
                                // screensaver timer) instead of recomposing the whole launcher.
                                key(homeRequest) {
                                    AuraLauncher(resumeCount, simkl, history, profiles, player, musicPlatform, modules) { interaction }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

internal val Orange = Color(0xFFFF822B)
internal val Night = Color(0xFF0E1518)
internal val SurfaceColor = Color(0xFF1D272C)

internal enum class Destination(private val labelKey: String, val icon: ImageVector) {
    Home("Home", Icons.Outlined.Home),
    Popular("New & Popular", Icons.Outlined.LocalFireDepartment),
    ComingSoon("Coming soon", Icons.Outlined.CalendarToday),
    Shows("TV Shows", Icons.Outlined.Tv),
    Movies("Movies", Icons.Outlined.Movie),
    List("My List", Icons.Outlined.Add),
    Likes("Liked", Icons.Outlined.FavoriteBorder),
    Anime("Anime", Icons.Outlined.Animation),
    MediaServer("Media servers", Icons.Outlined.Dns),
    Music("AuraAmp", Icons.Outlined.GraphicEq),
    Sports("Sports", Icons.Outlined.SportsSoccer),
    Live("Live", Icons.Outlined.Sensors),
    Profile("Profile", Icons.Outlined.AccountCircle),
    Settings("Settings", Icons.Outlined.Settings);

    val label get() = t(labelKey)
}

internal fun destinationMediaType(destination: Destination): MediaType? = when (destination) {
    Destination.Movies -> MediaType.MOVIE
    Destination.Shows -> MediaType.TV
    else -> null
}

internal fun menuEntryFor(page: Destination, visibleDestinations: List<Destination>): Destination =
    page.takeIf { it in visibleDestinations } ?: Destination.Home

internal fun TmdbTitle.summary(): String =
    listOfNotNull(if (ref.type == MediaType.MOVIE) "Film" else "Serie", year).joinToString(" · ")

@Composable
private fun AuraLauncher(resumeCount: Int, simkl: Simkl, history: ViewingHistory, profiles: Profiles, ampPlayer: AmpPlayer, musicPlatform: TvMusicPlatform, modules: ModuleSettings, interaction: () -> Int) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val amp = LocalAmp.current
    val amc = LocalAmc.current
    val football = LocalFootball.current
    val mediaServers = LocalMediaServers.current
    football?.let { RefreshFootball(it) }
    val owner = profiles.active == "main"
    val tvAccess = remember(context) { context.getSharedPreferences("aura_tv_history", 0) }
    var tvEnabled by remember { mutableStateOf(tvAccess.getBoolean("enabled", false)) }
    var askTvAccess by remember { mutableStateOf(owner && !tvAccess.getBoolean("asked", false)) }
    var systemHistory by remember { mutableStateOf(TvHistory()) }
    var tvReload by remember { mutableIntStateOf(0) }
    val permission = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
    ) { tvReload++ }
    fun setTvAccess(enabled: Boolean) {
        tvAccess.edit().putBoolean("asked", true).putBoolean("enabled", enabled).apply()
        askTvAccess = false
        tvEnabled = enabled
        if (enabled && !hasTvListingsPermission(context)) permission.launch(TvListingsPermission)
        else tvReload++
    }
    LaunchedEffect(owner, tvEnabled, resumeCount, tvReload) {
        systemHistory = when {
            !owner || !tvEnabled -> TvHistory()
            !hasTvListingsPermission(context) -> TvHistory(blocked = true)
            else -> readSystemHistory(context)
        }
    }
    val auraCore = LocalAuraCore.current.takeIf { profiles.active == "main" }
    val playback = remember(context, auraCore) { PlaybackSettings(context, auraCore) }
    LaunchedEffect(playback) { playback.refresh() }
    val preferences = remember(context) { context.getSharedPreferences(profiles.preferencesName("aura"), 0) }
    val reactions = remember(context) { context.getSharedPreferences(profiles.preferencesName("aura_love"), 0) }
    var liked by remember { mutableStateOf(reactions.all.filterValues { it == true }.keys.toSet()) }
    var favoriteApps by remember(preferences) {
        mutableStateOf(preferences.getString("favorite_apps", "").orEmpty()
            .lineSequence().filter(String::isNotBlank).distinct().toList())
    }
    fun saveFavoriteApps(ids: List<String>) {
        favoriteApps = ids
        preferences.edit().putString("favorite_apps", ids.joinToString("\n")).apply()
    }
    var editingFavoriteApps by remember { mutableStateOf(false) }
    var installedApps by remember { mutableStateOf<List<TvApp>?>(null) }
    LaunchedEffect(resumeCount) { installedApps = loadTvApps(context) }
    var saved by remember { mutableStateOf(preferences.getStringSet("watchlist", emptySet()).orEmpty().toSet()) }
    var page by remember { mutableStateOf(Destination.Home) }
    var ampSettings by remember { mutableStateOf(false) }
    LaunchedEffect(interaction()) { musicPlatform.extensions.noteMusicInteraction() }
    var menuItem by remember { mutableStateOf<Destination?>(null) }
    var catalog by remember { mutableStateOf<Sections?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var selected by remember { mutableStateOf<TmdbTitle?>(null) }
    var allApps by remember { mutableStateOf(false) }
    val weather = remember(context) { LocalWeather(context) }
    val weatherPrefs = remember(context) { context.getSharedPreferences("aura_weather", 0) }
    var weatherReload by remember { mutableIntStateOf(0) }
    val locationPermission = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
    ) { weatherReload++ }
    LaunchedEffect(weather) {
        // Ask once for the TV's location; without it the time zone city is used.
        if (!weather.hasLocationPermission && !weatherPrefs.getBoolean("asked", false)) {
            weatherPrefs.edit { putBoolean("asked", true) }
            locationPermission.launch(android.Manifest.permission.ACCESS_COARSE_LOCATION)
        }
    }
    LaunchedEffect(weather, weatherReload) {
        while (true) {
            weather.refresh()
            delay(30 * 60_000L)
        }
    }
    var homeGenres by remember { mutableStateOf<Map<Int, String>>(emptyMap()) }
    LaunchedEffect(I18n.language) { homeGenres = Catalog.genres(MediaType.TV) + Catalog.genres(MediaType.MOVIE) }
    var details by remember { mutableStateOf<TmdbTitle?>(null) }
    var resume by remember { mutableStateOf<ResumeItem?>(null) }
    var resumeError by remember { mutableStateOf(false) }
    var openingResume by remember { mutableStateOf(false) }
    val continueWatching = remember(history.items, history.watched, systemHistory.items, simkl.progress, tvEnabled) {
        selectHomeContinue(
            history.items + (if (tvEnabled) systemHistory.items else emptyList()) + if (profiles.active == "main") simkl.progress else emptyList(),
            history.watched,
        )
    }
    val visiblePages = remember(modules.flags, mediaServers?.videoServerState) {
        visibleDestinations(modules.flags, mediaServers?.hasConnectedVideoServer == true)
    }
    LaunchedEffect(visiblePages, page) {
        val safe = safeDestination(page, visiblePages)
        if (safe != page) page = safe
    }
    var serverVideos by remember { mutableStateOf<List<TmdbTitle>>(emptyList()) }
    LaunchedEffect(mediaServers?.videoServerState) {
        serverVideos = mediaServers?.recentServerVideos(15).orEmpty()
    }
    val detailParents = remember { mutableStateListOf<TmdbTitle>() }
    LaunchedEffect(reload, I18n.language) {
        val loaded = Catalog.load()
        catalog = loaded
        selected = loaded.firstTitle
    }
    var settings by remember { mutableStateOf(false) }
    var sportSettings by remember { mutableStateOf(false) }
    var profilePicker by remember { mutableStateOf(false) }
    val imported = if (profiles.active == "main") simkl.watchlist else emptySet()
    var search by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val menu = remember { FocusRequester() }
    val entry = remember { FocusRequester() }
    val categoryFocus = remember { FocusRequester() }
    var homeGenre by remember { mutableStateOf<WheelGenre?>(null) }
    val homeState = rememberLazyListState()
    val libraryState = rememberLazyListState()
    fun resetPagePosition() {
        val state = when (page) {
            Destination.Home -> homeState
            Destination.Popular, Destination.ComingSoon, Destination.Shows, Destination.Movies, Destination.MediaServer -> libraryState
            else -> null
        }
        if (state != null) scope.launch {
            state.scrollToItem(0)
            withFrameNanos { }
            entry.requestFocus()
        } else entry.requestFocus()
    }
    val detailEntry = remember { FocusRequester() }
    var returnTarget by remember(page) { mutableStateOf(entry) }
    val clockFormat = remember { DateTimeFormatter.ofPattern("HH:mm") }
    var clock by remember { mutableStateOf(LocalTime.now().format(clockFormat)) }
    LaunchedEffect(clockFormat) {
        while (true) {
            clock = LocalTime.now().format(clockFormat)
            delay(60_000 - System.currentTimeMillis() % 60_000)
        }
    }
    fun returnToContent() {
        if (!runCatching { returnTarget.requestFocus() }.getOrDefault(false)) resetPagePosition()
    }
    LaunchedEffect(page, search, allApps, catalog?.firstTitle?.ref) {
        if (!search) {
            withFrameNanos { }
            entry.requestFocus()
        }
    }
    BackHandler(enabled = menuItem != null || search || allApps || page != Destination.Home) {
        when {
            menuItem != null -> returnToContent()
            search -> search = false
            allApps -> allApps = false
            else -> page = Destination.Home
        }
    }

    fun toggleFeaturedLike(item: TmdbTitle) {
            val key = item.ref.key
            val add = key !in liked
            liked = if (add) liked + key else liked - key
            reactions.edit().putBoolean(key, add).apply()
    }

    fun openResume(row: ResumeItem) {
        val intent = row.external
        if (intent != null) {
            resumeError = runCatching { context.startActivity(intent) }.isFailure
        } else if (!openingResume) {
            openingResume = true
            val origin = page
            val originDetails = details
            val originSearch = search
            scope.launch {
                try {
                    val title = resumeTitle(row)
                    if (title != null && page == origin && details == originDetails && search == originSearch) {
                        detailParents.clear()
                        resume = row
                        details = title
                    } else if (title == null) resumeError = true
                } finally { openingResume = false }
            }
        }
    }

    Box(Modifier.fillMaxSize().background(Night)) {
        if (!search && page == Destination.Sports) {
            val art = R.drawable.hero_football
            Box(Modifier.align(Alignment.TopEnd).fillMaxWidth().height(324.dp)) {
                Image(painterResource(art), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(
                    0f to Night, .26f to Night.copy(alpha = .80f), .63f to Night.copy(alpha = .12f), 1f to Color.Transparent)))
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
                    0f to Night.copy(alpha = .45f), .37f to Color.Transparent, .73f to Night.copy(alpha = .25f), 1f to Night)))
            }
        }
        Column(Modifier.fillMaxSize().padding(start = 188.dp, end = 34.dp, top = 4.dp)) {
            Row(Modifier.fillMaxWidth().height(57.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                var categories by remember { mutableStateOf(false) }
                Box {
                    HeaderControl(if (page == Destination.Shows) "TV-serier" else "Filmer", Icons.Outlined.KeyboardArrowDown, modifier = Modifier.focusRequester(categoryFocus)) { categories = true }
                    DropdownMenu(expanded = categories, onDismissRequest = { categories = false }) {
                        listOf(Destination.Movies, Destination.Shows).forEach { destination ->
                            DropdownMenuItem(text = { Text(destination.label) }, onClick = {
                                categories = false
                                detailParents.clear()
                                details = null
                                resume = null
                                search = false
                                allApps = false
                                homeGenre = null
                                page = destination
                            })
                        }
                    }
                }
                Surface(onClick = { detailParents.clear(); details = null; resume = null; allApps = false; if (!search) query = ""; search = true }, modifier = Modifier.weight(1f),
                    color = HeaderBackground, contentColor = Color.White, shape = RoundedCornerShape(12.dp)) {
                    Row(Modifier.height(37.dp).padding(horizontal = 13.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                        Icon(Icons.Outlined.Search, null, Modifier.size(17.dp), tint = Color(0xFF959CA3))
                        Text(if (page == Destination.Music) t("Search by artists, songs or albums") else t("Search movies, series or music"), color = Color(0xFF959CA3), fontSize = 12.sp)
                    }
                }
                TopBarAction(null, Icons.Outlined.Apps, active = allApps) { detailParents.clear(); details = null; resume = null; search = false; allApps = true }
                val alertKeys = saved + imported + history.watched.mapNotNull { key ->
                    key.split(':').takeIf { it.size == 5 }?.take(3)?.joinToString(":")
                } + (if (profiles.active == "main") simkl.progress else emptyList()).mapNotNull { it.ref?.key }
                ReleaseNotificationBell(musicPlatform, alertKeys, modules.flags.amp && profiles.active == "main", compact = true) { alert ->
                    detailParents.clear()
                    resume = null
                    search = false
                    allApps = false
                    homeGenre = null
                    details = alert.video?.let { video ->
                        TitleRef.parse(video.ref.key)?.let { ref ->
                            TmdbTitle(ref, video.title, video.overview, video.posterPath, video.backdropPath,
                                video.date, video.voteAverage, video.voteCount, video.genreIds)
                        }
                    }
                    alert.artistKey?.let {
                        page = Destination.Music
                        musicPlatform.extensions.openMusicAlert(it)
                    }
                }
                HeaderControl(t("Profile"), Icons.Outlined.AccountCircle) { profilePicker = true }
            }
            if (details != null) {
                details?.let { item ->
                    TitleDetails(item, playback, resume, nav = menu, primary = detailEntry, modifier = Modifier.weight(1f), loved = item.ref.key in liked, onLove = {
                        val key = item.ref.key
                        val add = key !in liked
                        liked = if (add) liked + key else liked - key
                        reactions.edit().putBoolean(key, add).apply()
                    }, saved = item.ref.key in saved, imported = item.ref.key in imported, onWatchlist = {
                        saved = if (item.ref.key in saved) saved - item.ref.key else saved + item.ref.key
                        preferences.edit().putStringSet("watchlist", saved).apply()
                    }, onRelated = {
                        detailParents.add(item)
                        resume = null
                        details = it
                    }, onClose = {
                        resume = null
                        details = detailParents.removeLastOrNull()
                        if (details == null) scope.launch { withFrameNanos { }; returnToContent() }
                    })
                }
            } else if (search && page != Destination.Music) {
                val searchFocus = remember { FocusRequester() }
                val resultsFocus = remember { FocusRequester() }
                val musicFocus = remember { FocusRequester() }
                val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
                val term = query.trim()
                var results by remember(term) { mutableStateOf<Sections?>(null) }
                OutlinedTextField(query, { query = it.take(100) }, Modifier.fillMaxWidth().focusRequester(searchFocus)
                    .onPreviewKeyEvent {
                        if (it.key == Key.DirectionDown && it.type == KeyEventType.KeyDown &&
                            (results?.firstTitle != null || amc?.tracks?.isNotEmpty() == true || amc?.releases?.isNotEmpty() == true || amc?.songs?.isNotEmpty() == true)) {
                            keyboard?.hide()
                            if (results?.firstTitle != null) resultsFocus.requestFocus() else musicFocus.requestFocus()
                        } else false
                    }, label = { Text(t("Search movies, series or music")) }, singleLine = true)
                LaunchedEffect(Unit) { searchFocus.requestFocus() }
                LaunchedEffect(term) {
                    if (term.length >= 2) {
                        delay(350)
                        results = Catalog.search(term)
                    }
                }
                LaunchedEffect(term, amc?.connected, modules.flags.amp) {
                    if (modules.flags.amp && term.length >= 2 && amc?.connected == true) {
                        delay(350)
                        amc.discoverMusic(term)
                    }
                }
                val matches = titles(results?.movies) + titles(results?.series)
                if (matches.isNotEmpty()) {
                    ContentRow(t("Search results"), matches, menu, resultsFocus, { requester, _ -> returnTarget = requester },
                        portrait = true, open = { details = it })
                } else if (term.length >= 2) {
                    val failure = (results?.movies as? TmdbResult.Failure) ?: (results?.series as? TmdbResult.Failure)
                    Text(failure?.error?.message() ?: if (results == null) "Søker …" else "Ingen treff.",
                        Modifier.padding(top = 16.dp), color = Color.LightGray)
                }
                if (modules.flags.amp && term.length >= 2 && amc?.connected == true) {
                    AuraMusicSearchResults(amc, ampPlayer, menu, musicFocus)
                }
            } else if (allApps) {
                AllAppsPage(menu, entry, { returnTarget = it }) { allApps = false }
            } else if (page == Destination.Live) {
                LivePage(menu, entry)
            } else if (page == Destination.Home && homeGenre != null) {
                val selectedGenre = checkNotNull(homeGenre)
                GenreBrowse(selectedGenre, listOf(MediaType.MOVIE, MediaType.TV), menu, entry,
                    { returnTarget = it }, onBack = { homeGenre = null }, onOpen = { details = it })
            } else if (page == Destination.Anime) {
                GenreBrowse(WheelGenre(AnimeGenre, t("Anime")), listOf(MediaType.MOVIE, MediaType.TV), menu, entry,
                    { returnTarget = it }, onBack = { page = Destination.Home }, onOpen = { details = it })
            } else if (page == Destination.Popular) {
                PopularPage(menu, entry, libraryState, liked, ::toggleFeaturedLike, categoryFocus, onFocused = { requester, _ -> returnTarget = requester }) { details = it }
            } else if (page == Destination.ComingSoon) {
                ComingSoonPage(menu, entry, libraryState, liked, ::toggleFeaturedLike, categoryFocus,
                    onFocused = { requester -> returnTarget = requester }) { details = it }
            } else if (page in setOf(Destination.Shows, Destination.Movies, Destination.MediaServer)) {
                VideoLibrary(menu, entry, libraryState, fixedType = destinationMediaType(page),
                    continueItems = continueWatching,
                    liked = liked, onLike = ::toggleFeaturedLike, categoryFocus = categoryFocus,
                    serverItems = serverVideos.filter { destinationMediaType(page) == null || it.ref.type == destinationMediaType(page) },
                    onFocused = { requester, _ -> returnTarget = requester }) { details = it }
            } else if (page == Destination.Music) {
                if (search) {
                    val searchFocus = remember { FocusRequester() }
                    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
                    OutlinedTextField(query, { query = it.take(100) },
                        Modifier.fillMaxWidth().focusRequester(searchFocus).onPreviewKeyEvent { event ->
                            if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionDown && query.isNotBlank()) {
                                val moved = entry.requestFocus()
                                if (moved) keyboard?.hide()
                                moved
                            } else false
                        },
                        label = { Text(t("Search by artists, songs or albums")) }, singleLine = true,
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                            imeAction = androidx.compose.ui.text.input.ImeAction.Search),
                        keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = {
                            keyboard?.hide()
                            if (query.isNotBlank()) entry.requestFocus()
                        }))
                    LaunchedEffect(Unit) { searchFocus.requestFocus() }
                }
                SharedAuraAmp(musicPlatform, Modifier.weight(1f).focusRequester(entry),
                    query = if (search) query else "", openSettings = { ampSettings = true })
            } else if (page == Destination.Sports) {
                SportsPage(menu, entry, openSettings = { settings = true; sportSettings = true })
            } else if (page == Destination.List || page == Destination.Likes) {
                val isLikes = page == Destination.Likes
                key(isLikes) {
                    WatchlistPage(if (isLikes) liked else saved + imported, isLikes, menu, entry, homeGenres, liked, ::toggleFeaturedLike, categoryFocus,
                        { returnTarget = it }, onBrowse = { page = Destination.Popular },
                        continueItems = if (isLikes) emptyList() else continueWatching,
                        onResume = ::openResume) { details = it }
                }
            } else {
                val movies = titles(catalog?.movies)
                val series = titles(catalog?.series)
                val homeSaved = saved + imported
                val watchlist by produceState(emptyList<TmdbTitle>(), homeSaved, catalog) {
                    val known = (movies + series).associateBy { it.ref }
                    val refs = homeSaved.mapNotNull(TitleRef::parse)
                    val (savedMovies, savedSeries) = refs.partition { it.type == MediaType.MOVIE }
                    val alternating = (0 until 20).flatMap { i ->
                        listOfNotNull(savedMovies.getOrNull(i), savedSeries.getOrNull(i))
                    }.take(20)
                    value = alternating.chunked(4).flatMap { batch -> kotlinx.coroutines.coroutineScope {
                        batch.map { ref -> async {
                            known[ref] ?: (Catalog.details(ref) as? TmdbResult.Ok)?.value?.let {
                                TmdbTitle(it.ref, it.title, it.overview, it.posterPath, it.backdropPath,
                                    it.date, it.voteAverage, it.voteCount, emptyList())
                            }
                        } }.map { it.await() }.filterNotNull()
                    } }
                }
                val newTitles by produceState(emptyList<TmdbTitle>(), reload) {
                    value = kotlinx.coroutines.coroutineScope {
                        val newMovies = async { titles(Catalog.browse(MediaType.MOVIE, null, true)) }
                        val newSeries = async { titles(Catalog.browse(MediaType.TV, null, true)) }
                        mostViewed(newMovies.await(), newSeries.await(), emptyList())
                    }
                }
                val heroes = remember(movies, series) { homeHeroItems(movies, series) }
                // The hero arrives after the rows below it; without this the list stays
                // anchored on those rows and the hero sits above the screen.
                LaunchedEffect(heroes.isNotEmpty()) {
                    if (heroes.isNotEmpty()) {
                        homeState.scrollToItem(0)
                        withFrameNanos { }
                        runCatching { entry.requestFocus() }
                    }
                }
                LazyColumn(
                    state = homeState,
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(13.dp),
                    contentPadding = PaddingValues(top = 2.dp, bottom = 24.dp),
                ) {
                    val popular = mostViewed(movies, series, skip = emptyList())
                    val firstPopulated = if (heroes.isNotEmpty() || popular.isNotEmpty()) 0 else -1
                    if (heroes.isNotEmpty()) item(key = "home-hero") {
                        HomeHeroCarousel(heroes, homeGenres, menu, entry, { returnTarget = it }, homeState, liked, ::toggleFeaturedLike, categoryFocus) { details = it }
                    }
                    if (homeGenres.isNotEmpty()) item(key = "home-genres") {
                        val choices = genreWheel(homeGenres.filterKeys { it < 10759 || it == 10770 }, MediaType.MOVIE)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            item("trending") {
                                FilterButton("Trendende", selected = true, modifier = Modifier.focusProperties { left = menu }) {
                                    scope.launch { homeState.scrollToItem(0) }
                                }
                            }
                            itemsIndexed(choices, key = { _, item -> item.id }) { _, item ->
                                FilterButton(item.name, selected = false) {
                                    homeGenre = item
                                }
                            }
                        }
                    }
                    if (watchlist.isNotEmpty()) item("home-watchlist") {
                        ContentRow(t("My List"), watchlist, menu, null, { requester, _ -> returnTarget = requester },
                            portrait = true) { details = it }
                    }
                    item(key = "favorite-apps") {
                        FavoriteAppsRow(installedApps.orEmpty(), favoriteApps, menu,
                            entry.takeIf { firstPopulated < 0 && catalog == null },
                            onFocused = { returnTarget = it }, edit = { editingFavoriteApps = true })
                    }
                    if (popular.isNotEmpty()) item(key = "most-viewed") {
                        ContentRow(t("Trending"), popular, menu, entry.takeIf { heroes.isEmpty() },
                            { requester, item ->
                                returnTarget = requester
                                selected = item
                            }, portrait = true) { details = it }
                    }
                    if (newTitles.isNotEmpty()) item("home-new") {
                        ContentRow(t("New"), newTitles, menu, null, { requester, _ -> returnTarget = requester },
                            portrait = true) { details = it }
                    }
                    val playlists = musicPlatform.extensions.homeMusicPlaylists
                    if (modules.flags.amp && profiles.active == "main" && playlists.isNotEmpty()) item(key = "amp-playlists") {
                        HomeAmpPlaylists(playlists, menu, { returnTarget = it }) { playlist ->
                            musicPlatform.extensions.openMusicPlaylist(playlist.id)
                            page = Destination.Music
                        }
                    }
                    item(key = "sports-widget") {
                        val sportsMatch = football?.let { settings -> selectFavouriteMatch(
                            settings.matches.orEmpty(),
                            settings.favoriteTeams.mapTo(mutableSetOf()) { it.id },
                            settings.favoriteLeagues.mapTo(mutableSetOf()) { it.id },
                        ) }
                        val showSports = modules.flags.sports && shouldShowSportsWidget(football?.configured == true, sportsMatch != null)
                        if (showSports) SportsWidget(Modifier.width(HomeCardWidth), menu = menu,
                            onFocused = { returnTarget = it }) { page = Destination.Sports }
                    }
                    val failure = (catalog?.movies as? TmdbResult.Failure) ?: (catalog?.series as? TmdbResult.Failure)
                    if (failure != null || firstPopulated < 0) item {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(failure?.error?.message() ?: if (catalog == null) "Henter titler fra TMDB …" else "Ingen titler funnet.")
                            if (catalog != null) Pill("Prøv igjen", modifier = Modifier
                                .then(if (firstPopulated < 0) Modifier.focusRequester(entry) else Modifier)
                                .focusProperties { left = menu }) {
                                catalog = null
                                reload++
                            }
                        }
                    }

                }
            }
        }
        NavigationRail(page, menuItem, menu, Modifier.align(Alignment.CenterStart), { menuItem = it },
            destinations = visiblePages,
            expanded = true,
            sidebar = {
                if (page == Destination.Music) {
                    SharedAuraAmpSidebar(musicPlatform)
                } else if (continueWatching.isNotEmpty()) {
                    ContinueShelf(continueWatching, menu, { returnTarget = it }, ::openResume)
                }
            },
            onRight = if (search && details == null) null else { { if (details != null) detailEntry.requestFocus() else returnToContent() } },
        ) { destination ->
            when (destination) {
                Destination.Profile -> profilePicker = true
                Destination.Settings -> settings = true
                else -> {
                    detailParents.clear()
                    details = null
                    resume = null
                    homeGenre = null
                    search = false
                    allApps = false
                    if (page == destination) resetPagePosition() else page = destination
                }
            }
        }
    }
    if (editingFavoriteApps) EditFavoriteApps(installedApps, favoriteApps, ::saveFavoriteApps) {
        editingFavoriteApps = false
    }
    TvMusicRuntime(musicPlatform, showSettings = ampSettings, closeSettings = { ampSettings = false })
    if (profilePicker) AlertDialog(onDismissRequest = { profilePicker = false },
        title = { Text("Velg profil") }, text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ProfileControls(profiles, manage = false)
        } }, confirmButton = { Pill("Lukk") { profilePicker = false } })
    if (askTvAccess) AlertDialog(
        onDismissRequest = { setTvAccess(false) },
        title = { Text("Fortsett å se fra Android TV") },
        text = { Text("Vil du vise det du har begynt å se i andre TV-apper? Du kan endre dette under Innstillinger → Fortsett å se.") },
        confirmButton = { Pill("Gi tilgang") { setTvAccess(true) } },
        dismissButton = { Pill("Ikke nå") { setTvAccess(false) } },
    )
    if (settings) SettingsPanel(playback, catalog?.firstTitle != null, systemHistory, modules,
        tvEnabled = tvEnabled, canManageTvAccess = owner, setTvAccess = ::setTvAccess, openSports = sportSettings,
        onLanguageChange = musicPlatform::setLanguage,
        ambientSettings = { musicPlatform.extensions.AmbientSettings() },
        openMusicSettings = { settings = false; ampSettings = true }) { settings = false; sportSettings = false }
    if (resumeError) androidx.compose.material3.AlertDialog(
        onDismissRequest = { resumeError = false },
        title = { Text("Fortsett å se") },
        text = { Text("Kunne ikke åpne tittelen.") },
        confirmButton = { Pill("Lukk") { resumeError = false } },
    )
}

private val HeaderBackground = Color(0xFF252E32)

@Composable
private fun HeaderControl(label: String?, icon: ImageVector, description: String? = label, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    var focused by remember { mutableStateOf(false) }
    Surface(onClick = onClick, modifier = modifier.onFocusChanged { focused = it.isFocused },
        color = HeaderBackground, contentColor = Color.White, shape = shape,
        border = if (focused) androidx.compose.foundation.BorderStroke(2.dp, Color.White) else null) {
        Row(Modifier.height(37.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            Icon(icon, if (label == null) description else null, Modifier.size(17.dp))
            if (label != null) Text(label, fontSize = 12.sp, maxLines = 1)
        }
    }
}

@Composable
internal fun NavigationRail(
    page: Destination,
    focused: Destination?,
    entry: FocusRequester,
    modifier: Modifier = Modifier,
    onFocus: (Destination?) -> Unit,
    destinations: List<Destination> = Destination.entries,
    onRight: (() -> Unit)?,
    expanded: Boolean = false,
    sidebar: (@Composable () -> Unit)? = null,
    onNavigate: (Destination) -> Unit,
) {
    val menuDestinations = destinations.filterNot {
        it == Destination.Movies || it == Destination.Shows || it == Destination.Live || it == Destination.Profile
    }
    if (expanded) {
        Column(modifier.width(174.dp).fillMaxHeight()
            .verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.padding(start = 9.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(painterResource(R.drawable.aurabox_film_mark), null, Modifier.size(24.dp), tint = Color.Unspecified)
                Text("AuraBox", fontSize = 19.sp, fontWeight = FontWeight.Bold)
            }
            menuDestinations.forEach { destination ->
                val selected = page == destination
                val interaction = remember { MutableInteractionSource() }
                val hovered by interaction.collectIsHoveredAsState()
                val lit = focused == destination || hovered
                val target = if (destination == menuEntryFor(page, menuDestinations)) Modifier.focusRequester(entry) else Modifier
                Row(Modifier.then(target).fillMaxWidth().height(31.dp)
                    .onFocusChanged {
                        if (it.isFocused) onFocus(destination)
                        else if (focused == destination) onFocus(null)
                    }
                    .onPreviewKeyEvent {
                        if (it.key == Key.DirectionRight && it.type == KeyEventType.KeyDown && onRight != null) {
                            onRight()
                            true
                        } else false
                    }
                    .hoverable(interaction).clickable(interactionSource = interaction, indication = null) { onNavigate(destination) }.padding(horizontal = 9.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    val ink = if (selected || lit) Orange else Color(0xFF959CA3)
                    Icon(destination.icon, null, Modifier.size(16.dp), tint = ink)
                    Text(destination.label, color = ink, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (sidebar != null) { Spacer(Modifier.height(12.dp)); sidebar() }
        }
        return
    }
    BoxWithConstraints(modifier.fillMaxHeight().width(54.dp).padding(vertical = 15.dp)) {
        Icon(painterResource(R.drawable.aurabox_film_mark), "AuraBox",
            Modifier.align(Alignment.TopCenter).size(26.dp), tint = Color.Unspecified)
        val itemHeight = 33.dp
        fun position(destination: Destination): androidx.compose.ui.unit.Dp = when (destination) {
            Destination.Settings -> maxHeight - itemHeight
            Destination.Profile -> maxHeight - itemHeight * 2
            else -> 31.dp + itemHeight * menuDestinations.indexOf(destination)
        }
        val interactions = remember { menuDestinations.associateWith { MutableInteractionSource() } }
        var hovered: Destination? = null
        for (destination in menuDestinations) {
            if (interactions.getValue(destination).collectIsHoveredAsState().value) hovered = destination
        }
        val highlighted = hovered ?: focused ?: menuEntryFor(page, menuDestinations)
        val indicator = animateDpAsState(position(highlighted) + 8.dp, tween(190), label = "Navigation indicator")
        // Read in the layout phase, so the slide does not recompose the menu every frame.
        Box(Modifier.offset { androidx.compose.ui.unit.IntOffset(0, indicator.value.roundToPx()) }
            .width(2.dp).height(17.dp).background(Orange, CircleShape))
        menuDestinations.forEach { destination ->
            val target = if (destination == menuEntryFor(page, menuDestinations)) Modifier.focusRequester(entry) else Modifier
            Box(Modifier.offset(y = position(destination)).fillMaxWidth().height(itemHeight).then(target)
                .onFocusChanged {
                    if (it.isFocused) onFocus(destination)
                    else if (focused == destination) onFocus(null)
                }
                .onPreviewKeyEvent {
                    if (it.key == Key.DirectionRight && it.type == KeyEventType.KeyDown && onRight != null) {
                        onRight()
                        true
                    } else false
                }
                .clickable(interactionSource = interactions.getValue(destination), indication = null) { onNavigate(destination) }, contentAlignment = Alignment.Center) {
                Icon(destination.icon, destination.label, Modifier.size(17.dp),
                    tint = if (highlighted == destination) Orange else Color(0xFFDCE3E7))
            }
        }
    }
}

@Composable
internal fun ServerBadges(matches: List<ServerMatch>, modifier: Modifier = Modifier) {
    if (matches.isEmpty()) return
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        matches.map { it.account.kind }.distinct().forEach { kind ->
            val color = when (kind) {
                no.aura.os.v2.mediaserver.ServerKind.PLEX -> Color(0xFFFFB343)
                no.aura.os.v2.mediaserver.ServerKind.EMBY -> Color(0xFF76C873)
                no.aura.os.v2.mediaserver.ServerKind.JELLYFIN -> Color(0xFFAE9AFF)
            }
            Text(kind.title, Modifier.background(Color(0xEA172127), RoundedCornerShape(5.dp))
                .padding(horizontal = 6.dp, vertical = 3.dp), color = color, fontSize = 10.sp,
                fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
internal fun ContentRow(
    label: String,
    items: List<TmdbTitle>,
    menu: FocusRequester,
    entry: FocusRequester?,
    onFocused: (FocusRequester, TmdbTitle) -> Unit,
    portrait: Boolean = false,
    cardModifier: (Int) -> Modifier = { Modifier },
    open: (TmdbTitle) -> Unit,
) {
    val cardWidth = if (portrait) TvPosterWidth else null
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val width = cardWidth ?: ((maxWidth - 18.dp) / 3) * 1.10f
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (label.isNotBlank()) Text(label, fontSize = 21.sp, fontWeight = FontWeight.Bold)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                itemsIndexed(items, key = { _, item -> item.ref.key }) { index, item ->
                    val requester = remember { FocusRequester() }
                    val serverMatches = rememberServerMatches(item)
                    var focused by remember { mutableStateOf(false) }
                    val shape = RoundedCornerShape(if (portrait) 17.dp else 9.dp)
                    val edge = if (index == 0) Modifier
                        .then(if (entry != null) Modifier.focusRequester(entry) else Modifier)
                        .focusProperties { left = menu } else Modifier
                    Column(Modifier.width(width), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Box(cardModifier(index).then(edge).focusRequester(requester).fillMaxWidth()
                        .height(if (portrait) TvPosterHeight else width * 9f / 16f).clip(shape)
                        .background(SurfaceColor)
                        .onFocusChanged { focused = it.isFocused; if (it.isFocused) onFocused(requester, item) }
                        .clickable { open(item) }
                        .border(if (focused) 2.dp else 0.dp, if (focused) Orange else Color.Transparent, shape),
                        contentAlignment = Alignment.BottomStart) {
                        val artwork = if (portrait) TmdbImages.url("w342", item.posterPath)
                        else TmdbImages.url(TmdbImages.CARD_BACKDROP, item.backdropPath)
                            ?: TmdbImages.url("w342", item.posterPath)
                        AsyncImage(artwork, if (portrait && artwork != null) item.title else null,
                            Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                        if (!portrait || artwork == null) {
                            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
                                listOf(Color.Transparent, Night.copy(alpha = .95f)))))
                            Text(item.title, Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        } 
                        ServerBadges(serverMatches, Modifier.align(Alignment.TopEnd).padding(6.dp))
                    }
                    if (portrait) {
                        Text(item.title, Modifier.padding(horizontal = 4.dp), maxLines = 1,
                            overflow = TextOverflow.Ellipsis, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        Row(Modifier.padding(horizontal = 4.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            item.year?.let { Text(it, color = Color(0xFF959CA3), fontSize = 12.sp) }
                            item.voteAverage?.takeIf { it > 0 }?.let {
                                Text("★ %.1f".format(java.util.Locale.ROOT, it), color = Color(0xFFFFCC36), fontSize = 12.sp)
                            }
                        }
                    }
                    }
                }
            }
        }
    }
}

@Composable
internal fun Pill(
    label: String, icon: ImageVector? = null, primary: Boolean = false,
    modifier: Modifier = Modifier, onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(10.dp)
    Row(
        modifier.height(33.dp).clip(shape).background(if (primary) Color(0xFFFF720B) else Color(0xC8172329))
            .onFocusChanged { focused = it.isFocused }.clickable(onClick = onClick)
            .border(if (focused) 2.dp else 1.dp, if (focused) Color.White else Color(0x38FFFFFF), shape)
            .padding(horizontal = 15.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        if (icon != null) Icon(icon, null, Modifier.size(17.dp))
        Text(label, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
internal fun FilterButton(
    label: String,
    selected: Boolean,
    icon: ImageVector? = null,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val shape = CircleShape
    val background = if (selected) Color.White else TvCategorySurface
    val content = if (selected) Night else Color.White
    Row(modifier.height(33.dp).clip(shape).background(background)
        .onFocusChanged { focused = it.isFocused }.clickable(onClick = onClick)
        .border(if (focused) 2.dp else 0.dp, if (focused) Orange else Color.Transparent, shape)
        .padding(horizontal = 15.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        if (icon != null) Icon(icon, null, Modifier.size(17.dp), tint = if (focused) Orange else content)
        Text(label, color = content, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    }
}


internal val TvPosterWidth = 116.dp * 1.10f
internal val TvPosterHeight = TvPosterWidth * 1.25f

internal val TvCategorySurface = Color(0xFF252D31)
