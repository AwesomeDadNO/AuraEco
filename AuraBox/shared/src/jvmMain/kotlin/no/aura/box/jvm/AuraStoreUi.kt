package no.aura.box.jvm

import no.aura.box.AuraIptvManifest
import no.aura.box.AuraHomeId
import no.aura.box.AuraHomeManifest
import no.aura.box.AuraHomeUrl
import no.aura.box.AuraIptvUrl

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.border
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.LiveTv
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.SportsSoccer
import androidx.compose.material.icons.outlined.Tv
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.background
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import no.aura.box.AuraStoreModule
import no.aura.box.AuraStoreBuiltInPlugin
import no.aura.box.AuraStoreDeveloper
import no.aura.box.t
import no.aura.box.ui.FilterButton
import no.aura.box.ui.Pill
import no.aura.box.ui.Night
import no.aura.box.ui.Orange
import no.aura.box.ui.SurfaceColor

@Composable
internal fun AuraStoreContent(
    store: AuraStore,
    modules: List<AuraStoreModule>,
    urlField: (@Composable (String, (String) -> Unit) -> Unit)?,
    ultraMax: AuraStoreBuiltInPlugin? = null,
    tab: Int,
    onTabSelected: (Int) -> Unit,
) {
    var officialList by remember { mutableStateOf(OFFICIAL_PLUGINS) }
    var communityList by remember { mutableStateOf(COMMUNITY_PLUGINS) }

    LaunchedEffect(Unit) {
        val remoteOfficial = store.fetchCatalog("https://awesomedadno.github.io/AuraStore/catalog.json", "Offisiell")
        if (!remoteOfficial.isNullOrEmpty()) {
            officialList = (OFFICIAL_PLUGINS + remoteOfficial).distinctBy { it.id }
        }
        val remoteCommunity = store.fetchCatalog("https://awesomedadno.github.io/AuraStore/community-catalog.json", "Community")
        if (!remoteCommunity.isNullOrEmpty()) {
            communityList = (COMMUNITY_PLUGINS + remoteCommunity).distinctBy { it.id }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val installed = store.count
            listOf(t("Discover"), "${t("Installed")} ($installed)", "+ ${t("Add plugin")}").forEachIndexed { index, label ->
                FilterButton(label, selected = tab == index, selectedColor = Orange) { onTabSelected(index) }
            }
        }
        when (tab) {
            0 -> {
                StoreHeading(t("Aura modules"))
                StoreGrid(modules.size) { index, modifier -> StoreModuleCard(modules[index], modifier) }

                StoreHeading(t("Official plugins"))
                val displayOfficial = officialList.filterNot { it.id == StoreDemo.id || it.id == "org.peach.open-films" }
                val officialTotal = displayOfficial.size + 1 + (if (ultraMax != null) 1 else 0)
                StoreGrid(officialTotal) { index, modifier ->
                    when {
                        index < displayOfficial.size -> CatalogPluginCard(store, displayOfficial[index], modifier)
                        index == displayOfficial.size -> StoreDemoCard(store, modifier)
                        else -> Box(modifier) { ultraMax?.content() }
                    }
                }

                StoreHeading(t("Community plugins"))
                val communityTotal = communityList.size + 1
                StoreGrid(communityTotal) { index, modifier ->
                    if (index < communityList.size) {
                        CatalogPluginCard(store, communityList[index], modifier)
                    } else {
                        AddCustomPlugin(modifier) { onTabSelected(2) }
                    }
                }
            }
            1 -> {
                if (store.demoInstalled) StoreDemoCard(store)
                store.plugins.forEach { plugin ->
                    key(plugin.id, plugin.origin) {
                        var error by remember { mutableStateOf(false) }
                        val reachable = !plugin.local || store.localPlugins && AuraStoreDeveloper.available
                        val subtitle = listOfNotNull(plugin.publisher, plugin.origin, if (plugin.local) t("Local plugin") else null)
                        StoreCard(t(plugin.name), subtitle.joinToString(" · "),
                            action = { PluginSwitch(store.isEnabled(plugin)) { error = !store.setEnabled(plugin, it) } }) {
                            Text(t(plugin.description), color = if (store.isEnabled(plugin)) Color.LightGray else Color.Gray)
                            if (!reachable) Text(t("Developer only: plugins on this computer or the home network, also over http."), color = Color.LightGray, fontSize = 13.sp)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                SharePluginButton(plugin.name, plugin.manifestUrl.toString(), plugin.document)
                                Pill(t("Remove")) { error = !store.remove(plugin) }
                            }
                            if (error) Text(t("Could not save plugin changes."))
                        }
                    }
                }
                val ultraInstalled = ultraMax != null &&
                    (ultraMax.enabled || LocalPluginSharing.current?.shareUltraMax != null)
                if (ultraInstalled && ultraMax != null) UltraMaxStoreListing(ultraMax)
                if (!store.available && !ultraInstalled) Text(t("No plugins installed."))
            }
            2 -> ImportStorePlugin(store, urlField) { onTabSelected(1) }
        }
    }
}

