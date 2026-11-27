package no.aura.box.jvm

import no.aura.box.t
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.PlaylistPlay
import androidx.compose.material.icons.automirrored.outlined.QueueMusic
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import no.aura.box.AuraExtensions
import no.aura.box.resources.*
import no.aura.box.ui.*
import no.aura.corelink.coreMediaId
import no.aura.corelink.directStreams
import no.aura.cortex.AuraConnect
import no.aura.cortex.AuraPlaySource
import no.aura.os.v2.simkl.SimklPin
import no.aura.os.v2.simkl.SimklPinStatus
import no.aura.os.v2.tmdb.MediaType
import no.aura.os.v2.tmdb.TitleRef
import no.aura.os.v2.tmdb.TmdbResult
import no.aura.os.v2.tmdb.TmdbTitle
import no.aura.os.v2.tmdb.TmdbImages
import no.aura.os.v2.ultramax.UltraStream
import org.jetbrains.compose.resources.painterResource
import no.aura.compat.URI

/** The TV app's integrations for Android and desktop, with touch/mouse UI. */
class JvmExtensions(internal val env: JvmEnv) : AuraExtensions {
    internal val auraCore = createAuraCore(env)
    internal val amp = AmpConnections(env)
    internal val amc = AmcConnection(env)
    internal val simkl = Simkl(env)
    internal val spotify = SpotifyImport(env.spotify, amp)
    internal val playback = PlaybackSettings(env.ultraCodeStore)
    internal val servers = MediaServers(env)
    internal val ampLibrary = AmpLibrary(env.prefs("aura_amp_library"))
    internal val player = AmpPlayer(env.audio(), amp, ampLibrary) { track ->
        track.cast?.let { castUrl(track, it) } ?: track.server?.let { (account, entry) -> servers.open(account, entry) }
    }.also { amp.player = it }

    /**
     * AuraPlay v2: open a cast track from its own source with this device's access. Null = not reachable here, and the
     * player falls back to a Deezer match. Plex/Jellyfin/Emby need the same server signed in here; without a server id
     * from the sender, only an unambiguous single account of that kind is used.
     */
    private suspend fun castUrl(track: AmpTrack, cast: CastRef): String? = runCatching {
        val ref = cast.ref ?: return@runCatching null
        when (cast.source) {
            AuraPlaySource.LOCAL -> cast.senderId?.let { amp.openCastMedia(it, ref) }
            AuraPlaySource.PLEX, AuraPlaySource.JELLYFIN, AuraPlaySource.EMBY -> {
                val kind = when (cast.source) {
                    AuraPlaySource.PLEX -> no.aura.os.v2.mediaserver.ServerKind.PLEX
                    AuraPlaySource.JELLYFIN -> no.aura.os.v2.mediaserver.ServerKind.JELLYFIN
                    else -> no.aura.os.v2.mediaserver.ServerKind.EMBY
                }
                val candidates = servers.accounts.filter { it.kind == kind }
                val account = if (cast.server != null) candidates.firstOrNull { it.serverId == cast.server } else candidates.singleOrNull()
                account?.let {
                    servers.open(it, no.aura.os.v2.mediaserver.MediaEntry(ref, track.title,
                        no.aura.os.v2.mediaserver.EntryType.TRACK, artist = track.artist, album = track.album))
                }
            }
            AuraPlaySource.AMC -> if (amc.connected) {
                amc.librarySearch("${track.artist} ${track.title}").third.firstOrNull { it.id == "amc:$ref" }?.directUrl
            } else null
            else -> null
        }
    }.getOrNull()
    private val watchlistAdds = Channel<TitleRef>(Channel.UNLIMITED)

    override val importedWatchlist: Set<String> get() = simkl.watchlist
    override fun watchlistAdded(ref: TitleRef) { watchlistAdds.trySend(ref) }

