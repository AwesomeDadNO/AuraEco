package no.aura.box.jvm

import io.ktor.http.encodeURLParameter

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Tv
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import no.aura.box.*
import no.aura.box.ui.Pill
import no.aura.corelink.CoreResult
import no.aura.cortex.*
import no.aura.os.v2.tmdb.*

private val RemoteOrange = Color(0xFFFF831F)
private val RemoteSurface = Color(0xFF242424)
private val RemoteMenu = Color(0xFF322D2A)
private enum class RemoteSection(val label: String) { Box("AuraBox"), Amp("AuraAmp"), Core("AuraCore") }

@Composable
fun AuraRemoteApp(runtime: JvmExtensions, network: Boolean, requestNetwork: () -> Unit) {
    val connections = runtime.amp
    val prefs = remember { runtime.env.prefs("aura_remote_ui") }
    var section by rememberSaveable { mutableStateOf(RemoteSection.Box) }
    var query by rememberSaveable(section) { mutableStateOf("") }
    var devicesOpen by rememberSaveable { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<String?>(null) }
    var targetId by remember(section) { mutableStateOf(prefs.getString("target.${section.name}")) }
    val devices = connections.devices.filter {
        when (section) {
            RemoteSection.Box, RemoteSection.Core -> it.type == AuraConnect.DeviceType.TV
            RemoteSection.Amp -> it.type in setOf(AuraConnect.DeviceType.AMP, AuraConnect.DeviceType.PHONE, AuraConnect.DeviceType.DESKTOP, AuraConnect.DeviceType.TABLET)
        }
    }
    val target = devices.firstOrNull { it.deviceId == targetId } ?: devices.singleOrNull()
    var transportVideo by remember { mutableStateOf<RemoteVideo?>(null) }
    var ampState by remember { mutableStateOf<AuraPlayRemote.State?>(null) }
    val audio = remember {
        AuraPlayRemote(AuraCortex.connect) { state -> runtime.env.callbackExecutor.execute { ampState = state } }
    }
    var ready by remember { mutableStateOf(false) }
    LaunchedEffect(network) {
        if (network) {
            connections.start(showCode = false)
            audio.register()
            ready = true
            while (true) {
                connections.refreshDevices()
                delay(2_000L)
            }
        }
    }
    LaunchedEffect(section, target?.deviceId, ready) {
        if (ready && target != null) {
            if (section == RemoteSection.Amp) audio.select(target.deviceId)
            else connections.reach(target.deviceId)
        }
    }
    DisposableEffect(audio) { onDispose { audio.release() } }
    fun result(result: CommandResult) {
        runtime.env.callbackExecutor.execute { feedback = if (result.ok) null else result.message ?: "Enheten svarte ikke." }
    }
    fun sendVideo(video: RemoteVideo, queue: Boolean) {
        val id = target?.deviceId ?: run { devicesOpen = true; return }
        val request = runCatching { AuraVideoRequest(video.titleKey, video.title, video.season, video.episode, video.positionMs) }.getOrNull() ?: return
        feedback = null
        if (queue) connections.videoControl.enqueue(id, request) { reply ->
            runtime.env.callbackExecutor.execute {
                feedback = when {
                    reply.ok -> "Lagt i videokø."
                    reply.error == CallError.UNKNOWN_OPERATION -> "Oppdater AuraBox på TV-en for å bruke videokø fra mobilen."
                    else -> reply.message ?: "Kunne ikke legge tittelen i videokø."
                }
            }
        } else connections.videoControl.play(id, request) { reply ->
            result(reply)
            if (reply.ok) runtime.env.callbackExecutor.execute { transportVideo = video }
        }
    }
    fun tvKey(key: String) {
        val id = target?.deviceId ?: run { devicesOpen = true; return }
        connections.remoteControl.press(id, key, onResult = ::result)
    }
    fun sendMusic(tracks: List<AuraTrackReference>, queue: Boolean) {
        val device = target ?: run { devicesOpen = true; return }
        audio.select(device.deviceId)
        if (queue) tracks.forEach { audio.add(it) } else audio.handoff(tracks, onDone = ::result)
    }

    MaterialTheme(colorScheme = darkColorScheme(primary = RemoteOrange, background = Color(0xFF0D0D0F), surface = RemoteSurface)) {
        Column(Modifier.fillMaxSize()
            .background(Brush.verticalGradient(listOf(Color(0xFF072922), Color(0xFF0D0D0F))))
            .windowInsetsPadding(WindowInsets.safeDrawing).imePadding().padding(horizontal = 16.dp)) {
            Row(Modifier.fillMaxWidth().height(58.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("AuraConnect", Modifier.weight(1f), fontSize = 24.sp, fontWeight = FontWeight.Bold)
                target?.let { Text(it.name, Modifier.widthIn(max = 132.dp), maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 12.sp) }
                IconButton(onClick = { devicesOpen = true }) { Icon(Icons.Outlined.Tv, "Velg avspillingsenhet", tint = RemoteOrange) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                RemoteSection.entries.forEach { item ->
                    FilterChip(section == item, { section = item; feedback = null }, label = { Text(item.label) })
                }
            }
            OutlinedTextField(query, { query = it.take(100) }, Modifier.fillMaxWidth().padding(vertical = 8.dp),
                singleLine = true, placeholder = { Text("Søk i ${section.label}") }, shape = RoundedCornerShape(24.dp))
            if (!network) Pill("Gi tilgang til lokalt nettverk", onClick = requestNetwork)
            feedback?.let { Text(it, Modifier.padding(vertical = 6.dp), color = Color(0xFFFFB4A0), fontSize = 13.sp) }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when (section) {
                    RemoteSection.Box -> RemoteVideoFeed(runtime, query, ::sendVideo)
                    RemoteSection.Amp -> RemoteMusicFeed(runtime, query, ::sendMusic)
                    RemoteSection.Core -> RemoteCoreFeed(runtime, query, ::sendVideo)
                }
            }
            if (target != null) {
                val caption = if (section == RemoteSection.Amp) ampState?.title else transportVideo?.title
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(19.dp)).background(RemoteMenu).padding(8.dp)) {
                    caption?.takeIf(String::isNotBlank)?.let { Text(it, Modifier.padding(start = 8.dp), maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        TextButton(onClick = { if (section == RemoteSection.Amp) audio.previous() else tvKey(AuraRemoteKey.PREVIOUS) }) { Text("Forrige") }
                        TextButton(onClick = { if (section == RemoteSection.Amp) audio.toggle() else tvKey(AuraRemoteKey.PLAY_PAUSE) }) { Text("Spill / pause") }
                        TextButton(onClick = { if (section == RemoteSection.Amp) audio.next() else tvKey(AuraRemoteKey.NEXT) }) { Text("Neste") }
                    }
                }
                Spacer(Modifier.height(10.dp))
            }
        }
        LaunchedEffect(devicesOpen, ready) { if (devicesOpen && ready) connections.scanNearby() }
        if (devicesOpen) {
            RemoteDeviceChooser(connections, devices, network, requestNetwork, close = { devicesOpen = false }) {
                targetId = it
                prefs.putString("target.${section.name}", it)
                devicesOpen = false
            }
        }
        AuraConnectPrompts(connections)
    }
}