/** On/off for an installed plugin: off keeps it installed, but AuraBox does not ask it for anything. */
@Composable
private fun PluginSwitch(enabled: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.toggleable(enabled, role = Role.Switch, onValueChange = change),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(t(if (enabled) "On" else "Off"), color = Color.LightGray, fontSize = 13.sp)
        Switch(enabled, onCheckedChange = null, colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = Orange))
    }
}

@Composable
private fun AddCustomPlugin(modifier: Modifier, action: () -> Unit) {
    StoreCard(t("Add custom plugin"), t("AuraStore JSON or Stremio manifest"), modifier,
        action = { Pill(t("Configure"), onClick = action) })
}

@Composable
private fun StoreHeading(title: String) {
    Text(title, Modifier.padding(top = 7.dp), color = Color.LightGray,
        fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
}

@Composable
private fun StoreGrid(size: Int, cell: @Composable (Int, Modifier) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = if (maxWidth >= 630.dp) 2 else 1
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            (0 until size).chunked(columns).forEach { indices ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    indices.forEach { cell(it, Modifier.weight(1f)) }
                    if (indices.size < columns) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun StoreModuleCard(module: AuraStoreModule, modifier: Modifier) {
    val icon = when (module.name) {
        "AuraAmp" -> Icons.Outlined.MusicNote
        "AuraSports" -> Icons.Outlined.SportsSoccer
        "AuraHome" -> Icons.Outlined.Home
        "AuraLive" -> Icons.Outlined.LiveTv
        else -> Icons.Outlined.Tv
    }
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(14.dp)
    Row(modifier.heightIn(min = 77.dp).clip(shape).background(SurfaceColor)
        .border(2.dp, if (focused) Orange else Color.Transparent, shape)
        .onFocusChanged { focused = it.isFocused }
        .toggleable(module.enabled, role = Role.Switch, onValueChange = module.toggle)
        .padding(horizontal = 13.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(40.dp).background(Night, RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = Color.LightGray, modifier = Modifier.size(21.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(t(module.name), fontSize = 17.sp, fontWeight = FontWeight.Bold, color = Color.White)
            val detail = listOfNotNull(module.description, module.requirement).joinToString(" · ") { t(it) }
            Text(detail, fontSize = 13.sp, color = Color.LightGray)
        }
        Switch(module.enabled, onCheckedChange = null, colors = SwitchDefaults.colors(
            checkedThumbColor = Color.White, checkedTrackColor = Orange))
    }
}

@Composable
private fun StoreDemoCard(store: AuraStore, modifier: Modifier = Modifier) {
    var error by remember { mutableStateOf(false) }
    StoreCard(StoreDemo.name, t("Official · Aura") + " · peach.blender.org", modifier, action = {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            if (store.demoInstalled) PluginSwitch(store.demoEnabled) { error = !store.setDemoEnabled(it) }
            Pill(t(if (store.demoInstalled) "Remove" else "Install"), primary = !store.demoInstalled) {
                error = !store.setDemo(!store.demoInstalled)
            }
        }
    }) {
        Text(t("Adds Big Buck Bunny as a playback source."), color = Color.White, fontSize = 14.sp)
        Text(StoreDemo.attribution, color = Color.LightGray, fontSize = 12.sp)
        if (store.demoInstalled) SharePluginButton(StoreDemo.name)
        if (error) Text(t("Could not save plugin changes."))
    }
}

@Composable
private fun ImportStorePlugin(
    store: AuraStore,
    urlField: (@Composable (String, (String) -> Unit) -> Unit)?,
    installed: () -> Unit,
) {
    var url by remember { mutableStateOf("") }
    var json by remember { mutableStateOf("") }
    var paste by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var candidate by remember { mutableStateOf<StorePlugin?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    val plugin = candidate
    if (plugin != null) {
        StoreCard(plugin.name, "${t("Self-reported publisher")}: ${plugin.publisher}" + if (plugin.local) " · ${t("Local plugin")}" else "") {
            Text(plugin.description, color = Color.White)
            Text("${t("Plugin service")}: ${plugin.origin}", color = Color.LightGray)
            if (plugin.usesStremio) Text(t("Media URLs are supplied by this plugin and can use public HTTPS domains."), color = Color.LightGray)
            else Text("${t("Media domains")}: ${plugin.mediaOrigins.joinToString()}", color = Color.LightGray)
            Text("${t("Title identifiers shared")}: ${plugin.namespaces.joinToString { it.uppercase() }}", color = Color.LightGray)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill(t("Install"), primary = true) {
                    if (store.install(plugin)) installed() else message = t("Could not save plugin changes.")
                }
                Pill(t("Cancel")) { candidate = null; message = null }
            }
        }
    } else {
        if (AuraStoreDeveloper.available) {
            var failed by remember { mutableStateOf(false) }
            Row(Modifier.widthIn(max = 620.dp).fillMaxWidth()
                .toggleable(store.localPlugins, role = Role.Switch) { failed = !store.setLocal(it) },
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(t("Allow local plugins"), color = Color.White, fontSize = 15.sp)
                    Text(t("Developer only: plugins on this computer or the home network, also over http."), color = Color.LightGray, fontSize = 12.sp)
                }
                Switch(store.localPlugins, onCheckedChange = null, colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = Orange))
            }
            if (failed) Text(t("Could not save plugin changes."))
        }
        Text(t(if (store.localPlugins && AuraStoreDeveloper.available) "Enter a link to the plugin manifest. Local plugins are allowed."
            else "Enter a public HTTPS link to the plugin manifest."), color = Color.LightGray)
        if (urlField != null) urlField(url) { url = it.take(MAX_STORE_URL) }
        else OutlinedTextField(
            url, { url = it.take(MAX_STORE_URL) }, Modifier.widthIn(max = 580.dp).fillMaxWidth(),
            label = { Text(t("Manifest URL")) }, singleLine = true,
        )
        FilterButton(t("Paste JSON"), selected = paste) { if (!loading) paste = !paste }
        if (paste) OutlinedTextField(
            json, { json = it.take(MAX_MANIFEST) }, Modifier.widthIn(max = 580.dp).fillMaxWidth(),
            label = { Text(t("Manifest JSON")) }, minLines = 3, maxLines = 5,
        )
        Pill(t(if (loading) "Loading …" else "Review plugin"), primary = !loading) {
            if (!loading) {
                val manifestUrl = url.trim()
                val document = json.takeIf { paste }
                loading = true
                message = null
                scope.launch {
                    candidate = store.preview(manifestUrl, document)
                    if (candidate == null) message = t("Could not load a valid AuraStore manifest.")
                    loading = false
                }
            }
        }
    }
    message?.let { Text(it, color = Color.LightGray) }
}

@Composable
private fun StoreCard(
    title: String, subtitle: String, modifier: Modifier = Modifier,
    action: (@Composable () -> Unit)? = null, content: @Composable () -> Unit = {},
) {
    Column(
        modifier.fillMaxWidth().background(SurfaceColor, RoundedCornerShape(14.dp)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Color.White)
                Text(subtitle, fontSize = 13.sp, color = Color.LightGray)
            }
            action?.invoke()
        }
        content()
    }
}