    // Video plays inside the app's window: the shell draws [Overlay] over the content (or over everything in fullscreen).
    private var video by mutableStateOf<VideoSession?>(null)
    private data class WatchRequest(
        val ref: TitleRef, val title: String, val year: String?, val season: Int?, val episode: Int?,
        val episodeTitle: String?, val artwork: String?,
    )
    private var pendingEpisode by mutableStateOf<WatchRequest?>(null)
    private var playbackNotice by mutableStateOf<String?>(null)
    override var videoExpanded by mutableStateOf(false)
    internal var ampPlayerMode by mutableStateOf<AmpPlayerMode?>(null)
    private val screensaverSettings = AmpScreensaverSettings(env.prefs("aura_amp_screensaver"))
    private var lastInteraction by mutableLongStateOf(0L)
    override fun noteMusicInteraction() {
        val now = kotlin.time.Clock.System.now().toEpochMilliseconds()
        if (now - lastInteraction >= 250L) lastInteraction = now
    }
    override val musicExpanded: Boolean get() = ampPlayerMode != null && video == null
    override fun closeExpandedMusic() { ampPlayerMode = null }

    override val seriesInProgress: Set<String> get() =
        simkl.progress.mapNotNull { it.ref?.takeIf { ref -> ref.type == MediaType.TV }?.key }.toSet()
    override val followedMusicArtists: Set<String> get() = ampLibrary.followed
    internal var ampArtistRequest by mutableStateOf<String?>(null)
    override fun openMusicAlert(artistKey: String) { ampArtistRequest = artistKey }
    internal var ampPlaylistRequest by mutableStateOf<String?>(null)
    override fun openMusicPlaylist(id: String) { ampPlaylistRequest = id }
    override val homeMusicPlaylists: List<no.aura.box.HomeMusicPlaylist> get() =
        amp.playlists.map { playlist ->
            no.aura.box.HomeMusicPlaylist(playlist.id, playlist.title, playlist.tracks.firstNotNullOfOrNull { it.cover })
        }
    override suspend fun musicReleaseAlerts(from: String, through: String): List<no.aura.box.ReleaseAlert> =
        followedMusicArtists.chunked(4).flatMap { keys -> kotlinx.coroutines.coroutineScope {
            keys.map { key -> async {
                val artist = if (key.startsWith("deezer:")) {
                    deezerArtist(key.removePrefix("deezer:"))
                } else {
                    val name = ampLibrary.followedArtists[key]?.name
                        ?: key.takeIf { it.startsWith("name:") }?.removePrefix("name:")
                    name?.let { deezerSearchArtists(it).firstOrNull { result -> result.name.equals(it, ignoreCase = true) } }
                } ?: return@async emptyList()
                deezerArtistAlbums(artist.id, artist.name).mapNotNull { album ->
                    val date = album.date?.takeIf { it in from..through } ?: return@mapNotNull null
                    val kind = when (album.type.lowercase()) {
                        "single" -> t("New single")
                        "ep" -> t("New EP")
                        else -> t("New album")
                    }
                    no.aura.box.ReleaseAlert("deezer-release:${album.id}", album.title, "${artist.name} · $kind", date, artistKey = artist.id)
                }
            } }.awaitAll()
        }.flatten() }

    internal fun playVideo(session: VideoSession) { player.pause(); videoExpanded = true; video = session }
    internal fun playVideo(url: String, title: String, label: String = title) = playVideo(
        VideoSession(title, listOf(VideoSource(label, "", "") { url }),
            audioLanguage = audioLanguage.ifBlank { null }, subtitleLanguage = subtitleLanguage.ifBlank { null })
    )

    private val playbackPrefs = env.prefs("aura_playback")
    private var audioLanguage by mutableStateOf(playbackPrefs.getString("audioLanguage").orEmpty())
    private var subtitleLanguage by mutableStateOf(playbackPrefs.getString("subtitleLanguage").orEmpty())
    var quality by mutableStateOf(PlaybackQuality.entries.firstOrNull { it.name == playbackPrefs.getString("quality") } ?: PlaybackQuality.HIGHEST)
        private set
    fun chooseQuality(q: PlaybackQuality) { quality = q; playbackPrefs.putString("quality", q.name) }

    @Composable
    override fun Overlay() {
        Box(Modifier.fillMaxSize()) {
            val session = video
            if (session != null) key(session) {
                env.VideoPlayer(session, videoExpanded, { videoExpanded = it }) { video = null; videoExpanded = false }
            }
            if (session == null) ampPlayerMode?.let { mode ->
                DisposableEffect(env) {
                    env.setMusicFullscreen(true)
                    onDispose { env.setMusicFullscreen(false) }
                }
                AmpFullscreenPlayer(player, mode, env, screensaverSettings, onModeChange = { ampPlayerMode = it })
            }
            playbackNotice?.let { notice ->
                AlertDialog(
                    onDismissRequest = { playbackNotice = null },
                    text = { Text(notice) },
                    confirmButton = { TextButton(onClick = { playbackNotice = null }) { Text(t("Close")) } },
                )
            }
        }
    }

