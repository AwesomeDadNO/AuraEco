package no.aura.box.jvm

import no.aura.compat.oneDecimal
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import no.aura.box.Device
import no.aura.box.LocalPlatform
import no.aura.box.t
import no.aura.box.ui.*
import no.aura.os.v2.mediaserver.EntryType
import no.aura.os.v2.mediaserver.LibraryType
import no.aura.os.v2.mediaserver.MediaEntry
import no.aura.os.v2.mediaserver.MediaLibrary
import no.aura.os.v2.mediaserver.ServerAccount
import no.aura.compat.JSONArray
import no.aura.compat.JSONObject
import no.aura.compat.URLEncoder
import kotlin.math.abs

// AuraAmp inside AuraBox, after the AuraAmp app: home (Trending, Playlists for you, New charts), artist pages
// (Overview / Releases / Similar artists / About), playlist and album pages with a track table, browsing of the
// AuraMusic Companion (AMC) library and Plex/Jellyfin/Emby music, a "Now playing" card with a waveform, My Library,
// and a player bar across the AuraAmp area. Navigation is text tabs with a sliding line, not pills.


internal data class AmpFollowedArtist(val name: String, val image: String? = null)

/** Recently played, liked songs and followed artists, kept on the device. */
internal class AmpLibrary(private val prefs: JvmPrefs) {
    var onFavoriteChanged: (AmpTrack, Boolean) -> Unit = { _, _ -> }
    var onArtistChanged: (String, Boolean) -> Unit = { _, _ -> }

    fun applySyncedLikes(tracks: List<AmpTrack>, artists: Map<String, AmpFollowedArtist>, serverId: String) {
        val tracksKey = "aurasync.$serverId.tracks"
        val artistsKey = "aurasync.$serverId.artists"
        val syncedTracks = prefs.getString(tracksKey).orEmpty().lines().toSet()
        val syncedArtists = prefs.getString(artistsKey).orEmpty().lines().toSet()
        favorites = (favorites.filterNot { it.id in syncedTracks } + tracks).distinctBy { it.id }
        followed = (followed - syncedArtists) + artists.keys
        followedArtists = (followedArtists - syncedArtists) + artists
        write("favorites", favorites)
        prefs.putString("followed", followed.joinToString("\n"))
        prefs.putString(tracksKey, tracks.joinToString("\n") { it.id })
        prefs.putString(artistsKey, artists.keys.joinToString("\n"))
        saveFollowedArtists()
    }
    var recent by mutableStateOf(read("recent"))
        private set
    var favorites by mutableStateOf(read("favorites"))
        private set
    var followed by mutableStateOf(prefs.getString("followed")?.split('\n')?.filter { it.isNotBlank() }?.toSet().orEmpty())
        private set
    var followedArtists by mutableStateOf(readFollowedArtists())
        private set

    private fun readFollowedArtists(): Map<String, AmpFollowedArtist> = runCatching {
        val rows = JSONArray(prefs.getString("followedArtists") ?: "[]")
        (0 until rows.length()).mapNotNull { index ->
            val row = rows.optJSONObject(index) ?: return@mapNotNull null
            val key = row.optString("key").takeIf(String::isNotBlank) ?: return@mapNotNull null
            val name = row.optString("name").takeIf(String::isNotBlank) ?: return@mapNotNull null
            key to AmpFollowedArtist(name, publicHttps(row.optString("image")))
        }.toMap()
    }.getOrDefault(emptyMap())

    fun rememberFollowedArtist(key: String, name: String, image: String? = null) {
        if (key !in followed || name.isBlank()) return
        // Server artwork can be an authenticated relay URL that expires, so resolve it again on Home.
        val persistentImage = if (key.startsWith("deezer:") || key.startsWith("name:")) publicHttps(image) else null
        val metadata = AmpFollowedArtist(name, persistentImage ?: followedArtists[key]?.image)
        if (followedArtists[key] == metadata) return
        followedArtists = followedArtists + (key to metadata)
        saveFollowedArtists()
    }

    private fun saveFollowedArtists() {
        prefs.putString("followedArtists", JSONArray(followedArtists.map { (key, artist) ->
            JSONObject().put("key", key).put("name", artist.name).put("image", artist.image.orEmpty())
        }).toString())
    }

    private fun read(key: String): List<AmpTrack> = runCatching {
        val rows = JSONArray(prefs.getString(key) ?: "[]")
        (0 until rows.length()).mapNotNull { i -> rows.optJSONObject(i)?.let { o ->
            AmpTrack(o.getString("id"), o.optString("title"), o.optString("artist"), o.optString("cover").ifBlank { null },
                o.optString("preview").ifBlank { null }, o.optString("url").ifBlank { null }, album = o.optString("album").ifBlank { null },
                durationSec = o.optInt("duration").takeIf { it > 0 }, artistId = o.optString("artistId").ifBlank { null })
        } }
    }.getOrDefault(emptyList())
    private fun write(key: String, list: List<AmpTrack>) = prefs.putString(key, JSONArray(list.filter { it.server == null }.map { tr ->
        JSONObject().put("id", tr.id).put("title", tr.title).put("artist", tr.artist).put("cover", tr.cover.orEmpty())
            .put("preview", tr.preview.orEmpty()).put("url", tr.directUrl.orEmpty()).put("album", tr.album.orEmpty())
            .put("duration", tr.durationSec ?: 0).put("artistId", tr.artistId.orEmpty())
    }).toString())
    fun localFavoritesSnapshot(): String = JSONArray(favorites.filter { it.server == null }.map { track ->
        JSONObject().put("id", track.id).put("title", track.title).put("artist", track.artist)
            .put("album", track.album.orEmpty()).put("duration", track.durationSec ?: 0)
            .put("artistId", track.artistId.orEmpty()).put("cover", publicHttps(track.cover).orEmpty())
    }).toString()

    fun localArtistsSnapshot() = followed.sorted().joinToString("\n")

    fun restoreLocalMusic(favoriteRows: String?, artistRows: String?) {
        if (favoriteRows != null && runCatching { JSONArray(favoriteRows) }.isSuccess &&
            prefs.putString("favorites", favoriteRows)) favorites = read("favorites")
        if (artistRows != null && prefs.putString("followed", artistRows)) {
            followed = artistRows.lineSequence().filter(String::isNotBlank).toSet()
            followedArtists = followedArtists.filterKeys { it in followed }
            saveFollowedArtists()
        }
    }

    fun played(tr: AmpTrack) { recent = (listOf(tr) + recent.filterNot { it.id == tr.id }).take(60); write("recent", recent) }
    fun isFavorite(tr: AmpTrack) = favorites.any { it.id == tr.id }
    fun toggleFavorite(tr: AmpTrack) {
        favorites = if (isFavorite(tr)) favorites.filterNot { it.id == tr.id } else listOf(tr) + favorites
        write("favorites", favorites)
        onFavoriteChanged(tr, isFavorite(tr))
    }
    fun toggleFollow(key: String) {
        followed = if (key in followed) followed - key else followed + key
        prefs.putString("followed", followed.joinToString("\n"))
        onArtistChanged(key, key in followed)
        if (key !in followed && key in followedArtists) {
            followedArtists = followedArtists - key
            saveFollowedArtists()
        }
    }
}

// ---- Navigation -----------------------------------------------------------------------------------------------

private enum class AmpTab(val en: String) { Home("Home"), Discover("Discover"), Radio("Radio"), Library("AMC library"), Servers("Media servers"), Downloads("Downloads"), Liked("Liked songs"), Recent("Recently played") }

/** Pages opened on top of a tab. */
private sealed interface AmpRoute {
    /** A playlist or album: the track table page. */
    data class Collection(val title: String, val kind: String, val cover: String?, val description: String?, val crumb: String,
        val load: suspend () -> List<AmpTrack>) : AmpRoute
    data class Artist(val name: String, val deezerId: String? = null, val amcId: String? = null,
        val server: Pair<ServerAccount, MediaEntry>? = null, val image: String? = null) : AmpRoute
    data class ServerLibrary(val account: ServerAccount, val library: MediaLibrary) : AmpRoute
}

/** Text tabs with a line that slides to the selected one. */
@Composable
private fun SlidingTabs(labels: List<String>, selected: Int, modifier: Modifier = Modifier, onSelect: (Int) -> Unit) {
    Row(modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        labels.forEachIndexed { index, label ->
            FilterButton(label, selected = index == selected, selectedColor = Color(0xFFF9F8FF)) { onSelect(index) }
        }
    }
}