@Composable
private fun CatalogPluginCard(
    store: AuraStore,
    item: CatalogPluginItem,
    modifier: Modifier = Modifier,
) {
    val installed = store.plugins.firstOrNull { it.id == item.id }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    StoreCard(
        title = t(item.name),
        subtitle = "${t(item.badge)} · ${item.publisher}",
        modifier = modifier,
        action = {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (installed != null) {
                    PluginSwitch(store.isEnabled(installed)) { if (!store.setEnabled(installed, it)) error = t("Could not save plugin changes.") }
                    Pill(t("Remove")) {
                        store.remove(installed)
                    }
                } else {
                    Pill(if (loading) t("Loading …") else t("Install"), primary = !loading) {
                        if (!loading) {
                            loading = true
                            error = null
                            scope.launch {
                                val candidate = store.preview(item.manifestUrl)
                                    ?: item.bundledManifest?.let { store.preview(item.manifestUrl, it) }
                                if (candidate != null) {
                                    val ok = store.install(candidate)
                                    if (!ok) error = t("Could not save plugin changes.")
                                } else {
                                    error = t("Could not load a valid AuraStore manifest.")
                                }
                                loading = false
                            }
                        }
                    }
                }
            }
        }
    ) {
        Text(t(item.description), color = Color.LightGray)
        if (error != null) {
            Text(error!!, color = Orange, fontSize = 12.sp)
        }
    }
}