    override fun playEpisode(ref: TitleRef, title: String, year: String?, season: Int, episode: Int, episodeTitle: String?, artwork: String?) {
        pendingEpisode = WatchRequest(ref, title, year, season, episode, episodeTitle, artwork)
        playbackNotice = null
    }

    @Composable
    override fun ConnectPrompts() = AuraConnectPrompts(amp)

    @Composable
    override fun AmbientSettings() = AmbientSettingsPanel(screensaverSettings)

    @Composable
    override fun Startup(ampEnabled: Boolean) {
        // Ambient mode: starts after [autoMinutes] without interaction — while AuraAmp plays, or anywhere in AuraBox —
        // but never while a video is on screen (AuraBox's own player or the TV's film/series player).
        val videoOnScreen = video != null || no.aura.box.VideoActivity.active
        LaunchedEffect(ampEnabled, player.playing, screensaverSettings.autoMinutes, screensaverSettings.scope,
            lastInteraction, ampPlayerMode, videoOnScreen) {
            val minutes = screensaverSettings.autoMinutes
            val wanted = when (screensaverSettings.scope) {
                AmbientScope.OFF -> false
                AmbientScope.AMP -> ampEnabled && player.playing
                AmbientScope.SYSTEM -> true
            }
            if (wanted && minutes > 0 && ampPlayerMode != AmpPlayerMode.Screensaver && !videoOnScreen) {
                delay(minutes * 60_000L)
                ampPlayerMode = AmpPlayerMode.Screensaver
            }
        }
        LaunchedEffect(videoOnScreen) {
            if (videoOnScreen && ampPlayerMode == AmpPlayerMode.Screensaver) ampPlayerMode = null
        }
        LaunchedEffect(Unit) { playback.refresh() }
        LaunchedEffect(Unit) { servers.refresh() }
        LaunchedEffect(Unit) { if (simkl.connected) simkl.sync() }
        // AuraConnect: listen for paired phones (AuraAmp / AuraMusicEngine) once it has been switched on.
        LaunchedEffect(ampEnabled) {
            if (ampEnabled) amp.start(showCode = false)
            else if (!ampEnabled) { amp.stop(); player.pause() }
        }
        LaunchedEffect(Unit) { for (ref in watchlistAdds) simkl.addToWatchlist(ref) }
        LaunchedEffect(pendingEpisode) {
            val request = pendingEpisode ?: return@LaunchedEffect
            playbackNotice = startVideo(request)
            if (pendingEpisode == request) pendingEpisode = null
        }
        DisposableEffect(Unit) { onDispose { amp.stop(); player.release() } }
        LaunchedEffect(amc.connected, ampEnabled) {
            if (ampEnabled && amc.connected) { amc.refresh(); amc.refreshMusicState(); amc.events() }
        }
        LaunchedEffect(player.request) { if (player.request > 0) player.load(player.request) }
        LaunchedEffect(player.advance) { if (player.advance > 0) player.next(automatic = true) }
    }

    // ---- AuraAmp -----------------------------------------------------------------

    @Composable override fun MusicSidebar() = AmpSidebar(this)

    @Composable
    override fun MusicPage(openSettings: () -> Unit, query: String) = AmpPage(this, openSettings, query)

    @Composable
    override fun ServersPage(open: (TmdbTitle) -> Unit, openSettings: () -> Unit) = ServersPage(this, open, openSettings)

    // ---- Se nå (UltraMax) --------------------------------------------------------