@Composable
private fun CircleIcon(icon: ImageVector, label: String, light: Boolean = false, size: Dp = 42.dp, ring: Boolean = false, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val (source, lit) = rememberHighlight()
    Box(modifier.size(size).clip(CircleShape).background(if (light) Color.White else if (lit) Color(0xFF383C3F) else PillDark)
        .then(if (ring) Modifier.border(2.5.dp, Orange, CircleShape) else Modifier)
        .hoverable(source).clickable(interactionSource = source, indication = null, onClickLabel = label, onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(icon, label, Modifier.size(size * .46f), tint = if (light) Night else Color.White)
    }
}

private fun durationText(sec: Int?) = sec?.let { "${it / 60}:${(it % 60).toString().padStart(2, '0')}" }
private fun totalText(tracks: List<AmpTrack>): String? {
    val m = tracks.sumOf { it.durationSec ?: 0 } / 60
    return if (m <= 0) null else if (m >= 60) t("%s h %s min", m / 60, m % 60) else t("%s min", m)
}
private fun compactNumber(n: Int) = when { n >= 1_000_000 -> (n / 1e6).oneDecimal() + "M"; n >= 1_000 -> (n / 1e3).oneDecimal() + "k"; else -> n.toString() }

// ---- Page --------------------------------------------------------------------------------------------------

@Composable
private fun ampCardSize(size: Dp): Dp = if (LocalPlatform.current.device == Device.TV) size * .75f else size

@Composable
internal fun AmpPage(ext: JvmExtensions, openSettings: () -> Unit, query: String) {
    var tab by remember { mutableStateOf(AmpTab.Home) }
    val stack = remember(query.trim()) { mutableStateListOf<AmpRoute>() }
    var chart by remember { mutableStateOf<List<AmpTrack>?>(null) }
    var playlists by remember { mutableStateOf<List<DeezerPlaylist>>(emptyList()) }
    var albums by remember { mutableStateOf<List<AmpTrack>>(emptyList()) }
    var popular by remember { mutableStateOf<List<AmpTrack>>(emptyList()) }
    LaunchedEffect(Unit) { chart = discoverNewTrendingMusic() }
    LaunchedEffect(Unit) { playlists = chartPlaylists() }
    LaunchedEffect(Unit) { albums = discoverReleases() }
    LaunchedEffect(Unit) { popular = discoverMusic("") }

    val keyboard = LocalSoftwareKeyboardController.current
    fun open(route: AmpRoute) {
        if (query.isNotBlank()) keyboard?.hide()
        stack.add(route)
    }
    fun back() { if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex) }
    val artistRequest = ext.ampArtistRequest
    LaunchedEffect(artistRequest) {
        if (artistRequest != null) {
            stack.clear()
            tab = AmpTab.Home
            val saved = ext.ampLibrary.followedArtists["deezer:$artistRequest"]
            val artist = saved ?: deezerArtist(artistRequest)?.let { AmpFollowedArtist(it.name, it.picture) }
            open(AmpRoute.Artist(artist?.name ?: t("Artist"), deezerId = artistRequest, image = artist?.image))
            ext.ampArtistRequest = null
        }
    }
    val playlistRequest = ext.ampPlaylistRequest
    LaunchedEffect(playlistRequest) {
        if (playlistRequest != null) {
            ext.amp.playlists.firstOrNull { it.id == playlistRequest }?.let { playlist ->
                val tracks = playlist.tracks.map { it.toAmpTrack() }
                val cover = tracks.firstNotNullOfOrNull { it.cover }
                stack.clear()
                open(AmpRoute.Collection(playlist.title, t("Playlist"), cover,
                    playlist.description.ifBlank { null }, t("Your library")) { tracks })
            }
            ext.ampPlaylistRequest = null
        }
    }
    no.aura.box.PlatformBackHandler(stack.isNotEmpty() && ext.ampPlayerMode == null) { back() }
    val syncScope = rememberCoroutineScope()
    val tabs = AmpTab.entries
    val sectionHeader: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            AmpHero(ext.player, playlists.firstOrNull(), chart.orEmpty(), albums.firstOrNull(), popular, ::open)
            Row(verticalAlignment = Alignment.CenterVertically) {
                SlidingTabs(tabs.map { t(it.en) }, tabs.indexOf(tab), Modifier.weight(1f)) {
                    stack.clear()
                    tab = tabs[it]
                }
                if (ext.auraSyncServer != null && (tab == AmpTab.Liked || tab == AmpTab.Home)) {
                    Pill(t("Sync now")) { syncScope.launch { ext.refreshAuraMusicSync() } }
                }
                if (no.aura.box.LocalProfileSettingsAccess.current) CircleIcon(Icons.Rounded.Settings, t("AuraConnect, AMC and Spotify"), size = 38.dp,
                    onClick = openSettings)
            }
        }
    }
    val route = stack.lastOrNull()
    when {
        route is AmpRoute.Collection -> CollectionPage(ext, route, ::back)
        route is AmpRoute.Artist -> ArtistPage(ext, route, ::open, ::back)
        route is AmpRoute.ServerLibrary -> ServerArtists(ext, route, ::open, ::back)
        query.isNotBlank() -> SearchResults(ext, query.trim(), ::open)
        else -> when (tab) {
            AmpTab.Home -> AmpHome(ext, chart, playlists, ::open, sectionHeader)
            AmpTab.Discover -> AmpDiscover(ext, ::open, sectionHeader)
            AmpTab.Radio -> AmpRadio(::open, sectionHeader)
            AmpTab.Library -> AmcLibrary(ext, ::open, openSettings, sectionHeader)
            AmpTab.Servers -> ServerMusic(ext, ::open, openSettings, sectionHeader)
            AmpTab.Downloads -> AmpDownloads(ext, sectionHeader)
            AmpTab.Liked -> StaticTracks(ext, t("Liked songs"), ext.ampLibrary.favorites, t("Tap the heart on a song to like it."), ::open, sectionHeader)
            AmpTab.Recent -> StaticTracks(ext, t("Recently played"), ext.ampLibrary.recent, t("Nothing played yet."), ::open, sectionHeader)
        }
    }
}

@Composable
internal fun AmpSidebar(ext: JvmExtensions) {
    var showQueue by remember { mutableStateOf<Boolean?>(null) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        NowPlayingCard(ext.player, onModeChange = { ext.ampPlayerMode = it },
            onPlayOn = { ext.amp.showPlayOn = true }, flat = true)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(true to t("Queue"), false to t("Playlists")).forEach { (queue, label) ->
                val (interaction, highlighted) = rememberHighlight()
                val selected = showQueue == queue
                Text(label, Modifier.clip(CircleShape)
                    .background(if (selected) Color(0xFFF9F8FF) else Color.Transparent)
                    .hoverable(interaction).clickable(interactionSource = interaction, indication = null) {
                        showQueue = queue.takeUnless { selected }
                    }.padding(horizontal = 9.dp, vertical = 7.dp),
                    color = if (selected) Night else if (highlighted) Brand else Color.White, fontSize = 12.sp)
            }
        }
        showQueue?.let { queue ->
            LibraryPanel(ext, Modifier.height(146.dp), queue) { id ->
                ext.openMusicPlaylist(id)
                showQueue = null
            }
        }
    }
}

private data class AmpHeroItem(val label: String, val title: String, val artist: String?, val cover: String?,
    val play: suspend () -> List<AmpTrack>, val route: AmpRoute? = null)