@Composable
private fun RemoteDeviceChooser(
    connections: BoxConnections, devices: List<AuraConnect.PairedDevice>, network: Boolean,
    requestNetwork: () -> Unit, close: () -> Unit, select: (String) -> Unit,
) {
    var address by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    AlertDialog(onDismissRequest = close, title = { Text("Avspillingsenhet") }, text = {
        Column(Modifier.heightIn(max = 510.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!network) Pill("Gi nettverkstilgang", onClick = requestNetwork)
            devices.forEach { device -> Pill(device.name, Icons.Outlined.Tv) { select(device.deviceId) } }
            if (devices.isEmpty()) Text("Ingen parede enheter for denne appen.")
            Text("Enheter i nærheten", fontWeight = FontWeight.SemiBold)
            connections.nearby.forEach { device -> Pill(device.name) { connections.pairWith(device) } }
            Pill("Søk igjen") { connections.scanNearby() }
            OutlinedTextField(address, { address = it.take(128) }, label = { Text("Adresse og port") }, singleLine = true)
            OutlinedTextField(code, { code = it.filter(Char::isDigit).take(6) }, label = { Text("Paringskode") }, singleLine = true)
            if (address.isNotBlank() && code.length == 6) Pill("Koble til") { connections.pairLocalAddress(address.trim(), code) }
            connections.message?.let { Text(it) }
        }
    }, confirmButton = { TextButton(onClick = close) { Text("Lukk") } })
}

