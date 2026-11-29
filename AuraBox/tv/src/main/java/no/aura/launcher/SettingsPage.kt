package no.aura.launcher

import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import no.aura.box.I18n
import no.aura.box.Language
import no.aura.box.t

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Brush
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import no.aura.os.v2.mediaserver.*
import no.aura.os.v2.ultramax.UltraCode

internal data class SettingsInputModel(
    val value: String,
    val draft: String = value,
    val editing: Boolean = false,
    val secret: Boolean = false,
) {
    val displayValue: String get() = if (secret && value.isNotEmpty()) "••••••••" else value
    fun begin() = copy(draft = value, editing = true)
    fun type(text: String) = copy(draft = text)
    fun cancel() = copy(draft = value, editing = false)
    fun save() = copy(value = draft, editing = false)
}

private enum class SettingsSection(private val labelKey: String) {
    General("General"), Playback("Playback"), LocalSync("AuraSync"), Core("AuraCore"),
    ContinueWatching("Continue watching"), Connections("Connections"), Launcher("Home app"),
    Sports("Sports"), Users("Users"), Status("Status"), About("About");

    val label get() = t(labelKey)
}

@Composable
internal fun SettingsPanel(
    playback: PlaybackSettings, tmdbConnected: Boolean, tvHistory: TvHistory, modules: ModuleSettings,
    tvEnabled: Boolean, canManageTvAccess: Boolean, setTvAccess: (Boolean) -> Unit, openSports: Boolean = false, openMusicSettings: () -> Unit, onLanguageChange: (Language) -> Unit,
    weatherCity: String, onWeatherCityChange: (String) -> Unit, playbackOptions: @Composable () -> Unit,
    ambientSettings: (@Composable () -> Unit)? = null, syncSettings: @Composable () -> Unit, localSyncSettings: @Composable () -> Unit, connectSettings: @Composable () -> Unit, sportsSettings: @Composable () -> Unit, close: () -> Unit,
) {
    val servers = LocalMediaServers.current ?: return
    val simkl = LocalSimkl.current
    val auraCore = LocalAuraCore.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(playback) { playback.refresh() }
    var current by remember { mutableStateOf<ServerKind?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    val profiles = LocalProfiles.current
    val owner = profiles?.mayCreate() == true
    val sections = if (owner) SettingsSection.entries else listOf(SettingsSection.General, SettingsSection.Playback, SettingsSection.About)
    var section by remember(owner) { mutableStateOf(if (owner && openSports) SettingsSection.Sports else SettingsSection.General) }
    val categories = remember { SettingsSection.entries.associateWith { FocusRequester() } }
    val density = LocalDensity.current
    Dialog(onDismissRequest = { if (current != null) current = null else close() },
        properties = DialogProperties(usePlatformDefaultWidth = false)) {
        CompositionLocalProvider(LocalDensity provides Density(density.density * .82f, density.fontScale)) {
            Column(Modifier.fillMaxSize().background(Color(0xFF0E1518)).padding(20.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(t("Settings"), fontSize = 26.sp, fontWeight = FontWeight.ExtraBold)
                    Pill(t("Close"), onClick = close)
                }
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(vertical = 12.dp)) {
                    items(sections) { option ->
                        FilterButton(option.label, selected = section == option,
                            modifier = Modifier.focusRequester(categories.getValue(option))) {
                            section = option
                            current = null
                        }
                    }
                }
                key(section) {
                    LazyColumn(Modifier.weight(1f).fillMaxWidth().focusProperties { up = categories.getValue(section) },
                        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(9.dp)) {
                        item { Text(section.label, fontSize = 29.sp, fontWeight = FontWeight.ExtraBold) }
                        when (section) {
                            SettingsSection.LocalSync -> item {
                                if (profiles?.active == "main") SettingsCard("AuraSync") { localSyncSettings() }
                            }
                            SettingsSection.Core -> {
                                if (auraCore != null && profiles?.active == "main") {
                                    item { SettingsCard("AuraCore") { no.aura.corelink.AuraCoreSettings(auraCore, ::findAuraCore) } }
                                    item { SettingsCard(t("AuraCore backup and sync")) { syncSettings() } }
                                    item { connectSettings() }
                                    item { UltraMaxSection(playback) }
                                    if (ambientSettings != null) item { SettingsCard("Ambient-modus") { ambientSettings() } }
                                } else item { Text(t("AuraCore is managed by the main profile.")) }
                            }

                            SettingsSection.Playback -> {
                                item { playbackOptions() }
                                if (owner) item {
                                    SettingsCard(t("True black bars")) {
                                        SettingsToggle(t("True black bars"), playback.trueBlackBars, playback::updateTrueBlackBars)
                                    }
                                }
                            }
                            SettingsSection.ContinueWatching -> item {
                                SettingsCard("Android TV") {
                                    Text(when {
                                        !canManageTvAccess -> "Delt seerhistorikk er tilgjengelig i hovedprofilen."
                                        !tvEnabled -> "Viser historikk fra AuraBox og eventuelt SIMKL."
                                        tvHistory.blocked -> "Android TV har ikke gitt tilgang til delt seerhistorikk."
                                        tvHistory.items.isEmpty() -> "Ingen delte titler fra andre TV-apper akkurat nå."
                                        else -> "%d titler tilgjengelig fra Android TV.".format(tvHistory.items.size)
                                    }, color = Color.LightGray)
                                    if (canManageTvAccess) {
                                        SettingsToggle("Vis historikk fra Android TV", tvEnabled, setTvAccess)
                                        if (tvEnabled && tvHistory.blocked) Pill(t("Request access")) { setTvAccess(true) }
                                    }
                                }
                            }
                            SettingsSection.General -> {
                                item {
                                    SettingsCard(t("Modules")) {
                                        SettingsToggle("AuraAmp", modules.flags.amp, modules::setAmp)
                                        SettingsToggle("AuraSports", modules.flags.sports, modules::setSports)
                                        SettingsToggle("Anime", modules.flags.anime, modules::setAnime)
                                        SettingsToggle("AuraLive", modules.flags.live, modules::setLive)
                                    }
                                }
                                item {
                                    SettingsCard(t("Language")) {
                                        Language.entries.forEach { language ->
                                            FilterButton(language.native, I18n.language == language) { onLanguageChange(language) }
                                        }
                                    }
                                }
                                item {
                                    SettingsCard(t("Weather by the clock")) {
                                        SettingsField(t("City"), weatherCity, change = onWeatherCityChange)
                                    }
                                }
                            }
                            SettingsSection.Launcher -> item { SettingsCard("AuraOS som hjemapp") { HomeSettings() } }
                            SettingsSection.Sports -> item { sportsSettings() }
                            SettingsSection.Users -> item {
                                if (profiles != null) SettingsCard("Lokale profiler") { ProfileControls(profiles, manage = true) }
                            }
                            SettingsSection.About -> item {
                                SettingsCard("AuraOS · Aura System") {
                                    Text("AuraOS samler film, serier, musikk og live-innhold i én TV-opplevelse.")
                                    Text(t("Version %s · Build %s", BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE))
                                    Text("Oppdateringer installeres med et nytt AuraOS-bygg.", color = Color.LightGray)
                                }
                            }
                            SettingsSection.Status -> {
                                item {
                                    SettingsCard(t("Connection status")) {
                                        Text(if (tmdbConnected) "TMDB · Katalog lastet" else "TMDB · Katalogen er ikke lastet")
                                        Text("AuraMax · " + if (playback.connected) t("Connected") else t("Disconnected"))
                                        if (profiles?.active == "main") Pill("Se AuraAmp-tilkoblinger", onClick = openMusicSettings)
                                        Text("SIMKL · " + if (simkl?.connected == true) t("Connected") else t("Disconnected"))
                                        listOf(ServerKind.PLEX, ServerKind.EMBY, ServerKind.JELLYFIN).forEach { kind ->
                                            val names = servers.accounts.filter { it.kind == kind }.joinToString { it.serverName }
                                            Text("${kind.title} · " + names.ifEmpty { t("Disconnected") })
                                        }
                                    }
                                }

                            }
                            SettingsSection.Connections -> if (current != null) item(key = current) {
                                ConnectServer(current ?: return@item, servers) { current = null }
                            } else {
                                if (simkl != null && profiles?.active == "main") item("simkl") { SettingsCard("SIMKL") { SimklSettings(simkl) } }
                                listOf(ServerKind.PLEX, ServerKind.EMBY, ServerKind.JELLYFIN).forEach { kind ->
                                    item(kind) {
                                        SettingsCard(kind.title) {
                                            val accounts = servers.accounts.filter { it.kind == kind }
                                            if (accounts.isEmpty()) Text(t("No connection"), color = Color.LightGray)
                                            accounts.forEach { account ->
                                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                                    Text("${account.serverName} · ${account.userName}", Modifier.weight(1f))
                                                    Pill(t("Disconnect")) {
                                                        scope.launch {
                                                            notice = if (servers.remove(account)) null else t("Could not remove the connection.")
                                                        }
                                                    }
                                                }
                                            }
                                            Pill(if (kind == ServerKind.PLEX) t("Connect with PIN") else t("Connect")) {
                                                notice = null
                                                current = kind
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        notice?.let { status -> item { Text(status, color = Color.LightGray) } }
                    }
                }
            }
            LaunchedEffect(Unit) { withFrameNanos { }; categories.getValue(section).requestFocus() }
        }
    }
}

@Composable
private fun SettingsToggle(label: String, enabled: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text(label)
        FilterButton(if (enabled) t("On") else t("Off"), selected = enabled) { change(!enabled) }
    }
}

@Composable
private fun SettingsCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(10.dp)
    Column(Modifier.fillMaxWidth().background(SurfaceColor, shape)
        .border(1.dp, Color(0x2FFFFFFF), shape).padding(15.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, fontSize = 19.sp, fontWeight = FontWeight.Bold)
        content()
    }
}

@Composable
private fun UltraMaxSection(playback: PlaybackSettings) {
    var edit by remember { mutableStateOf(false) }
    var value by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val focus = remember { FocusRequester() }
    SettingsCard("AuraMax · UltraMax") {
        Text(if (playback.connected) t("Connected") else t("No connection"), color = Color.LightGray)
        if (edit) {
            SettingsField("UltraMax-kode", value, { value = it.take(UltraCode.LENGTH) }, focus, secret = true)
            LaunchedEffect(Unit) { focus.requestFocus() }
            Pill(if (busy) t("Connecting …") else t("Confirm code")) {
                if (!busy) scope.launch {
                    busy = true
                    message = playback.connect(value)
                    busy = false
                    if (playback.connected) { edit = false; value = "" }
                }
            }
        } else if (playback.connected) {
            Pill(t("Disconnect")) { scope.launch { playback.disconnect(); message = null } }
        } else Pill(t("Enter code")) { edit = true }
        message?.let { Text(it, color = Color.LightGray) }
    }
}

@Composable
private fun ConnectServer(kind: ServerKind, servers: MediaServers, close: () -> Unit) {
    val focus = remember { FocusRequester() }
    SettingsCard("Koble til ${kind.title}") {
        if (kind == ServerKind.PLEX) PlexConnect(servers, focus, close)
        else ServerPasswordConnect(kind, servers, focus, close)
        Pill(t("Cancel"), onClick = close)
    }
}

@Composable
private fun ServerPasswordConnect(kind: ServerKind, servers: MediaServers, focus: FocusRequester, close: () -> Unit) {
    var address by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var approval by remember(address) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    SettingsField("Serveradresse", address, { address = it.take(ServerAddress.MAX); status = null }, focus)
    SettingsField(t("Username"), user, { user = it.take(128) })
    SettingsField(t("Password"), password, { password = it.take(256) }, secret = true)
    LaunchedEffect(Unit) { withFrameNanos { }; focus.requestFocus() }
    if (approval) {
        Text("Serveren bruker HTTP på hjemmenettet. Innloggingen sendes ukryptert på dette nettverket.", color = Color.LightGray)
    }
    Pill(if (busy) t("Connecting …") else if (approval) "Godta HTTP og koble til" else t("Connect")) {
        if (!busy) when (val parsed = ServerAddress.parse(address, approval)) {
            is ServerAddress.Parse.NeedsLanHttpApproval -> approval = true
            is ServerAddress.Parse.Rejected -> status = parsed.reason
            is ServerAddress.Parse.Ok -> scope.launch {
                busy = true
                when (val result = servers.signIn(kind, parsed.address, approval, user.trim(), password)) {
                    is MediaResult.Failure -> status = result.error.message()
                    is MediaResult.Ok -> if (servers.add(result.value)) close() else {
                        status = t("Could not save the connection.")
                    }
                }
                busy = false
            }
        }
    }
    status?.let { Text(it, color = Color.LightGray) }
}

@Composable
internal fun SettingsField(
    label: String, value: String, change: (String) -> Unit,
    focus: FocusRequester? = null, secret: Boolean = false,
) {
    TvSettingsField(label, value, change, focus, secret)
}

@Composable
internal fun TvSettingsField(
    label: String,
    value: String,
    change: (String) -> Unit,
    focus: FocusRequester? = null,
    secret: Boolean = false,
) {
    var editing by remember { mutableStateOf(false) }
    var draft by remember(value, editing) { mutableStateOf(value) }
    val rowFocus = focus ?: remember { FocusRequester() }
    val inputFocus = remember { FocusRequester() }
    val scope = rememberCoroutineScope()
    val shape = RoundedCornerShape(10.dp)
    Row(Modifier.fillMaxWidth().height(48.dp).background(Color(0x55172127), shape)
        .border(1.dp, Color(0x45FFFFFF), shape).focusRequester(rowFocus)
        .clickable { draft = value; editing = true }.padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, color = Color.LightGray)
        Text(if (secret && value.isNotEmpty()) "••••••••" else value.ifBlank { t("Select to type") },
            color = if (value.isBlank()) Color(0xFF87939A) else Color.White, maxLines = 1)
    }
    if (editing) SettingsEditDialog(label, draft, { draft = it }, secret,
        save = {
            change(draft)
            editing = false
            scope.launch { withFrameNanos { }; rowFocus.requestFocus() }
        }, cancel = {
            editing = false
            scope.launch { withFrameNanos { }; rowFocus.requestFocus() }
        }, inputFocus = inputFocus)
}

@Composable
internal fun SettingsEditDialog(
    label: String,
    value: String,
    change: (String) -> Unit,
    secret: Boolean,
    save: () -> Unit,
    cancel: () -> Unit,
    inputFocus: FocusRequester = remember { FocusRequester() },
) {
    Dialog(onDismissRequest = cancel, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.width(560.dp).background(SurfaceColor, RoundedCornerShape(10.dp))
            .border(1.dp, Color(0x45FFFFFF), RoundedCornerShape(10.dp)).padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(label, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            OutlinedTextField(value, change, Modifier.fillMaxWidth().focusRequester(inputFocus),
                singleLine = true, shape = RoundedCornerShape(10.dp),
                visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Pill(t("Save"), primary = true, onClick = save)
                Pill(t("Cancel"), onClick = cancel)
            }
        }
        LaunchedEffect(Unit) { withFrameNanos { }; inputFocus.requestFocus() }
    }
}

@Composable
private fun PlexConnect(servers: MediaServers, focus: FocusRequester, close: () -> Unit) {
    val plex = servers.service.plex
    val scope = rememberCoroutineScope()
    var request by remember { mutableIntStateOf(0) }
    var link by remember { mutableStateOf<PlexPin?>(null) }
    var owner by remember { mutableStateOf<PlexUser?>(null) }
    var selectedUser by remember { mutableStateOf<PlexUser?>(null) }
    var homeUsers by remember { mutableStateOf<List<PlexHomeUser>>(emptyList()) }
    var protectedUser by remember { mutableStateOf<PlexHomeUser?>(null) }
    var profilePin by remember { mutableStateOf("") }
    var available by remember { mutableStateOf<List<PlexServer>>(emptyList()) }
    var status by remember { mutableStateOf("Henter koblingskode …") }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(request) {
        link = null
        val pin = when (val result = plex.createPin()) {
            is MediaResult.Failure -> { status = result.error.message(); return@LaunchedEffect }
            is MediaResult.Ok -> result.value
        }
        link = pin
        status = "Venter på godkjenning i Plex"
        while (true) {
            delay(2_000)
            when (val result = plex.checkPin(pin)) {
                is MediaResult.Ok -> {
                    owner = result.value
                    homeUsers = plex.homeUsers(result.value)
                    status = t("Choose a Plex user")
                    break
                }
                is MediaResult.Failure -> if (result.error != MediaError.PENDING) {
                    link = null
                    status = result.error.message()
                    break
                }
            }
        }
    }
    fun useUser(user: PlexUser) {
        if (busy) return
        scope.launch {
            busy = true
            selectedUser = user
            status = "Henter servere …"
            when (val result = plex.servers(user)) {
                is MediaResult.Failure -> status = result.error.message()
                is MediaResult.Ok -> {
                    available = result.value
                    status = if (available.isEmpty()) "Ingen Plex-servere tilgjengelige for denne brukeren." else "Velg server"
                }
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
                is MediaResult.Ok -> {
                    protectedUser = null
                    profilePin = ""
                    useUser(result.value)
                }
            }
        }
    }
    when {
        selectedUser != null -> {
            Text("Bruker · ${selectedUser?.name}")
            available.forEach { server ->
                Pill(server.name) {
                    val user = selectedUser ?: return@Pill
                    if (!busy) scope.launch {
                        busy = true
                        status = "Kobler til ${server.name} …"
                        when (val result = plex.connect(user, server, allowLanHttp = false)) {
                            is MediaResult.Failure -> status = result.error.message()
                            is MediaResult.Ok -> if (servers.add(result.value)) close()
                                else { status = "Kunne ikke lagre Plex-tilkoblingen." }
                        }
                        busy = false
                    }
                }
            }
            Pill(t("Choose another user")) { if (!busy) { selectedUser = null; available = emptyList(); status = t("Choose a Plex user") } }
        }
        owner != null -> {
            val account = owner ?: return
            Pill(account.name, modifier = Modifier.focusRequester(focus)) { useUser(account) }
            homeUsers.filterNot { it.id == account.id }.forEach { member ->
                Pill(member.name) {
                    if (member.protected) { protectedUser = member; profilePin = "" }
                    else switch(account, member, "")
                }
            }
            protectedUser?.let { member ->
                SettingsField("PIN for ${member.name}", profilePin, { profilePin = it.filter(Char::isDigit).take(4) }, secret = true)
                Pill(t("Use profile")) { switch(account, member, profilePin) }
            }
        }
        link != null -> {
            Text("Gå til plex.tv/link på mobilen og skriv inn koden.")
            Text(link?.code.orEmpty(), fontSize = 34.sp, fontWeight = FontWeight.Bold)
        }
        request >= 0 -> Pill(t("Request a new code")) { request++ }
    }
    Text(status, color = Color.LightGray)
}