@Composable
private fun AmpHero(player: AmpPlayer, playlist: DeezerPlaylist?, trending: List<AmpTrack>,
    album: AmpTrack?, popular: List<AmpTrack>, open: (AmpRoute) -> Unit) {
    val songs = trending.distinctBy { it.id }
    val trendingTrack = songs.firstOrNull()
    val popularTrack = popular.firstOrNull { it.id != trendingTrack?.id } ?: popular.firstOrNull()
    val cards = listOfNotNull(
        playlist?.let { p -> AmpHeroItem(t("Trending playlist"), p.title, null, p.picture, { playlistTracks(p) },
            AmpRoute.Collection(p.title, t("Playlist"), p.picture, null, t("Deezer charts")) { playlistTracks(p) }) },
        trendingTrack?.let { AmpHeroItem(t("Trending song"), it.title, it.artist, it.cover, { songs }) },
        album?.let { r -> AmpHeroItem(t("Trending album"), r.title, r.artist, r.cover, { releaseTracks(r) },
            AmpRoute.Collection(r.title, t("Album"), r.cover, r.artist, t("Deezer charts")) { releaseTracks(r) }) },
        popularTrack?.let { track -> AmpHeroItem(t("Popular song"), track.title, track.artist, track.cover,
            { listOf(track) + popular.filter { it.id != track.id } }) },
    )
    if (cards.isEmpty()) {
        Box(Modifier.fillMaxWidth().height(145.dp).clip(RoundedCornerShape(22.dp)).background(SurfaceColor),
            contentAlignment = Alignment.Center) { Text(t("Loading music …"), color = Muted) }
        return
    }
    var index by remember(cards.map { it.label }) { mutableIntStateOf(0) }
    val active = cards[index]
    LaunchedEffect(cards.map { it.label }, index) {
        if (cards.size > 1) {
            delay(HomeHeroRotateMs)
            index = nextHeroIndex(index, cards.size)
        }
    }
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    fun playCard() {
        if (busy) return
        busy = true
        scope.launch {
            try { active.play().takeIf { it.isNotEmpty() }?.let { player.play(it, 0) } }
            finally { busy = false }
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth().heroNavigation(cards.size) { step ->
        index = nextHeroIndex(index, cards.size, step)
    }) {
        val peek = if (cards.size > 1) maxWidth * .17f else 0.dp
        val height = ((maxWidth - peek) * .515f).coerceIn(160.dp, 520.dp)
        val shape = RoundedCornerShape(22.dp)
        Box(Modifier.fillMaxWidth().height(height + 20.dp)) {
            for (step in minOf(2, cards.lastIndex) downTo 1) {
                val behindIndex = (index + step) % cards.size
                Box(Modifier.align(Alignment.BottomEnd).padding(end = if (step == 1 && cards.size > 2) peek * .47f else 0.dp, bottom = 16.dp)
                    .width(peek + 54.dp).height(height * (if (step == 1) .85f else .74f)).clip(shape).background(SurfaceColor)
                    .clickable(onClickLabel = cards[behindIndex].label) { index = behindIndex }) {
                    AsyncImage(cards[behindIndex].cover, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = if (step == 1) .24f else .45f)))
                }
            }
            Box(Modifier.align(Alignment.BottomStart).padding(end = peek).fillMaxWidth().height(height).clip(shape).background(SurfaceColor)) {
                Crossfade(active.cover, animationSpec = tween(380), label = "Featured artwork") { cover ->
                    AsyncImage(cover, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                }
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
                    0f to Color.Black.copy(alpha = .24f), .35f to Color.Transparent, 1f to Color.Black.copy(alpha = .88f))))
                Text(active.label, Modifier.align(Alignment.TopStart).padding(14.dp).clip(CircleShape)
                    .background(Color.Black.copy(alpha = .38f)).padding(horizontal = 10.dp, vertical = 4.dp), fontSize = 12.sp)
                Row(Modifier.align(Alignment.BottomStart).padding(14.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    CircleIcon(Icons.Rounded.PlayArrow, t("Play"), size = 38.dp) { playCard() }
                    Column(Modifier.weight(1f)) {
                        Text(active.title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        active.artist?.let { Text(it, color = Color(0xFFF9F8FF), maxLines = 1, fontSize = 12.sp) }
                    }
                    active.route?.let { route -> CircleIcon(Icons.Rounded.MoreHoriz, t("More info"), size = 34.dp) { open(route) } }
                }
            }
            if (cards.size > 1) Row(Modifier.align(Alignment.TopEnd), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                cards.forEachIndexed { i, card ->
                    Box(Modifier.size(13.dp).clip(CircleShape).clickable(onClickLabel = card.label) { index = i },
                        contentAlignment = Alignment.Center) {
                        Box(Modifier.size(if (i == index) 7.dp else 5.dp).background(Color.White.copy(alpha = if (i == index) 1f else .28f), CircleShape))
                    }
                }
            }
        }
    }
}

@Composable
private fun AmpHome(ext: JvmExtensions, chart: List<AmpTrack>?, playlists: List<DeezerPlaylist>, open: (AmpRoute) -> Unit,
    header: @Composable () -> Unit) {
    fun route(p: DeezerPlaylist) = AmpRoute.Collection(p.title, t("Playlist"), p.picture, null, t("Deezer charts")) { playlistTracks(p) }
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(14.dp),
        contentPadding = PaddingValues(bottom = 16.dp)) {
        item("amp-header") { header() }
        item("for-you") {
            Shelf(t("Playlists for you"), spacing = 11.dp) {
                items(ext.amp.playlists, key = { "own:${it.id}" }) { p ->
                    val tracks = p.tracks.map { it.toAmpTrack() }
                    val cover = tracks.firstNotNullOfOrNull { it.cover }
                    PlaylistCard(p.title, t("%s tracks", p.tracks.size), cover,
                        { open(AmpRoute.Collection(p.title, t("Playlist"), cover, p.description.ifBlank { null }, t("Your library")) { tracks }) }) {
                        ext.player.play(tracks, 0)
                    }
                }
                items(playlists, key = { "dz:${it.id}" }) { p ->
                    val scope = rememberCoroutineScope()
                    PlaylistCard(p.title, t("%s tracks", p.tracks), p.picture, { open(route(p)) }) {
                        scope.launch { playlistTracks(p).takeIf { it.isNotEmpty() }?.let { ext.player.play(it, 0) } }
                    }
                }
            }
        }
        if (ext.ampLibrary.followed.isNotEmpty()) item("followed-artists") {
            Shelf(t("Followed artists"), spacing = 11.dp) {
                items(ext.ampLibrary.followed.toList(), key = { it }) { key ->
                    FollowedArtistTile(ext, key, open)
                }
            }
        }
        item("charts") {
            val tracks = chart?.take(20)
            if (tracks == null) StatusText(t("Loading music …"))
            else Shelf(t("New & trending songs"), spacing = 11.dp) {
                items(tracks, key = { it.id }) { track -> NewSongCard(ext, tracks, track, open) }
            }
        }
        if (ext.amc.connected && ext.amc.tracks.isNotEmpty()) item("amc") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SectionTitle(t("From %s", ext.amc.serverName ?: "AuraMusic Companion"))
                ext.amc.tracks.take(10).forEachIndexed { i, track -> TrackRow(ext, ext.amc.tracks, i, track, open) }
            }
        }
    }
}

@Composable
private fun FollowedArtistTile(ext: JvmExtensions, key: String, open: (AmpRoute) -> Unit) {
    val saved = ext.ampLibrary.followedArtists[key]
    val fallback = key.substringAfter(':')
    var route by remember(key) {
        mutableStateOf(when {
            key.startsWith("deezer:") -> AmpRoute.Artist(saved?.name ?: fallback, deezerId = fallback, image = saved?.image)
            key.startsWith("amc:") -> AmpRoute.Artist(saved?.name ?: fallback, amcId = fallback)
            else -> AmpRoute.Artist(saved?.name ?: fallback, image = saved?.image)
        })
    }
    val server = ext.servers.accounts.firstOrNull { key.startsWith("${it.key}:") }
    LaunchedEffect(key, ext.amc.connected, server?.key, saved) {
        route = when {
            key.startsWith("deezer:") -> {
                val artist = if (saved?.image == null) deezerArtist(fallback) else null
                if (artist != null) ext.ampLibrary.rememberFollowedArtist(key, artist.name, artist.picture)
                AmpRoute.Artist(artist?.name ?: saved?.name ?: fallback, deezerId = fallback, image = artist?.picture ?: saved?.image)
            }
            key.startsWith("amc:") -> {
                val artist = if (ext.amc.connected) ext.amc.libraryArtist(fallback)?.first else null
                if (artist != null && saved == null) ext.ampLibrary.rememberFollowedArtist(key, artist.name)
                AmpRoute.Artist(artist?.name ?: saved?.name ?: fallback, amcId = fallback, image = artist?.image)
            }
            server != null -> {
                val entry = MediaEntry(key.removePrefix("${server.key}:"), saved?.name ?: fallback, EntryType.ARTIST)
                AmpRoute.Artist(entry.title, server = server to entry)
            }
            else -> AmpRoute.Artist(saved?.name ?: fallback, image = saved?.image)
        }
    }
    ArtistTile(route.name, route.image) { open(route) }
}

@Composable
private fun PlaylistCard(title: String, size: String, picture: String?, open: () -> Unit, play: () -> Unit) {
    Box(Modifier.size(ampCardSize(if (LocalMetrics.current.compact) 123.dp else 153.dp)).clip(RoundedCornerShape(20.dp)).background(SurfaceColor).clickable(onClick = open)) {
        if (picture != null) AsyncImage(picture, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(Color(0xFFE8697F), Color(0xFF6B7BFF)))))
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color(0x77000000), .4f to Color.Transparent)))
        Row(Modifier.fillMaxWidth().padding(14.dp)) {
            Text(title, Modifier.weight(1f), fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(size, fontSize = 10.sp, color = Color(0xFFEDEFF0))
        }
        Box(Modifier.align(Alignment.BottomEnd).padding(12.dp)) {
            CircleIcon(Icons.Rounded.PlayArrow, t("Play %s", title), size = 32.dp, onClick = play)
        }
    }
}