private data class RemoteVideoCard(val title: TmdbTitle, val resume: AuraSyncResume? = null) {
    fun request() = RemoteVideo(title.ref.key, title.title, resume?.season, resume?.episode, resume?.positionMs ?: 0L)
}

@Composable
private fun RemoteVideoFeed(runtime: JvmExtensions, query: String, play: (RemoteVideo, Boolean) -> Unit) {
    var shows by rememberSaveable { mutableStateOf(false) }
    var grid by rememberSaveable { mutableStateOf(true) }
    var fullList by rememberSaveable { mutableStateOf(false) }
    var selected by remember { mutableStateOf<RemoteVideoCard?>(null) }
    val server = runtime.auraCore.server
    val sync by produceState<AuraVideoSync?>(null, server) {
        if (server != null) {
            while (true) {
                val response = runtime.auraCore.syncState() as? CoreResult.Ok
                value = response?.let { parseAuraVideoSync(it.data) }
                delay(15_000L)
            }
        }
    }
    val nearby = runtime.amp.localProfileSync.sharedResume("main")
    val resume = remember(sync, nearby) {
        (sync?.resume.orEmpty() + nearby).sortedByDescending { it.updatedAtMs }
            .distinctBy { Triple(it.refKey, it.season, it.episode) }.take(20)
    }
    val resumes by produceState(emptyList<RemoteVideoCard>(), resume) {
        value = remoteDetails(resume.map { it.refKey }).let { titles ->
            val index = titles.associateBy { it.ref.key }
            resume.mapNotNull { entry -> index[entry.refKey]?.let { RemoteVideoCard(it, entry) } }
        }
    }
    val savedKeys = sync?.saved.orEmpty() + runtime.amp.localProfileSync.sharedWatchlist("main")
    val matchingKeys = remember(savedKeys, shows) { savedKeys.filter { it.startsWith(if (shows) "tmdb:tv:" else "tmdb:movie:") } }
    val watchlist by produceState(emptyList<TmdbTitle>(), matchingKeys, fullList) {
        value = remoteDetails(if (fullList) matchingKeys else matchingKeys.take(20))
    }
    val trending by produceState(emptyList<TmdbTitle>()) {
        val sections = Catalog.load()
        value = interleave(titles(sections.movies), titles(sections.series)).take(20)
    }
    val new by produceState(emptyList<TmdbTitle>()) {
        value = coroutineScope {
            val movies = async { titles(Catalog.browse(MediaType.MOVIE, null, true)) }
            val shows = async { titles(Catalog.browse(MediaType.TV, null, true)) }
            interleave(movies.await(), shows.await()).take(20)
        }
    }
    val search by produceState(emptyList<TmdbTitle>(), query) {
        value = emptyList()
        if (query.isNotBlank()) {
            delay(300L)
            val results = Catalog.search(query.trim())
            value = interleave(titles(results.movies), titles(results.series))
        }
    }
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 14.dp)) {
        when {
            query.isNotBlank() -> items(search) { VideoListItem(RemoteVideoCard(it)) { selected = RemoteVideoCard(it) } }
            else -> {
                if (!fullList) {
                    item { RemoteHeading("Fortsett å se") }
                    item { if (resumes.isEmpty()) Text("Ingen synkroniserte titler ennå.") else VideoShelf(resumes, true) { selected = it } }
                }
                item {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        RemoteHeading("Watchlist", Modifier.weight(1f))
                        TextButton({ grid = !grid }) { Text(if (grid) "Liste" else "Rutenett") }
                        if (fullList) TextButton({ fullList = false }) { Text("Tilbake") }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(!shows, { shows = false }, label = { Text("Movies") })
                        FilterChip(shows, { shows = true }, label = { Text("TV Shows") })
                    }
                }
                if (watchlist.isEmpty()) item { Text("Ingen titler i denne listen.") }
                if (grid) items(watchlist.chunked(3)) { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEach { title -> VideoPoster(RemoteVideoCard(title), false, Modifier.weight(1f)) { selected = RemoteVideoCard(title) } }
                        repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                } else items(watchlist) { VideoListItem(RemoteVideoCard(it)) { selected = RemoteVideoCard(it) } }
                if (!fullList) {
                    if (matchingKeys.size > 20) item { TextButton({ fullList = true }) { Text("Vis flere") } }
                    if (new.isNotEmpty()) item { RemoteHeading("New & noteworthy"); VideoShelf(new.map(::RemoteVideoCard)) { selected = it } }
                    if (trending.isNotEmpty()) item { RemoteHeading("Trending & popular"); VideoShelf(trending.map(::RemoteVideoCard)) { selected = it } }
                }
            }
        }
    }
    selected?.let { item -> ChooseVideo(item, { selected = null }) { video, queue -> selected = null; play(video, queue) } }
}