private const val BUNDLED_AURASTREAMS_MANIFEST = """{
  "id": "no.aura.streams",
  "name": "AuraStreams",
  "version": "1.0.0",
  "description": "Modulær flerkildeløser for film og serier med Debrid-akselerasjon, 7s timeout og TV-fargetilpasning.",
  "publisher": "AuraSystems",
  "resources": ["stream"],
  "types": ["movie", "series"],
  "idPrefixes": ["tt"],
  "catalogs": [],
  "behaviorHints": {
    "configurable": true,
    "configurationRequired": false
  },
  "aura": {
    "settings": {
      "path": "/aura/settings"
    }
  }
}"""

private const val BUNDLED_NORDIC_SUBS_MANIFEST = """{
  "schemaVersion": 1,
  "id": "org.community.subtitles.nordic",
  "name": "Nordic Subtitles",
  "version": "1.0.0",
  "description": "Automatiske undertekster på norsk, svensk og dansk fra åpne kilder.",
  "publisher": "Aura Community",
  "capabilities": {
    "streams": {
      "path": "/v1/subtitles",
      "mediaTypes": ["movie", "episode"],
      "idNamespaces": ["tmdb", "imdb"],
      "mediaOrigins": ["https://subtitles.community.example"]
    }
  }
}"""

private const val BUNDLED_TRAILERS_MANIFEST = """{
  "schemaVersion": 1,
  "id": "org.community.trailers",
  "name": "Cinema Trailers 4K",
  "version": "1.0.0",
  "description": "Offisielle kinotrailere i 4K UHD for filmer og serier i katalogen.",
  "publisher": "Community Trailers",
  "capabilities": {
    "streams": {
      "path": "/v1/trailers",
      "mediaTypes": ["movie", "episode"],
      "idNamespaces": ["tmdb", "imdb"],
      "mediaOrigins": ["https://trailers.community.example"]
    }
  }
}"""