@Composable
private fun NewSongCard(ext: JvmExtensions, tracks: List<AmpTrack>, track: AmpTrack, open: (AmpRoute) -> Unit) {
    val size = ampCardSize(if (LocalMetrics.current.compact) 116.dp else 143.dp)
    Box(Modifier.size(size).clip(RoundedCornerShape(18.dp)).background(PillDark).clickable { ext.player.play(tracks, tracks.indexOf(track).coerceAtLeast(0)) }) {
        track.cover?.let { AsyncImage(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color.Transparent, .45f to Color(0x33000000), 1f to Color(0xE8000000))))
        Column(Modifier.align(Alignment.BottomStart).padding(12.dp).fillMaxWidth(.78f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(track.title, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(track.artist, color = Color(0xFFD5DADC), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Box(Modifier.align(Alignment.BottomEnd).padding(10.dp)) {
            CircleIcon(Icons.Rounded.PlayArrow, t("Play %s", track.title), size = 30.dp) {
                ext.player.play(tracks, tracks.indexOf(track).coerceAtLeast(0))
            }
        }
        Box(Modifier.align(Alignment.TopEnd).padding(4.dp)) { TrackMenu(ext, track, open) }
    }
}

// ---- Track rows and tables -----------------------------------------------------------------------------------

@Composable
private fun TrackMenu(ext: JvmExtensions, tr: AmpTrack, open: (AmpRoute) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Box {
        CircleIcon(Icons.Rounded.MoreHoriz, t("More"), size = 38.dp) { menu = true }
        DropdownMenu(menu, { menu = false }) {
            DropdownMenuItem({ Text(t("Add to queue")) }, { ext.player.add(tr); menu = false }, leadingIcon = { Icon(Icons.AutoMirrored.Rounded.QueueMusic, null) })
            if (ext.amc.connected && ext.amc.musicStatus.download && ext.amc.musicStatus.canDownload && !tr.album.isNullOrBlank()) {
                DropdownMenuItem({ Text(t("Download album to AuraMusic Companion")) }, {
                    menu = false; scope.launch { ext.amc.requestDownload(tr.artist, tr.album.orEmpty()) }
                }, leadingIcon = { Icon(Icons.Rounded.Download, null) })
            }
            if (tr.artist.isNotBlank()) DropdownMenuItem({ Text(t("Go to artist")) }, { menu = false; open(AmpRoute.Artist(tr.artist, deezerId = tr.artistId)) },
                leadingIcon = { Icon(Icons.Rounded.Person, null) })
            val liked = ext.ampLibrary.isFavorite(tr)
            DropdownMenuItem({ Text(if (liked) t("Remove from liked songs") else t("Add to liked songs")) }, { ext.ampLibrary.toggleFavorite(tr); menu = false },
                leadingIcon = { Icon(Icons.Rounded.Favorite, null) })
        }
    }
}

/** A "New charts" row: cover, title/artist, album, duration, heart, play/pause, more. */
@Composable
private fun TrackRow(ext: JvmExtensions, tracks: List<AmpTrack>, i: Int, tr: AmpTrack, open: (AmpRoute) -> Unit) {
    val player = ext.player
    val current = player.queue.getOrNull(player.index)?.id == tr.id
    val wide = !LocalMetrics.current.compact
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable { player.play(tracks, i) }.padding(vertical = 5.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Cover(tr.cover, 52.dp, 14.dp)
        Column(Modifier.weight(1.3f)) {
            Text(tr.title, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, color = if (current) Orange else Color.White)
            Text(tr.artist, color = Muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (wide) Text(tr.album.orEmpty(), Modifier.weight(1f), color = Color(0xFFD5DADC), fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (wide) Text(durationText(tr.durationSec).orEmpty(), Modifier.width(56.dp), color = Color(0xFFD5DADC), fontSize = 14.sp)
        HeartButton(ext, tr)
        CircleIcon(if (current && player.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (current && player.playing) t("Pause") else t("Play"),
            light = current, size = 38.dp) { if (current) player.toggle() else player.play(tracks, i) }
        TrackMenu(ext, tr, open)
    }
}

@Composable
private fun HeartButton(ext: JvmExtensions, tr: AmpTrack, mint: Boolean = false) {
    val fav = ext.ampLibrary.isFavorite(tr)
    IconButton({ ext.ampLibrary.toggleFavorite(tr) }) {
        Icon(if (fav) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, if (fav) t("Remove from liked songs") else t("Add to liked songs"),
            tint = if (fav) (if (mint) Mint else Heart) else Color(0xFFD5DADC))
    }
}

@Composable
private fun Cover(url: String?, size: Dp, radius: Dp, round: Boolean = false) {
    Box(Modifier.size(size).clip(if (round) CircleShape else RoundedCornerShape(radius)).background(PillDark), contentAlignment = Alignment.Center) {
        if (url != null) AsyncImage(url, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Icon(Icons.Rounded.MusicNote, null, Modifier.size(size * .4f), tint = Orange)
    }
}

/** The playlist/album page's table: # · title · album · duration · heart · play · more. */
private fun LazyListScope.trackTable(ext: JvmExtensions, tracks: List<AmpTrack>, open: (AmpRoute) -> Unit, wide: Boolean) {
    if (wide) item("head") {
        Column {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("#", Modifier.width(26.dp), color = Muted, fontSize = 12.sp)
                Text(t("TITLE"), Modifier.weight(1.4f).padding(start = 60.dp), color = Muted, fontSize = 12.sp, letterSpacing = 1.sp)
                Text(t("ALBUM"), Modifier.weight(1f), color = Muted, fontSize = 12.sp, letterSpacing = 1.sp)
                Box(Modifier.width(56.dp)) { Icon(Icons.Rounded.Schedule, t("Duration"), Modifier.size(18.dp), tint = Muted) }
                Spacer(Modifier.width(140.dp))
            }
            HorizontalDivider(color = Color(0x1FFFFFFF))
        }
    }
    itemsIndexed(tracks, key = { i, tr -> "$i:${tr.id}" }) { i, tr ->
        val player = ext.player
        val current = player.queue.getOrNull(player.index)?.id == tr.id
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable { player.play(tracks, i) }.padding(horizontal = 4.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("${i + 1}", Modifier.width(26.dp), color = if (current) Orange else Color(0xFFD5DADC), fontSize = 14.sp)
            Cover(tr.cover, 46.dp, 10.dp)
            Column(Modifier.weight(1.4f)) {
                Text(tr.title, color = if (current) Orange else Color.White, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(tr.artist, color = Muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (wide) Text(tr.album.orEmpty(), Modifier.weight(1f), color = Color(0xFFD5DADC), fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (wide) Text(durationText(tr.durationSec).orEmpty(), Modifier.width(56.dp), color = Color(0xFFD5DADC), fontSize = 14.sp)
            HeartButton(ext, tr, mint = true)
            CircleIcon(if (current && player.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, t("Play"), light = current, size = 36.dp) {
                if (current) player.toggle() else player.play(tracks, i)
            }
            TrackMenu(ext, tr, open)
        }
    }
}

// ---- Playlist / album page -------------------------------------------------------------------------------

@Composable
private fun CollectionPage(ext: JvmExtensions, route: AmpRoute.Collection, back: () -> Unit) {
    var tracks by remember(route) { mutableStateOf<List<AmpTrack>?>(null) }
    LaunchedEffect(route) { tracks = route.load() }
    val list = tracks
    val wide = !LocalMetrics.current.compact
    val cover = route.cover ?: list?.firstNotNullOfOrNull { it.cover }
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(14.dp), contentPadding = PaddingValues(bottom = 16.dp)) {
        item("hero") {
            Box(Modifier.fillMaxWidth().clip(PanelShape).background(SurfaceColor)) {
                if (cover != null) AsyncImage(cover, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop, alpha = .28f)
                Box(Modifier.matchParentSize().background(Brush.horizontalGradient(0f to SurfaceColor, .5f to SurfaceColor.copy(alpha = .75f), 1f to Color.Transparent)))
                Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(route.crumb, Modifier.clickable(onClick = back), color = Muted, fontSize = 14.sp)
                        Text("/", color = Muted, fontSize = 14.sp)
                        Text(route.kind, fontSize = 14.sp)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (wide) Cover(cover, 220.dp, 24.dp)
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(route.title, fontSize = if (wide) 46.sp else 30.sp, lineHeight = if (wide) 50.sp else 34.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(listOfNotNull(route.kind, list?.let { t("%s tracks", it.size) }, list?.let(::totalText)).joinToString(" · "), color = Color(0xFFD5DADC))
                            route.description?.let { Text(it, color = Color(0xFFD5DADC), maxLines = 2, overflow = TextOverflow.Ellipsis) }
                            Spacer(Modifier.height(6.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Pill(t("Play"), Icons.Rounded.PlayArrow, primary = true) { list?.takeIf { it.isNotEmpty() }?.let { ext.player.shuffle = false; ext.player.play(it, 0) } }
                                Pill(t("Shuffle"), Icons.Rounded.Shuffle) { list?.takeIf { it.isNotEmpty() }?.let { ext.player.shuffle = true; ext.player.play(it, it.indices.random()) } }
                                Pill(t("Back"), Icons.AutoMirrored.Rounded.ArrowBack, onClick = back)
                            }
                        }
                    }
                }
            }
        }
        item("tracks-title") {
            Row(Modifier.padding(start = 8.dp), verticalAlignment = Alignment.Bottom) {
                Text(t("Tracks"), fontSize = 22.sp, fontWeight = FontWeight.Medium)
                if (list != null) Text(" (${list.size})", color = Muted, fontSize = 22.sp)
            }
        }
        if (list == null) item { StatusText(t("Loading tracks …")) } else if (list.isEmpty()) item { StatusText(t("No tracks.")) }
        else trackTable(ext, list, {}, wide)
    }
}

// ---- Artist page -------------------------------------------------------------------------------------------

private data class ArtistData(
    val name: String, val image: String?, val followers: Int?, val stats: String?, val link: String?,
    val releases: List<Release>, val popular: List<AmpTrack>, val similar: List<AmpRoute.Artist>,
)
/** One album/EP/single on an artist page, whichever source it came from. */
private data class Release(val title: String, val subtitle: String, val cover: String?, val route: AmpRoute.Collection, val artist: String? = null)

@Composable
private fun ArtistPage(ext: JvmExtensions, route: AmpRoute.Artist, open: (AmpRoute) -> Unit, back: () -> Unit) {
    var data by remember(route) { mutableStateOf<ArtistData?>(null) }
    var tab by remember(route) { mutableIntStateOf(0) }
    val wide = !LocalMetrics.current.compact
    val uri = LocalUriHandler.current
    LaunchedEffect(route) { data = loadArtist(ext, route) }
    val d = data
    val followKey = route.deezerId?.let { "deezer:$it" } ?: route.amcId?.let { "amc:$it" } ?: route.server?.let { "${it.first.key}:${it.second.id}" } ?: "name:${route.name}"
    LaunchedEffect(followKey, d) {
        if (d != null) ext.ampLibrary.rememberFollowedArtist(followKey, d.name, d.image)
    }
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(16.dp), contentPadding = PaddingValues(bottom = 16.dp)) {
        item("hero") {
            Box(Modifier.fillMaxWidth().height(if (wide) 340.dp else 300.dp).clip(PanelShape).background(SurfaceColor)) {
                (d?.image ?: route.image)?.let { AsyncImage(it, null, Modifier.align(Alignment.CenterEnd).fillMaxHeight().fillMaxWidth(if (wide) .62f else 1f), contentScale = ContentScale.Crop) }
                Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to SurfaceColor, (if (wide) .36f else 0f) to SurfaceColor, .62f to SurfaceColor.copy(alpha = .35f), .9f to Color.Transparent)))
                Box(Modifier.align(Alignment.TopStart).padding(18.dp)) { CircleIcon(Icons.AutoMirrored.Rounded.ArrowBack, t("Back"), onClick = back) }
                Column(Modifier.align(Alignment.BottomStart).padding(start = 28.dp, end = 28.dp, bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(t("ARTIST"), fontSize = 12.sp, letterSpacing = 1.5.sp, color = Color(0xFFD5DADC))
                    Text(d?.name ?: route.name, fontSize = if (wide) 54.sp else 34.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    d?.followers?.let { Text(t("%s followers", compactNumber(it)), fontSize = 16.sp) }
                    d?.stats?.let { Text(it, color = Color(0xFFD5DADC), fontSize = 14.sp) }
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Pill(t("Play"), Icons.Rounded.PlayArrow, primary = true) { d?.popular?.takeIf { it.isNotEmpty() }?.let { ext.player.play(it, 0) } }
                        val following = followKey in ext.ampLibrary.followed
                        Pill(if (following) t("Following") else t("Follow"), if (following) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder) {
                            ext.ampLibrary.toggleFollow(followKey)
                            ext.ampLibrary.rememberFollowedArtist(followKey, d?.name ?: route.name, d?.image ?: route.image)
                        }
                        val link = d?.link
                        if (link != null) CircleIcon(Icons.Rounded.MoreHoriz, t("Open on Deezer")) { runCatching { uri.openUri(link) } }
                    }
                    SlidingTabs(listOf(t("Overview"), t("Releases"), t("Similar artists"), t("About")), tab) { tab = it }
                }
            }
        }
        if (d == null) item { StatusText(t("Loading artist …")) }
        else when (tab) {
            0 -> {
                item("latest") {
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                SectionTitle(t("Latest releases"), Modifier.weight(1f))
                                if (d.releases.size > 4) Text(t("View all"), Modifier.clickable { tab = 1 }, fontSize = 14.sp)
                            }
                            if (d.releases.isEmpty()) StatusText(t("No releases."))
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                                items(d.releases.take(8)) { r -> ReleaseTile(r, 170.dp, ext) { open(r.route) } }
                            }
                        }
                        if (wide) Panel(Modifier.width(300.dp)) {
                            SectionTitle(t("Official links"))
                            val q = URLEncoder.encode(d.name, "UTF-8")
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                d.link?.let { l -> LinkIcon(Icons.Rounded.GraphicEq, "Deezer") { runCatching { uri.openUri(l) } } }
                                LinkIcon(Icons.Rounded.PlayCircle, "YouTube") { runCatching { uri.openUri("https://www.youtube.com/results?search_query=$q") } }
                                LinkIcon(Icons.Rounded.Album, "Spotify") { runCatching { uri.openUri("https://open.spotify.com/search/$q") } }
                                LinkIcon(Icons.Rounded.Language, "Wikipedia") { runCatching { uri.openUri("https://en.wikipedia.org/w/index.php?search=$q") } }
                            }
                        }
                    }
                }
                item("popular-title") { SectionTitle(t("Popular tracks"), Modifier.padding(start = 8.dp)) }
                if (d.popular.isEmpty()) item { StatusText(t("No tracks.")) } else trackTable(ext, d.popular, open, wide)
            }
            1 -> item("releases") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SectionTitle(t("Releases"))
                    if (d.releases.isEmpty()) StatusText(t("No releases."))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        d.releases.forEach { r -> ReleaseTile(r, 170.dp, ext) { open(r.route) } }
                    }
                }
            }
            2 -> item("similar") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SectionTitle(t("Similar artists"))
                    if (d.similar.isEmpty()) StatusText(t("No similar artists for this source."))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        d.similar.forEach { a -> ArtistTile(a.name, a.image) { open(a) } }
                    }
                }
            }
            else -> item("about") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SectionTitle(t("About"))
                    Text(d.name, fontSize = 20.sp, fontWeight = FontWeight.Medium)
                    d.followers?.let { Text(t("%s followers", compactNumber(it)), color = Color(0xFFD5DADC)) }
                    d.stats?.let { Text(it, color = Color(0xFFD5DADC)) }
                    Text(t("Source: %s", when { route.amcId != null -> "AuraMusic Companion"; route.server != null -> route.server.first.kind.title; else -> "Deezer" }), color = Muted)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LinkIcon(icon: ImageVector, label: String, onClick: () -> Unit) {
    TooltipBox(TooltipDefaults.rememberPlainTooltipPositionProvider(), { PlainTooltip { Text(label) } }, rememberTooltipState()) {
        Box(Modifier.size(50.dp).clip(RoundedCornerShape(14.dp)).background(PillDark).clickable(onClickLabel = label, onClick = onClick), contentAlignment = Alignment.Center) {
            Icon(icon, label, tint = Color.White)
        }
    }
}