@Composable
private fun ChooseVideo(item: RemoteVideoCard, close: () -> Unit, play: (RemoteVideo, Boolean) -> Unit) {
    val series = item.title.ref.type == MediaType.TV
    var season by remember(item) { mutableIntStateOf(item.resume?.season ?: 1) }
    val episodes by produceState(emptyList<TmdbEpisode>(), item, season) {
        value = if (series) (Catalog.episodes(item.title.ref, season) as? TmdbResult.Ok)?.value.orEmpty() else emptyList()
    }
    val seasonCount by produceState(1, item) {
        if (series) value = (Catalog.details(item.title.ref) as? TmdbResult.Ok)?.value?.seasons?.coerceAtLeast(1) ?: 1
    }
    AlertDialog(onDismissRequest = close, title = { Text(item.title.title) }, text = {
        if (series) LazyColumn(Modifier.heightIn(max = 380.dp)) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (season > 1) TextButton({ season-- }) { Text("‹") }
                    Text("Sesong $season")
                    if (season < seasonCount) TextButton({ season++ }) { Text("›") }
                }
            }
            items(episodes) { episode ->
                val video = item.request().copy(season = season, episode = episode.number, positionMs = 0)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton({ play(video, false) }, Modifier.weight(1f)) { Text("${episode.number}. ${episode.name}") }
                    TextButton({ play(video, true) }) { Text("+ Kø") }
                }
            }
        } else Text(item.title.overview.take(260))
    }, confirmButton = {
        if (!series || item.resume != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton({ play(item.request(), true) }) { Text("+ Kø") }
                Pill(if (item.resume != null) "Fortsett" else "Spill", Icons.Outlined.PlayArrow,
                    playback = true) { play(item.request(), false) }
            }
        }
    }, dismissButton = { TextButton(onClick = close) { Text("Lukk") } })
}

