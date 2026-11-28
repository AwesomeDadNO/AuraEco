package no.aura.launcher

import no.aura.box.t

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.focusable
import androidx.compose.ui.input.key.*
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.PlaylistPlay
import androidx.compose.material.icons.automirrored.outlined.QueueMusic
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import no.aura.os.v2.mediaserver.*

private enum class AmpTab(private val title: String) {
    Discover("Discover"), Playlists("Playlists"), Library("Library");
    val label get() = t(title)
}

internal data class InitialAmpTarget(val tab: String, val playlistId: String?)
internal fun initialAmpTarget(playlistId: String?) = InitialAmpTarget(
    tab = if (playlistId == null) "DISCOVER" else "PLAYLISTS",
    playlistId = playlistId,
)

internal enum class AmpAction { EXPAND, QUEUE, SCREENSAVER }

internal fun availableMiniActions(hasTrack: Boolean): List<AmpAction> =
    if (hasTrack) listOf(AmpAction.EXPAND, AmpAction.QUEUE, AmpAction.SCREENSAVER)
    else listOf(AmpAction.QUEUE, AmpAction.SCREENSAVER)

@Composable
internal fun AmpPage(menu: FocusRequester, entry: FocusRequester, player: AmpPlayer, interaction: () -> Int,
    initialPlaylistId: String? = null, settings: () -> Unit) {
    val amp = LocalAmp.current ?: return
    val servers = LocalMediaServers.current ?: return
    val amc = LocalAmc.current
    val owner = LocalProfiles.current?.active == "main"
    val context = LocalContext.current
    val ambient = remember(context) { AmpAmbientSettings(context) }
    val scope = rememberCoroutineScope()
    var ambientVisible by remember { mutableStateOf(false) }
    val initialTarget = remember(initialPlaylistId) { initialAmpTarget(initialPlaylistId) }
    var selectedList by remember(initialPlaylistId) { mutableStateOf(initialTarget.playlistId) }
    var tab by remember(initialPlaylistId) { mutableStateOf(if (initialTarget.tab == "PLAYLISTS") AmpTab.Playlists else AmpTab.Discover) }
    var search by remember { mutableStateOf(false) }
    var term by remember { mutableStateOf("") }
    var discovery by remember { mutableStateOf<List<AmpTrack>?>(null) }
    var releases by remember { mutableStateOf<List<AmpTrack>>(emptyList()) }
    var release by remember { mutableStateOf<AmpTrack?>(null) }
    var albumTracks by remember(release) { mutableStateOf<List<AmpTrack>?>(null) }
    var fullPlayer by remember { mutableStateOf(false) }
    var queueVisible by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<Pair<AmpTrack, () -> Unit>?>(null) }
    var download by remember { mutableStateOf<AmcRelease?>(null) }
    val miniPlayer = remember { FocusRequester() }
    LaunchedEffect(tab, term) {
        if (tab == AmpTab.Discover) {
            delay(280)
            discovery = discoverMusic(term.trim())
            if (amc?.connected == true) {
                if (term.isBlank()) amc.refresh() else amc.discoverMusic(term.trim())
            }
        }
    }
    LaunchedEffect(Unit) { releases = discoverReleases() }
    LaunchedEffect(release) { release?.let { albumTracks = releaseTracks(it) } }
    LaunchedEffect(ambient.timeout, ambientVisible, player.playing, fullPlayer, queueVisible, search, selected, release, selectedList) {
        if (ambient.timeout > 0 && player.playing && !ambientVisible && !queueVisible && !fullPlayer && !search && selected == null && release == null && selectedList == null) {
            // Every key press restarts the countdown without recomposing the page.
            snapshotFlow { interaction() }.collectLatest {
                delay(ambient.timeout * 60_000L)
                ambientVisible = true
            }
        }
    }
    val currentTrack = player.queue.getOrNull(player.index)
    val recommendations = discovery.orEmpty()
    val heroTracks = (listOfNotNull(currentTrack, recommendations.firstOrNull(), releases.firstOrNull()) + recommendations)
        .distinctBy { it.id }.take(4)
    var heroIndex by remember(heroTracks.map { it.id }) { mutableIntStateOf(0) }
    val featured = heroTracks.getOrNull(heroIndex)
    LaunchedEffect(heroTracks, heroIndex) {
        if (heroTracks.size > 1 && tab == AmpTab.Discover && !search) {
            delay(HomeHeroRotateMs)
            heroIndex = nextHeroIndex(heroIndex, heroTracks.size)
        }
    }
    Column(Modifier.fillMaxSize().padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
                    AmpTab.entries.forEach { destination ->
                        FilterButton(destination.label, !search && tab == destination,
                            modifier = if (destination == AmpTab.Discover) Modifier.focusRequester(entry)
                                .focusProperties { left = menu; down = miniPlayer } else Modifier) {
                            tab = destination
                            search = false
                        }
                    }
                    FilterButton(t("Search"), search) {
                        tab = AmpTab.Discover
                        search = !search
                    }
                    if (owner) FilterButton("AuraConnect", false, onClick = settings)
                }
                if (tab == AmpTab.Discover && !search) Box(Modifier.fillMaxWidth().height(161.dp)
                    .clip(RoundedCornerShape(22.dp)).background(SurfaceColor)
                    .onPreviewKeyEvent { event ->
                        val step = when (event.key) {
                            Key.DirectionLeft -> -1
                            Key.DirectionRight -> 1
                            else -> 0
                        }
                        if (event.type != KeyEventType.KeyDown || step == 0 || heroTracks.size <= 1) false
                        else { heroIndex = nextHeroIndex(heroIndex, heroTracks.size, step); true }
                    }.focusable()) {
                    Crossfade(featured, animationSpec = tween(380), label = "AuraAmp hero artwork") { track ->
                        if (track?.cover != null) AsyncImage(track.cover, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                        else Image(painterResource(R.drawable.hero_nattlys), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    }
                    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
                        0f to Night.copy(alpha = .42f), .45f to Color.Transparent, 1f to Night.copy(alpha = .94f))))
                    Text(when {
                        featured?.id == currentTrack?.id && currentTrack != null -> t("Now playing")
                        featured in releases -> t("Popular album")
                        else -> "Oppdag musikk"
                    },
                        Modifier.align(Alignment.TopStart).padding(16.dp).clip(CircleShape)
                            .background(Night.copy(alpha = .64f)).padding(horizontal = 11.dp, vertical = 5.dp), fontSize = 12.sp)
                    Row(Modifier.align(Alignment.BottomStart).padding(16.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (featured != null) AmpMiniAction(if (currentTrack?.id == featured.id && player.playing) Icons.Outlined.Pause else Icons.Outlined.PlayArrow, t("Play")) {
                            when {
                                currentTrack?.id == featured.id -> player.toggle()
                                featured in releases -> release = featured
                                else -> player.play(recommendations, recommendations.indexOf(featured).coerceAtLeast(0))
                            }
                        }
                        Column {
                            Text(featured?.title ?: "AuraAmp", fontSize = 22.sp, maxLines = 1,
                                overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                            Text(featured?.artist ?: t("Discover songs, albums and playlists."), color = Color(0xFFF9F8FF), fontSize = 13.sp)
                        }
                    }
                    Row(Modifier.align(Alignment.TopEnd).padding(14.dp), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        heroTracks.forEachIndexed { index, _ ->
                            Box(Modifier.size(7.dp).background(Color.White.copy(alpha = if (heroIndex == index) 1f else .32f), CircleShape))
                        }
                    }
                }
                if (search && tab == AmpTab.Discover) {
                    val field = remember { FocusRequester() }
                    OutlinedTextField(term, { term = it.take(100) }, Modifier.focusRequester(field), label = { Text(t("Song or artist")) }, singleLine = true)
                    LaunchedEffect(Unit) { field.requestFocus() }
                }
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    when (tab) {
                        AmpTab.Discover -> {
                            item {
                                val tracks = discovery
                                Text(if (term.isBlank()) t("Popular on Deezer") else t("Search results"), fontSize = 23.sp, fontWeight = FontWeight.Bold)
                                if (tracks.isNullOrEmpty()) Text(if (tracks == null) t("Loading music …") else t("No tracks available."), color = Color.LightGray)
                                else AmpTrackRow(tracks, menu, miniPlayer) { i -> selected = tracks[i] to { player.play(tracks, i) } }
                            }
                            if (term.isBlank() && releases.isNotEmpty()) item {
                                Text(t("Albums, EPs and singles"), fontSize = 23.sp, fontWeight = FontWeight.Bold)
                                AmpTrackRow(releases, menu, miniPlayer) { release = releases[it] }
                            }
                            if (amc?.connected == true && amc.tracks.isNotEmpty()) item("amc-discover") {
                                Text(if (term.isBlank()) "Fra ${amc.serverName ?: "AuraMusic Companion"}" else "Treff på AMC",
                                    fontSize = 23.sp, fontWeight = FontWeight.Bold)
                                AmpTrackRow(amc.tracks, menu, miniPlayer) { i ->
                                    selected = amc.tracks[i] to { player.play(amc.tracks, i) }
                                }
                            }
                            if (amc?.connected == true && amc.releases.isNotEmpty()) item("amc-new") {
                                Text(t("Albums from AuraMusic"), fontSize = 23.sp, fontWeight = FontWeight.Bold)
                                val rows = remember(amc.releases) { amc.releases.map { release ->
                                    AmpTrack("amc-release:${release.id}", release.title, release.artist, release.cover)
                                } }
                                AmpTrackRow(rows, menu, miniPlayer) { i -> download = amc.releases[i] }
                            }
                            if (amc?.connected == true && amc.songs.isNotEmpty()) item("amc-songs") {
                                Text(t("Songs from AuraMusic"), fontSize = 23.sp, fontWeight = FontWeight.Bold)
                                val rows = remember(amc.songs) { amc.songs.map { song ->
                                    AmpTrack("amc-song:${song.id}", song.title, song.artist, song.cover)
                                } }
                                AmpTrackRow(rows, menu, miniPlayer) { i ->
                                    val song = amc.songs[i]
                                    download = AmcRelease(song.releaseId, song.album.ifBlank { song.title }, song.artist,
                                        song.year, "Album", song.cover, song.inLibrary)
                                }
                            }
                            if (amc?.connected == true && amc.downloads.isNotEmpty()) item("amc-downloads") {
                                Text(t("Downloads on AuraMusic"), fontSize = 23.sp, fontWeight = FontWeight.Bold)
                                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                                    amc.downloads.take(5).forEach { job ->
                                        Column(Modifier.fillMaxWidth().background(SurfaceColor, RoundedCornerShape(10.dp)).padding(10.dp)) {
                                            Text(listOf(job.artist, job.album).filter(String::isNotBlank).joinToString(" · "),
                                                fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Text(job.error.ifBlank { job.status }, color = if (job.state == "failed") Orange else Color.LightGray,
                                                fontSize = 12.sp)
                                            if (job.state !in setOf("done", "failed", "cancelled")) {
                                                LinearProgressIndicator({ job.progress }, Modifier.fillMaxWidth().padding(top = 6.dp), color = Orange)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        AmpTab.Playlists -> {
                            val lists = if (owner) amp.playlists else emptyList()
                            if (lists.isEmpty()) item { Text(t("Send a playlist from AuraAmp using AuraConnect."), color = Color.LightGray) }
                            if (lists.isNotEmpty()) item {
                                val covers = listOf(R.drawable.hero_nattlys, R.drawable.cover_polarlys, R.drawable.cover_skumring, R.drawable.cover_fjellvind)
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    itemsIndexed(lists, key = { _, list -> list.id }) { index, list ->
                                        var focused by remember { mutableStateOf(false) }
                                        val shape = RoundedCornerShape(10.dp)
                                        Box(Modifier.width(172.dp).aspectRatio(16f / 9f).clip(shape)
                                            .border(2.dp, if (focused || list.id == selectedList) Orange else Color.Transparent, shape)
                                            .focusProperties { if (index == 0) left = menu; down = miniPlayer }
                                            .onFocusChanged { focused = it.isFocused }.clickable { selectedList = list.id },
                                            contentAlignment = Alignment.BottomStart) {
                                            Image(painterResource(covers[(list.id.hashCode() and Int.MAX_VALUE) % covers.size]), null,
                                                Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                                            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, Night))))
                                            Text(list.title, Modifier.padding(10.dp), color = Orange, fontWeight = FontWeight.Bold, maxLines = 1)
                                        }
                                    }
                                }
                            }
                        }
                        AmpTab.Library -> {
                            val accounts = servers.accounts
                            if (amc?.connected == true) item("amc-library") {
                                Text(amc.serverName ?: "AuraMusic Companion", fontSize = 22.sp, fontWeight = FontWeight.Bold)
                                if (amc.tracks.isEmpty()) Text(t("The library is empty or not scanned yet."), color = Color.LightGray)
                                else AmpTrackRow(amc.tracks, menu, miniPlayer) { i ->
                                    selected = amc.tracks[i] to { player.play(amc.tracks, i) }
                                }
                            }
                            if (accounts.isEmpty() && amc?.connected != true) item {
                                Text(t("Connect AMC, Plex, Jellyfin or Emby in Settings."), color = Color.LightGray)
                            }
                            accounts.forEach { account ->
                                item(account.key) { AmpServerLibrary(servers, account, menu, miniPlayer) { track, play -> selected = track to { play(player) } } }
                            }
                        }
                    }
                }
            }
            Column(Modifier.width(202.dp).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(Modifier.fillMaxWidth().background(SurfaceColor, RoundedCornerShape(18.dp)).padding(12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Text(t("Now playing"), Modifier.fillMaxWidth(), fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    if (currentTrack?.cover != null) {
                        AsyncImage(currentTrack.cover, null, Modifier.size(71.dp).clip(RoundedCornerShape(12.dp)),
                            contentScale = ContentScale.Crop)
                    } else {
                        Box(Modifier.size(71.dp).background(Night, RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
                            Icon(Icons.Outlined.GraphicEq, null, Modifier.size(34.dp), tint = Orange)
                        }
                    }
                    Text(currentTrack?.title ?: t("Nothing playing"), maxLines = 1, overflow = TextOverflow.Ellipsis,
                        fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    currentTrack?.artist?.let { Text(it, color = Color(0xFF959CA3), fontSize = 11.sp, maxLines = 1) }
                    AmpTransportControls(player)
                    if (currentTrack != null) FilterButton(t("Open player"), false) { fullPlayer = true }
                }
                Column(Modifier.weight(1f).fillMaxWidth().background(SurfaceColor, RoundedCornerShape(18.dp)).padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Text(t("My Library"), fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterButton(t("Playlists"), tab == AmpTab.Playlists) { search = false; tab = AmpTab.Playlists }
                        FilterButton(t("Queue"), false) { queueVisible = true }
                    }
                    if (owner) amp.playlists.take(3).forEach { playlist ->
                        Text(playlist.title, Modifier.fillMaxWidth().clickable {
                            search = false
                            tab = AmpTab.Playlists
                            selectedList = playlist.id
                        }.padding(vertical = 4.dp), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        val track = player.queue.getOrNull(player.index)
        Row(Modifier.fillMaxWidth().background(SurfaceColor, RoundedCornerShape(16.dp)).padding(10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (track?.cover != null) AsyncImage(track.cover, null, Modifier.size(33.dp).clip(RoundedCornerShape(5.dp)))
            else Icon(Icons.Outlined.GraphicEq, null, tint = Orange)
            Column(Modifier.weight(1f)) {
                Text(track?.title ?: t("Nothing playing"), fontWeight = FontWeight.Bold, maxLines = 1)
                (player.message ?: track?.artist)?.let { Text(it, color = Color.LightGray, maxLines = 1) }
            }
            AmpTransportControls(player)
            availableMiniActions(track != null).forEachIndexed { index, action ->
                val modifier = (if (index == 0) Modifier.focusRequester(miniPlayer) else Modifier)
                    .focusProperties { up = entry }
                when (action) {
                    AmpAction.EXPAND -> AmpMiniAction(Icons.Outlined.OpenInFull, t("Expand player"), modifier) { fullPlayer = true }
                    AmpAction.QUEUE -> AmpMiniAction(Icons.AutoMirrored.Outlined.QueueMusic, "Kø · ${player.queue.size}", modifier) { queueVisible = true }
                    AmpAction.SCREENSAVER -> AmpMiniAction(Icons.Outlined.Wallpaper, "Skjermsparer", modifier) { ambientVisible = true }
                }
            }
        }
    }
    release?.let { album ->
        AmpTrackList(album.title, albumTracks, play = { index ->
            albumTracks?.let { player.play(it, index); release = null; fullPlayer = true }
        }, close = { release = null })
    }
    amp.playlists.firstOrNull { owner && it.id == selectedList }?.let { list ->
        val tracks = remember(list) { list.tracks.map { it.toAmpTrack() } }
        AmpTrackList(list.title, tracks, play = { index ->
            player.play(tracks, index); selectedList = null; fullPlayer = true
        }, close = { selectedList = null })
    }
    if (fullPlayer && !queueVisible) AmpFullPlayer(player, { queueVisible = true }) { fullPlayer = false }
    if (ambientVisible) AmpAmbient(ambient, player) { ambientVisible = false }
    selected?.let { (track, play) ->
        AlertDialog(onDismissRequest = { selected = null }, title = { Text(track.title) }, text = { Text(track.artist) },
            confirmButton = { Pill(t("Play")) { play(); selected = null; fullPlayer = true } },
            dismissButton = { Pill(t("Add to queue")) { player.add(track); selected = null } })
    }
    download?.let { release ->
        val onServer = release.inLibrary != null
        val canDownload = amc?.musicStatus?.download == true && amc.musicStatus.canDownload
        AlertDialog(onDismissRequest = { download = null }, title = { Text(release.title) },
            text = { Text(listOf(release.artist, release.subtitle, when {
                onServer -> t("On the server")
                !canDownload -> t("Downloads are unavailable on this device")
                else -> null
            }).filterNotNull().filter(String::isNotBlank).joinToString(" · ")) },
            confirmButton = {
                if (canDownload && !onServer) Pill(t("Download to server")) {
                    scope.launch { amc.requestDownload(release) }
                    download = null
                } else Pill(t("Close")) { download = null }
            }, dismissButton = { if (canDownload && !onServer) Pill(t("Cancel")) { download = null } })
    }
    if (queueVisible) AmpTrackList(t("Playback queue"), player.queue, current = player.index,
        play = { player.select(it); queueVisible = false; fullPlayer = true }, close = { queueVisible = false })

}

@Composable
private fun AmpMiniAction(
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val interactionSource = remember { MutableInteractionSource() }
    Box(
        modifier.size(39.dp)
            .onFocusChanged { focused = it.isFocused }
            .clickable(interactionSource = interactionSource, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, label, Modifier.size(if (focused) 25.dp else 22.dp), tint = if (focused) Orange else Color.White)
    }
}

@Composable
private fun AmpServerLibrary(servers: MediaServers, account: ServerAccount, menu: FocusRequester, miniPlayer: FocusRequester,
    open: (AmpTrack, (AmpPlayer) -> Unit) -> Unit) {
    var libraries by remember(account) { mutableStateOf<List<MediaLibrary>?>(null) }
    LaunchedEffect(account) { libraries = musicLibraries(servers, account) }
    Text("${account.kind.title} · ${account.serverName}", fontSize = 22.sp, fontWeight = FontWeight.Bold)
    val available = libraries
    if (available.isNullOrEmpty()) Text(if (available == null) t("Loading library …") else t("No music libraries found."))
    available.orEmpty().forEach { library ->
        key(library.id) {
            var tracks by remember { mutableStateOf<List<AmpTrack>>(emptyList()) }
            var offset by remember { mutableIntStateOf(0) }
            var next by remember { mutableIntStateOf(0) }
            var finished by remember { mutableStateOf(false) }
            var failed by remember { mutableStateOf(false) }
            var retry by remember { mutableIntStateOf(0) }
            LaunchedEffect(account, library, offset, retry) {
                val page = musicTracks(servers, account, library, offset)
                failed = page == null
                if (page != null) {
                    tracks = (tracks + page.items.filter { it.type == EntryType.TRACK }.map { ampServerTrack(account, it) }).distinctBy { it.id }
                    next = offset + page.items.size
                    finished = page.items.isEmpty() || next >= page.total
                }
            }
            Text(library.name, Modifier.padding(top = 5.dp), color = Color.LightGray)
            AmpTrackRow(tracks, menu, miniPlayer) { i -> open(tracks[i]) { player -> player.play(tracks, i) } }
            if (failed) Pill(t("Try again")) { retry++ }
            else if (finished && tracks.isEmpty()) Text(t("No tracks in this library."))
            else if (!finished && next > offset) Pill(t("Show more")) { offset = next }
        }
    }
}

@Composable
internal fun AuraMusicSearchResults(
    amc: AmcConnection,
    player: AmpPlayer,
    menu: FocusRequester,
    firstFocus: FocusRequester,
) {
    val scope = rememberCoroutineScope()
    if (amc.tracks.isEmpty() && amc.releases.isEmpty() && amc.songs.isEmpty()) return
    Column(Modifier.padding(top = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("AuraMusic", fontSize = 23.sp, fontWeight = FontWeight.Bold)
        if (amc.tracks.isNotEmpty()) {
            AmpTrackRow(amc.tracks, menu, firstFocus, firstFocus = firstFocus) { index ->
                player.play(amc.tracks, index)
            }
        }
        val downloads = remember(amc.releases, amc.songs) {
            (amc.releases + amc.songs.map { song ->
                AmcRelease(song.releaseId, song.album.ifBlank { song.title }, song.artist, song.year,
                    "Album", song.cover, song.inLibrary)
            }).distinctBy { it.id }
        }
        if (downloads.isNotEmpty()) {
            val cards = remember(downloads) { downloads.map { release ->
                AmpTrack("amc-search:${release.id}", release.title,
                    if (release.inLibrary != null) "${release.artist} · På serveren" else release.artist, release.cover)
            } }
            AmpTrackRow(cards, menu, firstFocus) { index ->
                val release = downloads[index]
                if (release.inLibrary == null && amc.musicStatus.download && amc.musicStatus.canDownload) {
                    scope.launch { amc.requestDownload(release) }
                }
            }
        }
    }
}

@Composable
private fun AmpTrackRow(
    tracks: List<AmpTrack>,
    menu: FocusRequester,
    miniPlayer: FocusRequester,
    firstFocus: FocusRequester? = null,
    open: (Int) -> Unit,
) {
    LazyRow(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        itemsIndexed(tracks) { i, track ->
            var focused by remember { mutableStateOf(false) }
            val shape = RoundedCornerShape(10.dp)
            Column(Modifier.width(130.dp)
                .then(if (i == 0 && firstFocus != null) Modifier.focusRequester(firstFocus) else Modifier)
                .focusProperties { if (i == 0) left = menu; down = miniPlayer }.onFocusChanged { focused = it.isFocused }
                .clickable { open(i) }) {
                Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(shape).background(SurfaceColor)
                    .border(if (focused) 3.dp else 1.dp, if (focused) Orange else Color(0x36FFFFFF), shape),
                    contentAlignment = Alignment.Center) {
                    if (track.cover == null) Icon(Icons.Outlined.GraphicEq, null, tint = Orange)
                    else AsyncImage(track.cover, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                }
                Text(track.title, Modifier.padding(top = 5.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    fontSize = 13.sp, fontWeight = FontWeight.Bold)
                Text(track.artist, maxLines = 1, overflow = TextOverflow.Ellipsis, color = Color.LightGray, fontSize = 11.sp)
            }
        }
    }
}