@Composable
private fun ReleaseTile(r: Release, cardWidth: Dp, ext: JvmExtensions? = null, onClick: () -> Unit) {
    val width = ampCardSize(cardWidth)
    val scope = rememberCoroutineScope()
    var menu by remember { mutableStateOf(false) }
    Column(Modifier.width(width).clip(RoundedCornerShape(16.dp)).clickable(onClick = onClick), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(Modifier.size(width).clip(RoundedCornerShape(16.dp)).background(PillDark)) {
            if (r.cover != null) AsyncImage(r.cover, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            if (ext?.let { it.amc.connected && it.amc.musicStatus.download && it.amc.musicStatus.canDownload } == true && !r.artist.isNullOrBlank()) {
                Box(Modifier.align(Alignment.TopEnd).padding(6.dp)) {
                    CircleIcon(Icons.Rounded.MoreHoriz, t("More"), size = 34.dp) { menu = true }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem({ Text(t("Download to AuraMusic Companion")) }, {
                            menu = false; scope.launch { ext.amc.requestDownload(r.artist.orEmpty(), r.title) }
                        }, leadingIcon = { Icon(Icons.Rounded.Download, null) })
                    }
                }
            }
        }
        Text(r.title, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(r.subtitle, color = Muted, fontSize = 13.sp, maxLines = 1)
    }
}

@Composable
private fun ArtistTile(name: String, image: String?, onClick: () -> Unit) {
    Column(Modifier.width(ampCardSize(140.dp)).clip(RoundedCornerShape(16.dp)).clickable(onClick = onClick), horizontalAlignment = Alignment.CenterHorizontally) {
        Cover(image, ampCardSize(124.dp), 0.dp, round = true)
        Text(name, Modifier.padding(top = 6.dp), fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
    }
}

private suspend fun loadArtist(ext: JvmExtensions, route: AmpRoute.Artist): ArtistData? {
    val amcId = route.amcId
    val server = route.server
    if (amcId != null) {
        val (artist, albums) = ext.amc.libraryArtist(amcId) ?: return null
        val releases = albums.reversed().map { a -> amcRelease(ext, a) }
        val popular = albums.lastOrNull()?.let { ext.amc.libraryAlbum(it.id)?.second }.orEmpty()
        return ArtistData(artist.name, artist.image, null, t("%s albums · %s tracks", artist.albums, artist.tracks), null, releases, popular, emptyList())
    }
    if (server != null) {
        val (account, entry) = server
        val albums = ext.servers.musicChildren(account, entry).filter { it.type == EntryType.ALBUM }
        val releases = albums.map { a ->
            val cover = ext.servers.artwork(account, a)
            Release(a.title, listOfNotNull(a.year?.toString(), t("Album")).joinToString(" · "), cover,
                AmpRoute.Collection(a.title, t("Album"), cover, entry.title, account.serverName) { serverTracks(ext, account, a, cover) }, entry.title)
        }
        val popular = albums.firstOrNull()?.let { serverTracks(ext, account, it, releases.firstOrNull()?.cover) }.orEmpty()
        return ArtistData(entry.title, ext.servers.artwork(account, entry) ?: releases.firstOrNull()?.cover, null, t("%s albums", albums.size), null, releases, popular, emptyList())
    }
    val id = route.deezerId ?: deezerSearchArtists(route.name).firstOrNull()?.id ?: return ArtistData(route.name, route.image, null, null, null, emptyList(), emptyList(), emptyList())
    val artist = deezerArtist(id) ?: return null
    val albums = deezerArtistAlbums(id, artist.name)
    return ArtistData(artist.name, artist.picture, artist.fans, t("%s albums on Deezer", artist.albums), artist.link,
        albums.map { a ->
            val kind = a.type.replaceFirstChar { it.uppercase() }.ifBlank { t("Album") }
            Release(a.title, listOfNotNull(kind, a.date?.take(4)).joinToString(" · "), a.cover,
                AmpRoute.Collection(a.title, kind, a.cover, artist.name, artist.name) { deezerAlbumTracks(a) }, artist.name)
        },
        deezerArtistTop(id), deezerRelated(id).map { AmpRoute.Artist(it.name, deezerId = it.id, image = it.picture) })
}

private fun amcRelease(ext: JvmExtensions, a: AmcAlbum) = Release(a.title, listOfNotNull(a.year?.toString(), t("%s tracks", a.tracks)).joinToString(" · "), a.cover,
    AmpRoute.Collection(a.title, t("Album"), a.cover, a.artist, "AuraMusic Companion") { ext.amc.libraryAlbum(a.id)?.second.orEmpty() }, a.artist)

private suspend fun serverTracks(ext: JvmExtensions, account: ServerAccount, album: MediaEntry, cover: String?): List<AmpTrack> =
    ext.servers.musicChildren(account, album).filter { it.type == EntryType.TRACK }.map { e ->
        AmpTrack("${account.key}:${e.id}", e.title, e.artist.orEmpty(), cover, server = account to e, album = e.album ?: album.title,
            durationSec = e.durationMs?.let { (it / 1000).toInt() })
    }

// ---- Discover, search, radio --------------------------------------------------------------------------------

@Composable
private fun AmpDiscover(ext: JvmExtensions, open: (AmpRoute) -> Unit, tabs: @Composable () -> Unit) {
    var releases by remember { mutableStateOf<List<AmpTrack>>(emptyList()) }
    var artists by remember { mutableStateOf<List<AmpTrack>>(emptyList()) }
    LaunchedEffect(Unit) { releases = discoverReleases(); artists = discoverMusic("") }
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(16.dp), contentPadding = PaddingValues(bottom = 16.dp)) {
        item("tabs") { tabs() }
        item("releases") {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SectionTitle(t("New releases"))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    items(releases, key = { it.id }) { r ->
                        val route = AmpRoute.Collection(r.title, t("Album"), r.cover, r.artist, t("Discover")) { releaseTracks(r) }
                        ReleaseTile(Release(r.title, r.artist, r.cover, route, r.artist), 170.dp, ext) { open(route) }
                    }
                }
            }
        }
        item("artists") {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SectionTitle(t("Artists in the charts"))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    items(artists.distinctBy { it.artist }, key = { "a:${it.artist}" }) { a -> ArtistTile(a.artist, a.cover) { open(AmpRoute.Artist(a.artist, deezerId = a.artistId)) } }
                }
            }
        }
    }
}

