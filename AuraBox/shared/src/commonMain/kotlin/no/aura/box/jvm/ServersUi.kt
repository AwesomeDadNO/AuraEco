package no.aura.box.jvm

import no.aura.box.t
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import no.aura.box.ui.*
import no.aura.os.v2.mediaserver.*
import no.aura.os.v2.tmdb.TmdbTitle

internal fun ServerKind.color() = when (this) {
    ServerKind.PLEX -> Color(0xFFFFB343); ServerKind.EMBY -> Color(0xFF76C873); ServerKind.JELLYFIN -> Color(0xFFAE9AFF)
}

/** Medieservere: each connected server's libraries; films/series open their title page, the rest play directly. */
@Composable
internal fun ServersPage(ext: JvmExtensions, open: (TmdbTitle) -> Unit, openSettings: () -> Unit) {
    val servers = ext.servers
    val scope = rememberCoroutineScope()
    var library by remember { mutableStateOf<Pair<ServerAccount, MediaLibrary>?>(null) }
    var items by remember(library) { mutableStateOf<List<MediaEntry>?>(null) }
    var series by remember { mutableStateOf<Pair<ServerAccount, MediaEntry>?>(null) }
    var episodes by remember(series) { mutableStateOf<List<MediaEntry>?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(library) { library?.let { (a, l) -> items = servers.items(a, l, limit = 120)?.items.orEmpty() } }
    LaunchedEffect(series) { series?.let { (a, s) -> episodes = servers.episodes(a, s) } }
    fun play(account: ServerAccount, entry: MediaEntry) = scope.launch {
        note = t("Starting %s …", entry.title)
        val url = servers.open(account, entry)
        note = if (url == null) t("The server returned no playable stream.") else null
        if (url != null) ext.playVideo(url, entry.title, account.kind.title)
    }
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (library != null || series != null) Pill(t("Back"), Icons.Outlined.ArrowBack) { if (series != null) series = null else library = null }
            Text(series?.second?.title ?: library?.second?.name ?: t("Media servers"), fontSize = 30.sp, fontWeight = FontWeight.ExtraBold)
        }
        note?.let { StatusText(it) }
        when {
            servers.accounts.isEmpty() -> {
                StatusText("Ingen medieserver er koblet til. Koble til Plex, Jellyfin eller Emby i Innstillinger.")
                Pill(t("Open settings"), primary = true, onClick = openSettings)
            }
            series != null -> {
                val list = episodes
                if (list == null) StatusText(t("Loading episodes …"))
                else LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
                    items(list, key = { it.id }) { e -> EntryRow(e, "S${e.seasonNumber ?: "?"} E${e.episodeNumber ?: "?"}") { play(series!!.first, e) } }
                }
            }
            library != null -> {
                val list = items
                if (list == null) StatusText("Henter …")
                else if (list.isEmpty()) StatusText("Biblioteket er tomt.")
                else LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
                    items(list, key = { it.id }) { e ->
                        EntryRow(e, listOfNotNull(e.year?.toString(), e.artist, e.album).joinToString(" · ")) {
                            when (e.type) {
                                EntryType.SERIES -> scope.launch { servers.asTitle(e)?.let(open) ?: run { series = library!!.first to e } }
                                EntryType.MOVIE -> scope.launch { servers.asTitle(e)?.let(open) ?: play(library!!.first, e) }
                                EntryType.ARTIST, EntryType.ALBUM -> note = t("Music from the server plays in AuraAmp → Media servers.")
                                else -> play(library!!.first, e)
                            }
                        }
                    }
                }
            }
            else -> LazyColumn(verticalArrangement = Arrangement.spacedBy(16.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
                servers.accounts.forEach { account ->
                    item(account.key) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(account.kind.title, color = account.kind.color(), fontWeight = FontWeight.Bold)
                                Text("${account.serverName} · ${account.userName}", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                            }
                            val libs = servers.libraries[account]
                            if (libs == null) StatusText("Serveren svarer ikke.")
                            else FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                libs.forEach { lib ->
                                    Pill(lib.name, when (lib.type) {
                                        LibraryType.MOVIES -> Icons.Outlined.Movie; LibraryType.SHOWS -> Icons.Outlined.Tv
                                        LibraryType.MUSIC -> Icons.Outlined.LibraryMusic; else -> Icons.Outlined.Folder
                                    }) { library = account to lib }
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
private fun EntryRow(e: MediaEntry, sub: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().widthIn(max = 900.dp).clip(RoundedCornerShape(10.dp)).background(SurfaceColor).clickable(onClick = onClick).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(when (e.type) {
            EntryType.MOVIE -> Icons.Outlined.Movie; EntryType.SERIES -> Icons.Outlined.Tv; EntryType.EPISODE -> Icons.Outlined.PlayCircle
            EntryType.TRACK -> Icons.Outlined.MusicNote; EntryType.ALBUM -> Icons.Outlined.Album; EntryType.ARTIST -> Icons.Outlined.Person; else -> Icons.Outlined.Folder
        }, null, tint = Orange)
        Column(Modifier.weight(1f)) {
            Text(e.title, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (sub.isNotBlank()) Text(sub, color = Color.LightGray, fontSize = 12.sp)
        }
        if (e.resumeMs != null && e.durationMs != null && e.durationMs > 0) LinearProgressIndicator({ (e.resumeMs.toFloat() / e.durationMs).coerceIn(0f, 1f) }, Modifier.width(80.dp), color = Orange)
        if (e.played) Icon(Icons.Outlined.CheckCircle, t("Watched"), tint = Color.Gray)
    }
}

/** Settings → Medieservere: connected accounts, and sign-in for Plex (plex.tv/link) or Jellyfin/Emby (address, user, password). */
@Composable
internal fun ServerSettings(ext: JvmExtensions) {
    val servers = ext.servers
    val scope = rememberCoroutineScope()
    var connecting by remember { mutableStateOf<ServerKind?>(null) }
    servers.accounts.forEach { a ->
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(a.kind.title, color = a.kind.color(), fontWeight = FontWeight.Bold)
            Column(Modifier.weight(1f)) {
                Text(a.serverName, fontWeight = FontWeight.SemiBold)
                Text("${a.userName} · ${if (servers.libraries[a] != null) t("connected") else t("not responding")}", color = Color.LightGray, fontSize = 12.sp)
            }
            Pill(t("Remove")) { scope.launch { servers.remove(a) } }
        }
    }
    when (val kind = connecting) {
        null -> FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ServerKind.entries.forEach { k -> Pill(t("Connect %s", k.title)) { connecting = k } }
            Pill(t("Refresh")) { scope.launch { servers.refresh() } }
        }
        ServerKind.PLEX -> PlexConnect(servers) { connecting = null }
        else -> PasswordConnect(kind, servers) { connecting = null }
    }
}

@Composable
private fun PasswordConnect(kind: ServerKind, servers: MediaServers, close: () -> Unit) {
    var address by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var approval by remember(address) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    Text(t("Connect %s", kind.title), fontWeight = FontWeight.Bold)
    Field(t("Server address"), address, { address = it.take(ServerAddress.MAX); status = null })
    Field(t("Username"), user, { user = it.take(128) })
    Field(t("Password"), password, { password = it.take(256) }, secret = true)
    if (approval) Text("Serveren bruker HTTP på hjemmenettet. Innloggingen sendes ukryptert på dette nettverket.", color = Color.LightGray, fontSize = 13.sp)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Pill(if (busy) t("Connecting …") else if (approval) t("Accept HTTP and connect") else t("Connect"), primary = true) {
            if (!busy) when (val parsed = ServerAddress.parse(address, approval)) {
                is ServerAddress.Parse.NeedsLanHttpApproval -> approval = true
                is ServerAddress.Parse.Rejected -> status = parsed.reason
                is ServerAddress.Parse.Ok -> scope.launch {
                    busy = true
                    when (val result = servers.signIn(kind, parsed.address, approval, user.trim(), password)) {
                        is MediaResult.Failure -> status = result.error.message()
                        is MediaResult.Ok -> if (servers.add(result.value)) close() else status = t("Could not save the connection.")
                    }
                    busy = false
                }
            }
        }
        Pill(t("Cancel"), onClick = close)
    }
    status?.let { Text(it, color = Color.LightGray) }
}

@Composable
private fun PlexConnect(servers: MediaServers, close: () -> Unit) {
    val plex = servers.service.plex
    val scope = rememberCoroutineScope()
    val uri = LocalUriHandler.current
    var request by remember { mutableIntStateOf(0) }
    var link by remember { mutableStateOf<PlexPin?>(null) }
    var owner by remember { mutableStateOf<PlexUser?>(null) }
    var selectedUser by remember { mutableStateOf<PlexUser?>(null) }
    var homeUsers by remember { mutableStateOf<List<PlexHomeUser>>(emptyList()) }
    var protectedUser by remember { mutableStateOf<PlexHomeUser?>(null) }
    var profilePin by remember { mutableStateOf("") }
    var available by remember { mutableStateOf<List<PlexServer>>(emptyList()) }
    var status by remember { mutableStateOf(t("Getting link code …")) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(request) {
        link = null
        val pin = when (val result = plex.createPin()) {
            is MediaResult.Failure -> { status = result.error.message(); return@LaunchedEffect }
            is MediaResult.Ok -> result.value
        }
        link = pin
        status = t("Waiting for approval in Plex")
        while (true) {
            delay(2_000)
            when (val result = plex.checkPin(pin)) {
                is MediaResult.Ok -> { owner = result.value; homeUsers = plex.homeUsers(result.value); status = t("Choose a Plex user"); break }
                is MediaResult.Failure -> if (result.error != MediaError.PENDING) { link = null; status = result.error.message(); break }
            }
        }
    }
    fun useUser(user: PlexUser) {
        if (busy) return
        scope.launch {
            busy = true; selectedUser = user; status = t("Loading servers …")
            when (val result = plex.servers(user)) {
                is MediaResult.Failure -> status = result.error.message()
                is MediaResult.Ok -> { available = result.value; status = if (available.isEmpty()) t("No Plex servers are available for this user.") else t("Choose a server") }
            }
            busy = false
        }
    }
    fun switch(user: PlexUser, member: PlexHomeUser, pin: String) {
        if (busy) return
        scope.launch {
            busy = true
            val result = plex.switchHomeUser(user, member, pin)
            busy = false
            when (result) {
                is MediaResult.Failure -> status = result.error.message()
                is MediaResult.Ok -> { protectedUser = null; profilePin = ""; useUser(result.value) }
            }
        }
    }
    Text("Koble til Plex", fontWeight = FontWeight.Bold)
    when {
        selectedUser != null -> {
            Text(t("User · %s", selectedUser?.name))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                available.forEach { server ->
                    Pill(server.name) {
                        val user = selectedUser ?: return@Pill
                        if (!busy) scope.launch {
                            busy = true; status = t("Connecting to %s …", server.name)
                            when (val result = plex.connect(user, server, allowLanHttp = false)) {
                                is MediaResult.Failure -> status = result.error.message()
                                is MediaResult.Ok -> if (servers.add(result.value)) close() else status = t("Could not save the Plex connection.")
                            }
                            busy = false
                        }
                    }
                }
                Pill(t("Choose another user")) { if (!busy) { selectedUser = null; available = emptyList(); status = t("Choose a Plex user") } }
            }
        }
        owner != null -> {
            val account = owner ?: return
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill(account.name, primary = true) { useUser(account) }
                homeUsers.filterNot { it.id == account.id }.forEach { member ->
                    Pill(member.name) { if (member.protected) { protectedUser = member; profilePin = "" } else switch(account, member, "") }
                }
            }
            protectedUser?.let { member ->
                Field(t("PIN for %s", member.name), profilePin, { profilePin = it.filter(Char::isDigit).take(4) }, secret = true)
                Pill(t("Use profile")) { switch(account, member, profilePin) }
            }
        }
        link != null -> {
            Text(t("Go to plex.tv/link and enter the code:"))
            Text(link?.code.orEmpty(), fontSize = 34.sp, fontWeight = FontWeight.Bold, color = Orange)
            Pill(t("Open plex.tv/link")) { runCatching { uri.openUri(PlexPin.LINK_URL) } }
        }
        else -> Pill(t("Request a new code")) { request++ }
    }
    Text(status, color = Color.LightGray)
    Pill(t("Cancel"), onClick = close)
}