    /**
     * "Watch": one button. The title on a connected Plex/Jellyfin/Emby server comes first (as on the TV), then the UltraMax
     * sources in the order of the quality setting. Playback starts on the first; the player falls back to the next when a
     * source fails, and the source menu lets the viewer choose another.
     */
    @Composable
    override fun WatchActions(
        ref: TitleRef, title: String, year: String?, seasons: Int?,
        season: Int?, episode: Int?, episodeTitle: String?, artwork: String?,
    ) {
        val scope = rememberCoroutineScope()
        var loading by remember(ref) { mutableStateOf(false) }
        var note by remember(ref) { mutableStateOf<String?>(null) }
        val series = ref.type == MediaType.TV
        val preferredServer by produceState<String?>(null, ref, title, year, season, episode, servers.accounts) {
            value = null
            value = servers.matches(ref, title, year).firstOrNull { servers.playableMatch(it, season, episode) }?.account?.kind?.title
        }
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                val label = when {
                    loading -> no.aura.box.t("Finding the best source …")
                    preferredServer != null -> no.aura.box.t("Play from %s", preferredServer.orEmpty())
                    series && season != null && episode != null -> "${no.aura.box.t("Watch")} S${season}E${episode}"
                    else -> no.aura.box.t("Watch")
                }
                Pill(label, Icons.Outlined.PlayArrow, primary = true, logo = no.aura.box.mediaServerLogo(preferredServer)) {
                    if (!loading) scope.launch {
                        loading = true
                        note = null
                        note = startVideo(WatchRequest(ref, title, year, if (series) season else null,
                            if (series) episode else null, episodeTitle, artwork))
                        loading = false
                    }
                }
                Text(no.aura.box.t("Quality: %s", quality.label), color = Color.LightGray, fontSize = 13.sp)
            }
            note?.let { Text(it, color = Color.LightGray, fontSize = 13.sp) }
        }
    }

    private suspend fun startVideo(request: WatchRequest): String? {
        val detail = (no.aura.box.Catalog.details(request.ref) as? TmdbResult.Ok)?.value
        val fromServers = servers.matches(request.ref, request.title, request.year).map { match ->
            VideoSource(match.account.kind.title, match.account.serverName, "") {
                servers.openMatch(listOf(match), request.season, request.episode)
            }
        }
        val fromUltra = if (playback.connected) preferenceOrder(
            playback.sources(request.ref, request.season, request.episode), quality.height,
        ).map { stream -> VideoSource(stream.label, stream.detail.lineSequence().firstOrNull().orEmpty(), stream.quality.label) { stream.playUrl() } }
        else emptyList()
        val fromCore = if (auraCore.server != null) coreMediaId(request.ref.key, request.season, request.episode)?.let { id ->
            auraCore.resolve(id, profileId = "p_admin", imdbId = detail?.imdbId,
                preferredAudio = audioLanguage.ifBlank { null }, preferredSubtitles = subtitleLanguage.ifBlank { null }).directStreams().map {
                VideoSource(it.label, "AuraCore", it.quality) { it.url }
            }
        }.orEmpty() else emptyList()
        val sources = fromServers + fromCore + fromUltra
        if (sources.isEmpty()) return if (auraCore.server != null || playback.connected || servers.accounts.isNotEmpty())
            no.aura.box.t("No playable source was found.") else no.aura.box.t("Connect AuraCore, UltraMax or a media server in Settings to watch.")
        val next = if (request.season != null && request.episode != null) nextEpisode(request) else null
        playVideo(VideoSession(request.title, sources,
            subtitle = request.episodeTitle ?: if (request.season != null) "S${request.season} · E${request.episode}" else request.year,
            artwork = request.artwork,
            audioLanguage = audioLanguage.ifBlank { null },
            subtitleLanguage = subtitleLanguage.ifBlank { null },
            certification = detail?.certification,
            certificationDescriptors = detail?.certificationDescriptors.orEmpty(),
            nextEpisode = next?.let { episode -> { playbackNotice = startVideo(episode) } }))
        return null
    }

    private suspend fun nextEpisode(request: WatchRequest): WatchRequest? {
        val season = request.season ?: return null
        val current = request.episode ?: return null
        val catalog = no.aura.box.Catalog
        val episodes = (catalog.episodes(request.ref, season) as? TmdbResult.Ok)?.value ?: return null
        episodes.filter { it.number > current }.minByOrNull { it.number }?.let {
            return request.copy(episode = it.number, episodeTitle = it.name)
        }
        val details = (catalog.details(request.ref) as? TmdbResult.Ok)?.value
        if (season >= (details?.seasons ?: season)) return null
        val following = (catalog.episodes(request.ref, season + 1) as? TmdbResult.Ok)?.value
            ?.minByOrNull { it.number } ?: return null
        return request.copy(season = season + 1, episode = following.number, episodeTitle = following.name)
    }

    // ---- Fortsett å se (SIMKL) ---------------------------------------------------

    @Composable
    override fun ContinueRow(vertical: Boolean, open: (TmdbTitle) -> Unit) {
        val items = simkl.progress
        if (items.isEmpty()) return
        val card: @Composable (ResumeItem) -> Unit = { item ->
            var artwork by remember(item.id, item.artwork) { mutableStateOf(item.artwork) }
            var target by remember(item.id) { mutableStateOf<TmdbTitle?>(null) }
            var runtime by remember(item.id) { mutableStateOf<Int?>(null) }
            LaunchedEffect(item.id, item.ref, item.season, item.episode) {
                val ref = item.ref ?: return@LaunchedEffect
                val detail = (no.aura.box.Catalog.details(ref) as? TmdbResult.Ok)?.value ?: return@LaunchedEffect
                target = TmdbTitle(detail.ref, detail.title, detail.overview, detail.posterPath, detail.backdropPath,
                    detail.date, detail.voteAverage, detail.voteCount, emptyList())
                runtime = detail.runtimeMinutes
                val season = item.season
                val still = if (season != null && item.episode != null) {
                    (no.aura.box.Catalog.episodes(ref, season) as? TmdbResult.Ok)?.value
                        ?.firstOrNull { it.number == item.episode }?.stillPath
                } else null
                artwork = TmdbImages.url(TmdbImages.STILL, still)
                    ?: TmdbImages.url(TmdbImages.CARD_BACKDROP, detail.backdropPath) ?: item.artwork
            }
            val meta = if (item.season != null && item.episode != null) "S${item.season}.E${item.episode}"
                else runtime?.takeIf { it > 0 }?.let { if (it >= 60) "${it / 60}h ${it % 60}min" else "${it}min" }
            val (source, lit) = rememberHighlight()
            val shape = RoundedCornerShape(21.dp)
            Box((if (vertical) Modifier.fillMaxWidth() else Modifier.width(220.dp)).aspectRatio(16f / 9f).clip(RoundedCornerShape(21.dp)).background(SurfaceColor) 
                .border(2.dp, if (lit) Brand else Color.Transparent, shape)
                .clickable(interactionSource = source, indication = null, enabled = target != null,
                    onClickLabel = t("Watch")) { target?.let(open) }) {
                AsyncImage(artwork, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
                    0f to Color.Black.copy(alpha = .5f), .42f to Color.Transparent, 1f to Color.Black.copy(alpha = .42f))))
                Text(item.title, Modifier.align(Alignment.TopStart).padding(horizontal = 11.dp, vertical = 9.dp),
                    color = Color(0xFFF9F8FF), fontSize = 13.sp, fontWeight = FontWeight.Medium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Box(Modifier.align(Alignment.BottomStart).padding(8.dp).size(28.dp)
                    .clip(CircleShape).background(Color.Black.copy(alpha = .35f)), contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.PlayArrow, null, Modifier.size(15.dp), tint = Color(0xFFF9F8FF))
                }
                val percentage = item.progress.takeIf { it.isFinite() && it > 0f }
                    ?.let { "${kotlin.math.round(it.coerceIn(0f, 1f) * 100).toInt()}%" }
                if (meta != null || percentage != null) {
                    Row(Modifier.align(Alignment.BottomEnd).padding(8.dp).clip(CircleShape).background(Color.Black.copy(alpha = .40f)),
                        verticalAlignment = Alignment.CenterVertically) {
                        meta?.let { Text(it, Modifier.background(Color.White.copy(alpha = .24f)).padding(horizontal = 8.dp, vertical = 4.dp),
                            color = Color(0xFFF9F8FF), fontSize = 10.sp, maxLines = 1) }
                        percentage?.let { Text(it, Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            color = Color(0xFFF9F8FF), fontSize = 10.sp, maxLines = 1) }
                    }
                }
            }
        }
        if (vertical) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(painterResource(Res.drawable.aura_resume), null, Modifier.size(19.dp), tint = Muted)
                    Text(t("Continue watching"), color = Muted, fontWeight = FontWeight.Medium)
                }
                items.forEach { item -> key(item.id) { card(item) } }
            }
        } else {
            Shelf(t("Continue watching")) {
                items(items, key = { it.id }) { item -> card(item) }
            }
        }
    }

    // ---- Innstillinger -----------------------------------------------------------

    @Composable
    override fun SettingsSections(ampEnabled: Boolean) {
        Card("AuraCore") { no.aura.corelink.AuraCoreSettings(auraCore, ::findAuraCore) }
        Card(t("Media servers (Plex, Jellyfin, Emby)")) { ServerSettings(this@JvmExtensions) }
        Card(no.aura.box.t("Playback")) {
            Text(no.aura.box.t("Watch starts the best source within this quality automatically. You can change source, audio and subtitles in the player."), color = Color.LightGray, fontSize = 13.sp)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                PlaybackQuality.entries.forEach { q -> FilterButton(q.label, quality == q) { chooseQuality(q) } }
            }
            val languages = listOf("nb" to "Norsk", "en" to "English", "sv" to "Svenska", "da" to "Dansk")
            Text(t("Audio and language"))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                (listOf("" to t("Automatic")) + languages).forEach { (code, label) ->
                    FilterButton(label, audioLanguage == code) { audioLanguage = code; playbackPrefs.putString("audioLanguage", code) }
                }
            }
            Text(t("Subtitles"))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                (listOf("" to t("Off")) + languages).forEach { (code, label) ->
                    FilterButton(label, subtitleLanguage == code) { subtitleLanguage = code; playbackPrefs.putString("subtitleLanguage", code) }
                }
            }
        }
        Card("UltraMax") { UltraMaxSettings() }
        Card("SIMKL") { SimklSettings() }
        if (ampEnabled) MusicSettings()
    }

    @Composable
    override fun MusicSettings() {
        Card(t("Ambient mode")) { AmbientSettingsPanel(screensaverSettings) }
        Card(t("AuraConnect (AuraAmp on your phone)")) { AuraConnectSettings() }
        Card(t("AuraMusic Companion (AMC)")) { AmcSettings() }
        Card(t("Deezer ARL (Eclipse)")) { DeezerArlSettings() }
        Card(t("Spotify import")) { SpotifySettings() }
    }

    @Composable
    private fun Card(title: String, content: @Composable ColumnScope.() -> Unit) {
        Column(Modifier.widthIn(max = 760.dp).fillMaxWidth().padding(bottom = 18.dp).clip(RoundedCornerShape(12.dp))
            .background(SurfaceColor).padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            content()
        }
    }

    @Composable
    private fun UltraMaxSettings() {
        val scope = rememberCoroutineScope()
        var code by remember { mutableStateOf("") }
        var note by remember { mutableStateOf<String?>(null) }
        if (playback.connected) {
            Text("Tilkoblet. Koden vises aldri etter lagring.", color = Color.LightGray)
            Pill(t("Disconnect")) { scope.launch { playback.disconnect(); note = null } }
        } else {
            Field(t("UltraMax code (8 characters)"), code, { code = it.uppercase().filter { c -> no.aura.os.v2.ultramax.UltraCode.isValidChar(c) }.take(8) }, secret = true)
            Pill(t("Connect"), primary = true) { scope.launch { note = playback.connect(code); if (playback.connected) code = "" } }
        }
        note?.let { Text(it, color = Color.LightGray) }
    }

    @Composable
    private fun SimklSettings() {
        val scope = rememberCoroutineScope()
        var pairing by remember { mutableStateOf(false) }
        var pin by remember { mutableStateOf<SimklPin?>(null) }
        var note by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(pairing) {
            if (!pairing) return@LaunchedEffect
            val code = simkl.client.begin()
            if (code == null) { note = t("Could not get a link code from SIMKL."); pairing = false; return@LaunchedEffect }
            pin = code
            var interval = code.intervalSeconds
            while (true) {
                delay(interval * 1000)
                when (val answer = simkl.client.check(code)) {
                    SimklPinStatus.Pending -> Unit
                    SimklPinStatus.SlowDown -> interval += 5
                    is SimklPinStatus.Failed -> { note = answer.reason; break }
                    is SimklPinStatus.Approved -> { note = if (simkl.connect(answer.token)) null else t("Could not save the SIMKL connection."); break }
                }
            }
            pin = null
            pairing = false
        }
        val uri = androidx.compose.ui.platform.LocalUriHandler.current
        if (!simkl.client.configured) Text("SIMKL er ikke konfigurert i dette bygget (SIMKL_CLIENT_ID).", color = Color.LightGray)
        else if (simkl.connected) {
            Text("Tilkoblet · Import til Min liste og Fortsett å se", color = Color.LightGray)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill(if (simkl.syncing) t("Syncing …") else t("Sync now")) { if (!simkl.syncing) scope.launch { simkl.sync() } }
                Pill(t("Reconnect for watchlist updates")) {
                    scope.launch { simkl.disconnect(); note = t("Connect SIMKL again to enable watchlist updates."); pairing = true }
                }
                Pill(t("Disconnect")) { scope.launch { simkl.disconnect() } }
            }
        } else if (pairing) {
            val code = pin
            if (code == null) Text("Henter koblingskode …")
            else {
                Text(t("Open %s and enter the code:", code.verificationUrl))
                Text(code.userCode, fontSize = 28.sp, fontWeight = FontWeight.ExtraBold, color = Orange)
                Pill(t("Open SIMKL")) { runCatching { uri.openUri(code.verificationUrl) } }
            }
            Pill(t("Cancel")) { pairing = false; pin = null }
        } else Pill(t("Connect SIMKL"), primary = true) { note = null; pairing = true }
        (note ?: simkl.status)?.let { Text(it, color = Color.LightGray) }
    }

    @Composable
    private fun AmcSettings() {
        val scope = rememberCoroutineScope()
        var address by remember { mutableStateOf("") }
        var code by remember { mutableStateOf("") }
        var editing by remember(amc.connected) { mutableStateOf(!amc.connected) }
        if (amc.connected && !editing) {
            Text(t("Connected to %s", amc.serverName ?: "AuraMusic Companion"), color = Color.LightGray)
            Text(t("%s tracks available on the server", amc.tracks.size), color = Color.LightGray)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill(t("Refresh library")) { scope.launch { amc.refresh() } }
                Pill(t("Change server")) { editing = true }
                Pill(t("Disconnect")) { amc.disconnect(); editing = true }
            }
        } else {
            Text("Finn AMC på hjemmenettet, eller skriv inn adressen som vises på AMC-siden.", color = Color.LightGray)
            Pill(if (amc.busy) t("Searching …") else t("Find server")) { if (!amc.busy) scope.launch { amc.discover() } }
            amc.servers.forEach { server ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) { Text(server.name); Text(server.baseUrl, color = Color.LightGray, fontSize = 12.sp) }
                    Pill(t("Choose")) { address = server.baseUrl }
                }
            }
            Field(t("AMC address"), address, { address = it.take(180) })
            Field(t("Six-digit link code"), code, { code = it.filter(Char::isDigit).take(6) }, secret = true)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill(if (amc.busy) t("Connecting …") else t("Connect AMC"), primary = true) {
                    if (!amc.busy) scope.launch { if (amc.pair(address, code)) editing = false }
                }
                if (amc.connected) Pill(t("Cancel")) { editing = false }
            }
        }
        amc.message?.let { Text(it, color = Color.LightGray) }
    }

    @Composable
    private fun AuraConnectSettings() {
        val scope = rememberCoroutineScope()
        var sendTo by remember { mutableStateOf<AuraConnect.PairedDevice?>(null) }
        DisposableEffect(amp) { onDispose { if (amp.pairing != null) amp.closePairing() } }
        LaunchedEffect(amp.pairing) { if (amp.pairing != null) { delay(120_000); amp.closePairing() } }
        LaunchedEffect(Unit) { while (true) { amp.refreshDevices(); amp.expireArlWindow(); delay(1500) } }
        Text("Motta spillelister, fjernstyring og Deezer ARL fra AuraAmp (AuraMusicEngine) på telefonen.", color = Color.LightGray, fontSize = 13.sp)
        amp.request?.let { phone ->
            Text(t("Allow %s to send playlists?", phone))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill(t("Allow")) { amp.decide(true) }
                Pill(t("Allow and receive Deezer ARL")) { amp.decide(true, receiveArl = true) }
                Pill(t("Decline")) { amp.decide(false) }
            }
        } ?: amp.pairing?.let { pairing ->
            val q = runCatching { URI(pairing.qrData).rawQuery }.getOrNull().orEmpty().split('&')
                .associate { it.substringBefore('=') to it.substringAfter('=', "") }
            Text(t("Open AuraConnect on your phone and choose %s. Enter:", env.deviceName))
            Text(pairing.code, fontSize = 30.sp, fontWeight = FontWeight.ExtraBold, color = Orange)
            if (q["host"] != null && q["port"] != null) Text(t("Manual address  %s", "${q["host"]}:${q["port"]}"), color = Color.LightGray)
            amp.sas?.let { Text(t("Check code  %s", it)) }
            Pill(t("Cancel pairing")) { amp.closePairing() }
        } ?: Pill(t("Connect phone"), primary = true) { scope.launch { amp.start(showCode = true) } }
        amp.devices.forEach { phone ->
            Text(phone.name, fontWeight = FontWeight.SemiBold)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill(t("Receive Deezer ARL"), primary = amp.credentialDevice == phone.deviceId) { amp.allowArlFrom(phone) }
                if (amp.arlConfigured) Pill(t("Send Deezer ARL")) { sendTo = phone }
                Pill(t("Remove device")) { amp.forget(phone.deviceId) }
            }
        }
        amp.message?.let { Text(it, color = Color.LightGray) }
        sendTo?.let { phone ->
            AlertDialog(onDismissRequest = { sendTo = null }, title = { Text(t("Send the Deezer ARL to %s?", phone.name)) },
                text = { Text("Koden gir tilgang til Deezer-kontoen din.") },
                confirmButton = { Pill(t("Send")) { amp.sendArlTo(phone); sendTo = null } },
                dismissButton = { Pill(t("Cancel")) { sendTo = null } })
        }
    }

    @Composable
    private fun DeezerArlSettings() {
        var editing by remember { mutableStateOf(false) }
        var token by remember { mutableStateOf("") }
        var message by remember { mutableStateOf<String?>(null) }
        Text(if (amp.arlConfigured) t("ARL saved · Eclipse") else t("No Deezer ARL saved"), color = Color.LightGray)
        if (editing) {
            Field(t("Deezer ARL"), token, { token = it.take(256) }, secret = true)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill(t("Save")) { if (amp.saveArl(token)) { token = ""; editing = false; message = null } else message = t("Check that the ARL code is complete.") }
                Pill(t("Cancel")) { token = ""; editing = false; message = null }
            }
        } else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill(if (amp.arlConfigured) t("Change ARL") else t("Add ARL")) { editing = true }
            if (amp.arlConfigured) Pill(t("Remove ARL")) { amp.clearArl(); message = null }
        }
        message?.let { Text(it, color = Color.LightGray) }
    }

    @Composable
    private fun SpotifySettings() {
        val scope = rememberCoroutineScope()
        Text("Importer spillelister fra Spotify til AuraAmp (innlogging med PKCE, ingen hemmelig nøkkel).", color = Color.LightGray, fontSize = 13.sp)
        if (!spotify.configured) Text("Spotify er ikke konfigurert i dette bygget (SPOTIFY_CLIENT_ID).", color = Color.LightGray)
        else Pill(if (spotify.busy) t("Waiting for Spotify …") else if (spotify.connected) t("Reload playlists") else t("Sign in with Spotify"), primary = !spotify.connected) {
            if (!spotify.busy) scope.launch { spotify.login() }
        }
        spotify.playlists.forEach { list ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                AsyncImage(list.image, null, Modifier.size(40.dp).clip(RoundedCornerShape(6.dp)).background(Night), contentScale = ContentScale.Crop)
                Column(Modifier.weight(1f)) { Text(list.name, maxLines = 1, overflow = TextOverflow.Ellipsis); Text(t("%s tracks", list.tracks), color = Color.LightGray, fontSize = 12.sp) }
                Pill(if (amp.playlists.any { it.id == "spotify:${list.id}" }) t("Import again") else t("Import")) { scope.launch { spotify.import(list) } }
            }
        }
        spotify.message?.let { Text(it, color = Color.LightGray) }
    }
}

@Composable
internal fun Field(label: String, value: String, change: (String) -> Unit, secret: Boolean = false) =
    OutlinedTextField(value, change, Modifier.widthIn(max = 420.dp).fillMaxWidth(), label = { Text(label) }, singleLine = true,
        visualTransformation = if (secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None)