@Composable
private fun SearchResults(ext: JvmExtensions, q: String, open: (AmpRoute) -> Unit) {
    var tracks by remember(q) { mutableStateOf<List<AmpTrack>?>(null) }
    var artists by remember(q) { mutableStateOf<List<DeezerArtist>>(emptyList()) }
    var albums by remember(q) { mutableStateOf<List<DeezerAlbum>>(emptyList()) }
    var amc by remember(q) { mutableStateOf<Triple<List<AmcArtist>, List<AmcAlbum>, List<AmpTrack>>?>(null) }
    LaunchedEffect(q) {
        delay(300)
        if (ext.amc.connected) amc = ext.amc.librarySearch(q)
        tracks = discoverMusic(q)
        artists = deezerSearchArtists(q)
        albums = deezerSearchAlbums(q)
    }
    val wide = !LocalMetrics.current.compact
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(14.dp), contentPadding = PaddingValues(bottom = 16.dp)) {
        item { Text(t("Results for “%s”", q), fontSize = 26.sp, fontWeight = FontWeight.SemiBold) }
        amc?.let { (a, al, tr) ->
            if (a.isNotEmpty() || al.isNotEmpty()) item("amc-hits") {
                Panel {
                    SectionTitle(t("On your server (AMC)"))
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        items(a, key = { "aa:${it.id}" }) { x -> ArtistTile(x.name, x.image) { open(AmpRoute.Artist(x.name, amcId = x.id, image = x.image)) } }
                        items(al, key = { "al:${it.id}" }) { x -> val r = amcRelease(ext, x); ReleaseTile(r, 150.dp, ext) { open(r.route) } }
                    }
                }
            }
            if (tr.isNotEmpty()) { item { SectionTitle(t("Songs on your server")) }; trackTable(ext, tr, open, wide) }
        }
        if (artists.isNotEmpty()) item("artists") {
            Panel {
                SectionTitle(t("Artists"))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) { items(artists, key = { it.id }) { a -> ArtistTile(a.name, a.picture) { open(AmpRoute.Artist(a.name, deezerId = a.id, image = a.picture)) } } }
            }
        }
        if (albums.isNotEmpty()) item("albums") {
            Panel {
                SectionTitle(t("Albums"))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    items(albums, key = { it.id }) { a ->
                        val r = Release(a.title, a.artist, a.cover, AmpRoute.Collection(a.title, t("Album"), a.cover, a.artist, t("Search")) { deezerAlbumTracks(a) }, a.artist)
                        ReleaseTile(r, 150.dp, ext) { open(r.route) }
                    }
                }
            }
        }
        item { SectionTitle(t("Songs")) }
        val list = tracks
        if (list == null) item { StatusText(t("Searching …")) } else if (list.isEmpty()) item { StatusText(t("No results.")) } else trackTable(ext, list, open, wide)
    }
}

private data class DeezerRadio(val id: String, val title: String, val picture: String?)

private suspend fun deezerRadios(): List<DeezerRadio> {
    val rows = ampJson("https://api.deezer.com/radio?limit=40")?.optJSONArray("data") ?: return emptyList()
    return (0 until rows.length()).mapNotNull { i -> rows.optJSONObject(i)?.let { o ->
        o.optString("id").takeIf { it.matches(Regex("[0-9]{1,18}")) }?.let { DeezerRadio(it, o.optString("title"), publicHttps(o.optString("picture_big").ifBlank { o.optString("picture_medium") })) }
    } }
}

private suspend fun radioTracks(radio: DeezerRadio): List<AmpTrack> {
    val rows = ampJson("https://api.deezer.com/radio/${radio.id}/tracks?limit=40")?.optJSONArray("data") ?: return emptyList()
    return (0 until rows.length()).mapNotNull { i -> rows.optJSONObject(i)?.let { deezerTrack(it) } }
}

private fun LazyGridScope.fullWidth(content: @Composable () -> Unit) {
    item(span = { GridItemSpan(maxLineSpan) }) { content() }
}