@Composable
private fun RemoteCoreFeed(runtime: JvmExtensions, query: String, play: (RemoteVideo, Boolean) -> Unit) {
    val server = runtime.auraCore.server
    val rows by produceState(emptyList<Pair<MediaType, Map<*, *>>>(), server, query) {
        value = emptyList()
        if (server != null) {
            delay(if (query.isBlank()) 0 else 300L)
            val core = runtime.auraCore
            value = coroutineScope {
                val movies = async { (core.mediaRequest("/movies?limit=20&sort=added") as? CoreResult.Ok)?.data }
                val shows = async { (core.mediaRequest("/shows?limit=20&sort=added") as? CoreResult.Ok)?.data }
                val search = if (query.isBlank()) null else core.mediaSearch(query)
                val searchData = (search as? CoreResult.Ok)?.data
                val movieRows = if (query.isBlank()) movies.await()?.get("items").maps() else searchData?.get("movies").maps()
                val showRows = if (query.isBlank()) shows.await()?.get("items").maps() else searchData?.get("shows").maps()
                movieRows.map { MediaType.MOVIE to it } + showRows.map { MediaType.TV to it }
            }
        }
    }
    var settings by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<RemoteVideoCard?>(null) }
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            TextButton({ settings = !settings }) { Text(if (settings) "Lukk AuraCore-innstillinger" else "Koble til eller administrer AuraCore") }
        }
        if (settings || server == null) item { runtime.SettingsSections(AuraIntegrationSection.Core) }
        else {
            item { RemoteHeading("AuraLibrary") }
            if (rows.isEmpty()) item { Text("Ingen titler funnet i biblioteket.") }
            items(rows) { (type, row) ->
                val id = (row["tmdb_id"] as? Number)?.toInt()?.takeIf { it > 0 }
                val title = row["title"] as? String ?: return@items
                if (id == null) Text(title, Modifier.padding(10.dp))
                else {
                    val card = RemoteVideoCard(TmdbTitle(TitleRef(type, id), title, row["overview"] as? String ?: "", null, null,
                        null, null, 0, emptyList()))
                    VideoListItem(card) { selected = card }
                }
            }
        }
    }
    selected?.let { item -> ChooseVideo(item, { selected = null }) { video, queue -> selected = null; play(video, queue) } }
}

@Composable
private fun RemoteMusicFeed(runtime: JvmExtensions, query: String, play: (List<AuraTrackReference>, Boolean) -> Unit) {
    val server = runtime.auraCore.server
    val sync by produceState<Map<String, Any?>>(emptyMap(), server) {
        if (server != null) value = (runtime.auraCore.syncState() as? CoreResult.Ok)?.data.orEmpty()
    }
    val search by produceState(emptyList<AuraTrackReference>(), server, query) {
        value = emptyList()
        if (server != null && query.isNotBlank()) {
            delay(300)
            val encoded = query.encodeURLParameter()
            val response = runtime.auraCore.musicLibraryRequest("/search?q=$encoded") as? CoreResult.Ok
            value = response?.data?.get("tracks").maps().mapNotNull { remoteTrack(it, fromCoreLibrary = true) }
        }
    }
    var playlist by remember { mutableStateOf<Map<*, *>?>(null) }
    val playlists = sync["playlists"].maps().filter { it["kind"] == "music" }
    val likes = (sync["likes"] as? Map<*, *>)?.get("tracks").maps().mapNotNull { remoteTrack(it) }
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (server == null) item { Text("Koble til AuraCore for å hente spillelister, likte låter og musikksøk.") }
        else if (query.isNotBlank()) {
            item { RemoteHeading("Låter") }
            items(search) { TrackRow(it, play) }
        } else {
            item { RemoteHeading("Spillelister") }
            if (playlists.isEmpty()) item { Text("Ingen synkroniserte spillelister.") }
            items(playlists) { list ->
                val title = list["name"] as? String ?: return@items
                Pill(title) { playlist = list }
            }
            item { RemoteHeading("Likte låter") }
            if (likes.isEmpty()) item { Text("Ingen synkroniserte likte låter.") }
            items(likes.take(20)) { TrackRow(it, play) }
        }
    }
    playlist?.let { list ->
        val tracks = list["items"].maps().mapNotNull { remoteTrack(it) }
        AlertDialog(onDismissRequest = { playlist = null }, title = { Text(list["name"] as? String ?: "Spilleliste") }, text = {
            LazyColumn(Modifier.heightIn(max = 380.dp)) {
                if (tracks.isEmpty()) item { Text("Ingen låter i spillelisten.") }
                items(tracks) { TrackRow(it, play) }
            }
        }, confirmButton = {
            if (tracks.isNotEmpty()) TextButton({ playlist = null; play(tracks, false) }) { Text("Spill alle") }
        }, dismissButton = { TextButton({ playlist = null }) { Text("Lukk") } })
    }
}