private val OFFICIAL_PLUGINS = listOf(
    CatalogPluginItem(
        id = "no.aura.streams",
        name = "AuraStreams",
        publisher = "AuraSystems",
        description = "Modulær flerkildeløser for film og serier med Debrid-akselerasjon, 7s timeout og TV-fargetilpasning.",
        manifestUrl = "https://awesomedadno.github.io/AuraStore/plugins/AuraStreams-v1/manifest.json",
        badge = "Offisiell",
        bundledManifest = BUNDLED_AURASTREAMS_MANIFEST,
    ),
    CatalogPluginItem(
        id = "no.aura.iptv",
        name = "AuraLive / IPTV",
        publisher = "AuraSystems",
        description = "BYO-spilleliste for direktesendt TV (M3U/M3U8, Xtream Codes, HDHomeRun) med EPG-programguide, kanallogoer og kategorier.",
        manifestUrl = AuraIptvUrl,
        badge = "Offisiell",
        bundledManifest = AuraIptvManifest,
    ),
    CatalogPluginItem(
        id = AuraHomeId,
        name = "AuraHome",
        publisher = "AuraSystems",
        description = "Smart home from AuraCore: rooms, lights, scenes and the doorbell. Requires AuraCore.",
        manifestUrl = AuraHomeUrl,
        badge = "Offisiell",
        bundledManifest = AuraHomeManifest,
    ),
)

private val COMMUNITY_PLUGINS = listOf(
    CatalogPluginItem(
        id = "org.community.subtitles.nordic",
        name = "Nordic Subtitles",
        publisher = "Aura Community",
        description = "Automatiske undertekster på norsk, svensk og dansk fra åpne kilder.",
        manifestUrl = "https://awesomedadno.github.io/AuraStore/plugins/Community/subtitles-nordic.json",
        badge = "Community",
        bundledManifest = BUNDLED_NORDIC_SUBS_MANIFEST,
    ),
    CatalogPluginItem(
        id = "org.community.trailers",
        name = "Cinema Trailers 4K",
        publisher = "Community Trailers",
        description = "Offisielle kinotrailere i 4K UHD for filmer og serier i katalogen.",
        manifestUrl = "https://awesomedadno.github.io/AuraStore/plugins/Community/trailers-4k.json",
        badge = "Community",
        bundledManifest = BUNDLED_TRAILERS_MANIFEST,
    )
)

@Composable
internal fun InstalledPluginTabs(store: AuraStore, ultraMax: AuraStoreBuiltInPlugin) {
    val names = buildMap {
        put("ultra", "UltraMax")
        if (store.demoInstalled) put("demo", StoreDemo.name)
        store.plugins.forEach { put(it.id + "|" + it.origin, it.name) }
    }
    PluginTabs(names) { selected ->
        when (selected) {
            "ultra" -> {
                ultraMax.content()
                SharePluginButton("UltraMax", ultraMax = true)
            }
            "demo" -> SharePluginButton(StoreDemo.name)
            else -> {
                val plugin = store.plugins.firstOrNull { it.id + "|" + it.origin == selected } ?: return@PluginTabs
                SharePluginButton(plugin.name, plugin.manifestUrl.toString(), plugin.document)
                when {
                    plugin.local && !store.localPlugins -> Text(t("Enable local plugins on this device first."))
                    plugin.id == AuraHomeId -> {
                        val settings = AuraHomeProfileSettings(store.prefs)
                        PluginSettingsContent(plugin.id, plugin.origin, { settings.load() }, { settings.save(it) })
                    }
                    plugin.id in setOf("no.aura.streams", "no.aura.iptv") || plugin.settingsPath != null ->
                        PluginSettingsContent(plugin.id, plugin.origin, { store.loadSettings(plugin) }, { store.saveSettings(plugin, it) })
                    else -> Text(t("No configurable options."), color = Color.LightGray)
                }
            }
        }
    }
}