@Composable
private fun AmpRadio(open: (AmpRoute) -> Unit, tabs: @Composable () -> Unit) {
    var radios by remember { mutableStateOf<List<DeezerRadio>?>(null) }
    LaunchedEffect(Unit) { radios = deezerRadios() }
    LazyVerticalGrid(GridCells.Adaptive(150.dp), Modifier.fillMaxSize(),
        horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp),
        contentPadding = PaddingValues(bottom = 16.dp)) {
        fullWidth(tabs)
        fullWidth { SectionTitle(t("Radio")) }
        val list = radios
        if (list == null) fullWidth { StatusText(t("Loading stations …")) }
        else items(list.size, key = { list[it].id }) { i ->
            val r = list[i]
            val route = AmpRoute.Collection(r.title, t("Radio"), r.picture, null, t("Radio")) { radioTracks(r) }
            ReleaseTile(Release(r.title, t("Deezer radio"), r.picture, route), 150.dp) { open(route) }
        }
    }
}

@Composable
private fun StaticTracks(ext: JvmExtensions, title: String, tracks: List<AmpTrack>, empty: String, open: (AmpRoute) -> Unit,
    tabs: @Composable () -> Unit) {
    val wide = !LocalMetrics.current.compact
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
        item("tabs") { tabs() }
        item {
            Row(Modifier.padding(bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f), fontSize = 28.sp, fontWeight = FontWeight.SemiBold)
                if (tracks.isNotEmpty()) Pill(t("Play"), Icons.Rounded.PlayArrow, primary = true) { ext.player.play(tracks, 0) }
            }
        }
        if (tracks.isEmpty()) item { StatusText(empty) } else trackTable(ext, tracks, open, wide)
    }
}

// ---- AuraMusic Companion library -----------------------------------------------------------------------------

@Composable
private fun AmcLibrary(ext: JvmExtensions, open: (AmpRoute) -> Unit, openSettings: () -> Unit, tabs: @Composable () -> Unit) {
    val amc = ext.amc
    if (!amc.connected) {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            tabs()
            SectionTitle(t("AuraMusic Companion"))
            StatusText(t("Connect AMC in Settings to browse your music library."))
            if (no.aura.box.LocalProfileSettingsAccess.current) Pill(t("Open settings"), primary = true, onClick = openSettings)
        }
        return
    }
    var sub by remember { mutableIntStateOf(0) }
    var artists by remember { mutableStateOf<List<AmcArtist>?>(null) }
    var albums by remember { mutableStateOf<List<AmcAlbum>?>(null) }
    LaunchedEffect(sub) {
        if (sub == 0 && artists == null) artists = amc.libraryArtists()
        if (sub == 1 && albums == null) albums = amc.libraryAlbums("recent")
    }
    val controls: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            tabs()
            SlidingTabs(listOf(t("Artists"), t("Albums"), t("Songs")), sub) { sub = it }
        }
    }
    when (sub) {
        0 -> LazyVerticalGrid(GridCells.Adaptive(150.dp), Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            fullWidth(controls)
            val list = artists
            when {
                list == null -> fullWidth { StatusText(t("Loading …")) }
                list.isEmpty() -> fullWidth { StatusText(t("The library is empty or not scanned yet.")) }
                else -> items(list.size, key = { list[it].id }) { i ->
                    val artist = list[i]
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        ArtistTile(artist.name, artist.image) { open(AmpRoute.Artist(artist.name, amcId = artist.id, image = artist.image)) }
                        Text(t("%s albums", artist.albums), color = Muted, fontSize = 12.sp)
                    }
                }
            }
        }
        1 -> LazyVerticalGrid(GridCells.Adaptive(160.dp), Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            fullWidth(controls)
            val list = albums
            if (list == null) fullWidth { StatusText(t("Loading …")) }
            else items(list.size, key = { list[it].id }) { i ->
                val album = list[i]
                val release = amcRelease(ext, album)
                ReleaseTile(release.copy(subtitle = album.artist), 160.dp, ext) { open(release.route) }
            }
        }
        else -> {
            val wide = !LocalMetrics.current.compact
            LazyColumn(Modifier.fillMaxSize()) {
                item("tabs") { controls() }
                trackTable(ext, amc.tracks, open, wide)
            }
        }
    }
}

// ---- Plex / Jellyfin / Emby music --------------------------------------------------------------------------