private fun Any?.maps(): List<Map<*, *>> = (this as? List<*>)?.filterIsInstance<Map<*, *>>().orEmpty()

private fun remoteTrack(row: Map<*, *>, fromCoreLibrary: Boolean = false): AuraTrackReference? {
    fun text(vararg names: String) = names.firstNotNullOfOrNull { row[it] as? String }.orEmpty()
    val id = text("track_id", "entity_id", "id", "media_id").ifBlank { return null }
    val title = text("title", "name").ifBlank { return null }
    val source = if (fromCoreLibrary) "amc" else id.substringBefore(':').lowercase().takeIf { it in AuraPlaySource.ALL }
    val sourceRef = if (fromCoreLibrary) id else source?.let { id.substringAfter(':') }
    return AuraTrackReference(if (fromCoreLibrary) "amc:$id" else id, title, text("artist", "subtitle", "artist_name"),
        (row["duration_ms"] as? Number)?.toLong() ?: 0L, isrc = text("isrc").ifBlank { null },
        album = text("album", "album_name").ifBlank { null }, source = source, sourceRef = sourceRef)
}

@Composable
private fun TrackRow(track: AuraTrackReference, play: (List<AuraTrackReference>, Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(15.dp)).background(RemoteSurface).padding(start = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).clickable { play(listOf(track), false) }.padding(vertical = 10.dp)) {
            Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(track.artist, color = Color.LightGray, fontSize = 12.sp)
        }
        TextButton({ play(listOf(track), true) }) { Text("+ Kø") }
    }
}

@Composable
private fun RemoteHeading(title: String, modifier: Modifier = Modifier) {
    Text(title, modifier.padding(top = 6.dp, bottom = 4.dp), fontWeight = FontWeight.Bold, fontSize = 19.sp)
}

@Composable
private fun VideoShelf(items: List<RemoteVideoCard>, wide: Boolean = false, select: (RemoteVideoCard) -> Unit) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
        items(items) { item -> VideoPoster(item, wide, Modifier.width(if (wide) 206.dp else 116.dp)) { select(item) } }
    }
}

@Composable
private fun VideoPoster(item: RemoteVideoCard, wide: Boolean, modifier: Modifier, select: () -> Unit) {
    val art = TmdbImages.url(if (wide) "w500" else "w342", if (wide) item.title.backdropPath ?: item.title.posterPath else item.title.posterPath)
    Column(modifier.clickable(onClick = select)) {
        Box(Modifier.fillMaxWidth().aspectRatio(if (wide) 16f / 9f else 2f / 3f).clip(RoundedCornerShape(13.dp)).background(RemoteSurface)) {
            AsyncImage(art, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            if (wide) Icon(Icons.Outlined.PlayArrow, null, Modifier.align(Alignment.BottomStart).padding(8.dp), tint = Color.White)
        }
        Text(item.title.title, Modifier.padding(top = 3.dp), maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 13.sp)
    }
}

@Composable
private fun VideoListItem(item: RemoteVideoCard, select: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(13.dp)).background(RemoteSurface).clickable(onClick = select).padding(8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        AsyncImage(TmdbImages.url("w92", item.title.posterPath), null,
            Modifier.width(38.dp).aspectRatio(2f / 3f).clip(RoundedCornerShape(6.dp)), contentScale = ContentScale.Crop)
        Text(item.title.title, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
        Icon(Icons.Outlined.PlayArrow, null, tint = RemoteOrange)
    }
}

private suspend fun remoteDetails(keys: List<String>): List<TmdbTitle> = coroutineScope {
    val permits = Semaphore(5)
    keys.distinct().mapNotNull(TitleRef::parse).map { ref ->
        async { permits.withPermit { (Catalog.details(ref) as? TmdbResult.Ok)?.value?.asTitle() } }
    }.mapNotNull { it.await() }
}

private fun interleave(movies: List<TmdbTitle>, shows: List<TmdbTitle>) =
    (0 until maxOf(movies.size, shows.size)).flatMap { listOfNotNull(movies.getOrNull(it), shows.getOrNull(it)) }