@Composable
private fun ServerMusic(ext: JvmExtensions, open: (AmpRoute) -> Unit, openSettings: () -> Unit, tabs: @Composable () -> Unit) {
    val servers = ext.servers
    val music = servers.libraries.flatMap { (account, libs) -> libs.filter { it.type == LibraryType.MUSIC }.map { account to it } }
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        tabs()
        SectionTitle(t("Media servers"))
        when {
            servers.accounts.isEmpty() -> { StatusText(t("No media server is connected. Connect Plex, Jellyfin or Emby in Settings.")); if (no.aura.box.LocalProfileSettingsAccess.current) Pill(t("Open settings"), primary = true, onClick = openSettings) }
            music.isEmpty() -> StatusText(t("The connected servers have no music library."))
            else -> FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                music.forEach { (account, lib) ->
                    Column(Modifier.width(240.dp).clickable { open(AmpRoute.ServerLibrary(account, lib)) }.padding(vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(Icons.Rounded.LibraryMusic, null, tint = account.kind.color())
                        Text(lib.name, fontSize = 18.sp, fontWeight = FontWeight.Medium)
                        Text("${account.serverName} · ${account.kind.title}", color = Muted, fontSize = 13.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun ServerArtists(ext: JvmExtensions, route: AmpRoute.ServerLibrary, open: (AmpRoute) -> Unit, back: () -> Unit) {
    var artists by remember(route) { mutableStateOf<List<MediaEntry>?>(null) }
    var images by remember(route) { mutableStateOf<Map<String, String?>>(emptyMap()) }
    LaunchedEffect(route) {
        val all = mutableListOf<MediaEntry>()
        var start = 0
        while (start < 2000) {
            val page = ext.servers.musicArtists(route.account, route.library, start) ?: break
            all += page.items
            artists = all.toList()
            if (page.items.isEmpty() || all.size >= page.total) break
            start = all.size
        }
        if (artists == null) artists = emptyList()
    }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            CircleIcon(Icons.AutoMirrored.Rounded.ArrowBack, t("Back"), onClick = back)
            Text(route.library.name, fontSize = 26.sp, fontWeight = FontWeight.SemiBold)
            Text("${route.account.serverName} · ${route.account.kind.title}", color = Muted)
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            val list = artists
            if (list == null) StatusText(t("Loading …")) else if (list.isEmpty()) StatusText(t("No artists in this library."))
            else LazyVerticalGrid(GridCells.Adaptive(150.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                items(list.size, key = { list[it].id }) { i ->
                    val a = list[i]
                    val image = images[a.id]
                    LaunchedEffect(a.id) { if (!images.containsKey(a.id)) images = images + (a.id to ext.servers.artwork(route.account, a)) }
                    ArtistTile(a.title, image) { open(AmpRoute.Artist(a.title, server = route.account to a, image = image)) }
                }
            }
        }
    }
}

// ---- Downloads ---------------------------------------------------------------------------------------------

@Composable
private fun AmpDownloads(ext: JvmExtensions, tabs: @Composable () -> Unit) {
    val amc = ext.amc
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 16.dp)) {
        item("tabs") { tabs() }
        item { Text(t("Downloads"), fontSize = 28.sp, fontWeight = FontWeight.SemiBold) }
        if (!amc.connected) item { StatusText(t("Connect AMC in Settings.")) }
        else if (amc.downloads.isEmpty()) item { StatusText(t("No downloads.")) }
        items(amc.downloads, key = { it.id }) { job ->
            Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                Text(listOf(job.artist, job.album).filter(String::isNotBlank).joinToString(" · "), fontWeight = FontWeight.Medium, maxLines = 1)
                Text(job.error.ifBlank { job.status }, color = if (job.state == "failed") Orange else Muted, fontSize = 12.sp)
                if (job.state !in setOf("done", "failed", "cancelled")) LinearProgressIndicator({ job.progress }, Modifier.fillMaxWidth().padding(top = 6.dp), color = Orange)
            }
        }
    }
}

// ---- Player and library ------------------------------------------------------------------------------------

internal fun clockText(ms: Long): String { val s = (ms / 1000).coerceAtLeast(0); return "${s / 60}:${(s % 60).toString().padStart(2, '0')}" }

@Composable
internal fun rememberProgress(player: AmpPlayer): Pair<Long, Long> {
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }
    LaunchedEffect(player, player.request) {
        while (true) {
            position = player.position()
            duration = player.duration()
            delay(if (player.playing) 200 else 500)
        }
    }
    return position to duration
}

@Composable
internal fun NowPlayingCard(player: AmpPlayer, onModeChange: (AmpPlayerMode) -> Unit,
    onScreensaverSettings: (() -> Unit)? = null,
    /** AuraPlay "Play on" picker (this device / paired devices / nearby). */
    onPlayOn: (() -> Unit)? = null,
    flat: Boolean = false) {
    val track = player.queue.getOrNull(player.index)
    val (position, duration) = rememberProgress(player)
    val progress = if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
    var seeking by remember(track?.id) { mutableStateOf<Float?>(null) }
    val accent = if (flat) Brand else Color(0xFFC4E67D)
    val controlSize = if (flat) 26.dp else 33.dp
    val tv = LocalPlatform.current.device == Device.TV
    val controls = remember { List(5) { FocusRequester() } }
    val fullscreen = remember { FocusRequester() }
    val secondary = remember { FocusRequester() }
    val scrubber = remember { FocusRequester() }
    val canSeek = player.inApp && duration > 0
    val (playInteraction, playHighlighted) = rememberHighlight()
    fun transportFocus(index: Int) = if (tv) Modifier.focusRequester(controls[index]).focusProperties {
        left = controls.getOrNull(index - 1) ?: FocusRequester.Default
        right = controls.getOrNull(index + 1) ?: FocusRequester.Default
        up = if (index < 2 && onScreensaverSettings == null) fullscreen else secondary
        down = if (canSeek) scrubber else FocusRequester.Default
    } else Modifier
    val surface = if (flat) Modifier else Modifier.clip(RoundedCornerShape(18.dp)).background(PillDark.copy(alpha = if (onScreensaverSettings != null) .72f else 1f))
        .padding(horizontal = 12.dp, vertical = 12.dp)
    Column(Modifier.fillMaxWidth().then(surface), verticalArrangement = Arrangement.spacedBy(7.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            if (onScreensaverSettings == null) {
                AmpSideButton(Icons.Rounded.Fullscreen, t("Fullscreen player"), modifier = if (tv) Modifier
                    .focusRequester(fullscreen).focusProperties { if (!flat) right = secondary; down = controls.first() } else Modifier) {
                    onModeChange(AmpPlayerMode.Fullscreen)
                }
                if (onPlayOn != null) {
                    AmpSideButton(Icons.Rounded.Cast, player.remoteName?.let { t("Playing on %s", it) } ?: t("Play on"),
                        player.remote != null, size = controlSize, action = onPlayOn)
                }
                AmpSideButton(Icons.Rounded.DarkMode, t("Screensaver mode"), modifier = if (tv) Modifier
                    .focusRequester(secondary).focusProperties { if (!flat) left = fullscreen; down = controls.last() } else Modifier) {
                    onModeChange(AmpPlayerMode.Screensaver)
                }
            } else {
                val next = player.queue.getOrNull(player.index + 1)
                Box(Modifier.weight(1f).align(Alignment.CenterVertically)) {
                    if (next != null) Text("${t("Up next")} · ${next.artist}: ${next.title}", color = Brand,
                        fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                AmpSideButton(Icons.Rounded.Settings, t("Screensaver settings"), modifier = if (tv) Modifier
                    .focusRequester(secondary).focusProperties { down = controls.last() } else Modifier, action = onScreensaverSettings)
            }
        }
        Text(track?.let { listOf(it.title, it.artist).filter(String::isNotBlank).joinToString(" · ") } ?: t("Nothing playing"),
            color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            AmpSideButton(Icons.Rounded.Shuffle, t("Shuffle"), player.shuffle, transportFocus(0), size = controlSize) { player.shuffle = !player.shuffle }
            AmpSideButton(Icons.Rounded.SkipPrevious, t("Previous"), modifier = transportFocus(1), size = controlSize) { player.previous() }
            Box(transportFocus(2).size(if (flat) 38.dp else 44.dp).clip(CircleShape)
                .background(if (playHighlighted) Color.White.copy(alpha = .13f) else Color.Transparent)
                .hoverable(playInteraction).clickable(interactionSource = playInteraction, indication = null,
                    onClickLabel = if (player.playing) t("Pause") else t("Play")) { player.toggle() },
                contentAlignment = Alignment.Center) {
                CircularProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxSize().padding(2.dp),
                    strokeWidth = 3.dp, color = accent, trackColor = Color.White.copy(alpha = .22f))
                Icon(if (player.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, null, Modifier.size(23.dp), tint = if (playHighlighted) Brand else Color.White)
            }
            AmpSideButton(Icons.Rounded.SkipNext, t("Next"), modifier = transportFocus(3), size = controlSize) { player.next() }
            val repeatIcon = if (player.repeatMode == no.aura.cortex.AuraRepeatMode.ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat
            val repeatLabel = when (player.repeatMode) {
                no.aura.cortex.AuraRepeatMode.ONE -> t("Repeat 1")
                no.aura.cortex.AuraRepeatMode.ALL -> t("Repeat all")
                else -> t("Repeat")
            }
            AmpSideButton(repeatIcon, repeatLabel, player.repeat, transportFocus(4), size = controlSize) { player.cycleRepeat() }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(clockText(seeking?.let { (it * duration).toLong() } ?: position), fontSize = 10.sp, color = Color.White)
            if (tv) {
                var scrubFocused by remember { mutableStateOf(false) }
                var editingSeek by remember(track?.id) { mutableStateOf(false) }
                Box(Modifier.weight(1f).height(28.dp)
                    .focusRequester(scrubber).focusProperties { up = controls[2] }
                    .onFocusChanged {
                        scrubFocused = it.isFocused
                        if (!it.isFocused) editingSeek = false
                    }
                    .onPreviewKeyEvent { event ->
                        if (!canSeek || !editingSeek || event.type != KeyEventType.KeyDown) false
                        else when (event.key) {
                            Key.DirectionLeft, Key.DirectionRight -> {
                                val delta = if (event.key == Key.DirectionLeft) -5_000L else 5_000L
                                player.seekToFraction(((player.position() + delta).toFloat() / duration).coerceIn(0f, 1f))
                                true
                            }
                            else -> false
                        }
                    }
                    .clickable(enabled = canSeek, onClickLabel = if (editingSeek) t("Done") else t("Seek")) {
                        editingSeek = !editingSeek
                    }, contentAlignment = Alignment.Center) {
                    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().height(4.dp),
                        color = if (editingSeek || scrubFocused) Brand else Brand.copy(alpha = .8f),
                        trackColor = Color.White.copy(alpha = if (scrubFocused) .40f else .24f))
                }
            } else {
                Slider(value = seeking ?: progress, onValueChange = { seeking = it },
                    onValueChangeFinished = { seeking?.let(player::seekToFraction); seeking = null },
                    enabled = canSeek, modifier = Modifier.weight(1f).height(28.dp),
                    colors = SliderDefaults.colors(thumbColor = Brand, activeTrackColor = Brand,
                        inactiveTrackColor = Color.White.copy(alpha = .24f)))
            }
            Text(clockText(duration), fontSize = 10.sp, color = Color.White)
        }
        player.message?.let { Text(it, color = Color(0xFFD6DBDE), fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
    }
}

@Composable
internal fun AmpSideButton(icon: ImageVector, label: String, active: Boolean = false, modifier: Modifier = Modifier, size: Dp = 33.dp, action: () -> Unit) {
    val (interaction, lit) = rememberHighlight()
    Box(modifier.size(size).clip(CircleShape)
        .background(if (lit) Color.White.copy(alpha = .13f) else Color.Transparent).hoverable(interaction)
        .clickable(interactionSource = interaction, indication = null, onClickLabel = label, onClick = action),
        contentAlignment = Alignment.Center) {
        Icon(icon, null, Modifier.size(21.dp), tint = if (active || lit) Brand else Color.White)
    }
}

@Composable
private fun LibraryPanel(ext: JvmExtensions, modifier: Modifier, showQueue: Boolean, open: (String) -> Unit) {
    val player = ext.player
    Column(modifier.fillMaxWidth()) {
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (showQueue) {
                if (player.queue.isEmpty()) item { Text(t("The queue is empty."), color = Muted, fontSize = 12.sp) }
                itemsIndexed(player.queue, key = { i, track -> "$i:${track.id}" }) { index, track ->
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(9.dp)).clickable { player.select(index) }.padding(6.dp),
                        horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
                        Cover(track.cover, 32.dp, 7.dp)
                        Column(Modifier.weight(1f)) {
                            Text(track.title, color = if (index == player.index) Brand else Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 13.sp)
                            Text(track.artist, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 11.sp)
                        }
                    }
                }
            } else {
                if (ext.amp.playlists.isEmpty()) item { Text(t("Send playlists from AuraAmp on your phone, or import from Spotify in Settings."), color = Muted, fontSize = 12.sp) }
                items(ext.amp.playlists, key = { it.id }) { playlist ->
                    val tracks = playlist.tracks.map { it.toAmpTrack() }
                    val cover = tracks.firstNotNullOfOrNull { it.cover }
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(9.dp)).clickable {
                        open(playlist.id)
                    }.padding(6.dp), horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
                        Cover(cover, 32.dp, 7.dp)
                        Column(Modifier.weight(1f)) {
                            Text(playlist.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 13.sp)
                            Text(t("%s tracks", tracks.size), color = Muted, fontSize = 11.sp)
                        }
                        AmpSideButton(Icons.Rounded.PlayArrow, t("Play")) { ext.player.play(tracks, 0) }
                    }
                }
            }
        }
    }
}

@Suppress("unused") private val keepAbs = abs(0)
