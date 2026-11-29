package no.aura.box.jvm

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
) {
    var tab by remember { mutableIntStateOf(0) }
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val installed = store.plugins.size + (if (store.demoInstalled) 1 else 0) + (if (ultraMax?.enabled == true) 1 else 0)
            listOf(t("Discover"), "${t("Installed")} ($installed)", "+ ${t("Add plugin")}").forEachIndexed { index, label ->
                FilterButton(label, selected = tab == index, selectedColor = Orange) { tab = index }
            }
        }
        when (tab) {
            0 -> {
                StoreHeading(t("Aura modules"))
                StoreGrid(modules.size) { index, modifier -> StoreModuleCard(modules[index], modifier) }
                StoreHeading(t("Official & community plugins"))
                StoreGrid(if (ultraMax != null) 3 else 2) { index, modifier ->
                    when (index) {
                        0 -> StoreDemoCard(store, modifier)
                        1 -> if (ultraMax != null) Box(modifier) { ultraMax.content() }
                            else AddCustomPlugin(modifier) { tab = 2 }
                        else -> AddCustomPlugin(modifier) { tab = 2 }
                    }
                }
            }
            1 -> {
                if (store.demoInstalled) StoreDemoCard(store)
                store.plugins.forEach { plugin ->
                    key(plugin.id, plugin.origin) {
                        var error by remember { mutableStateOf(false) }
                        var open by remember { mutableStateOf(false) }
                        val reachable = !plugin.local || store.localPlugins && AuraStoreDeveloper.available
                        val subtitle = listOfNotNull(plugin.publisher, plugin.origin, if (plugin.local) t("Local plugin") else null)
                        StoreCard(plugin.name, subtitle.joinToString(" · ")) {
                            Text(plugin.description, color = Color.LightGray)
                            if (!reachable) Text(t("Developer only: plugins on this computer or the home network, also over http."), color = Color.LightGray, fontSize = 13.sp)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (plugin.settingsPath != null && reachable) {
                                    FilterButton(t("Plugin settings"), selected = open, selectedColor = Orange) { open = !open }
                                }
                                Pill(t("Remove")) { error = !store.remove(plugin) }
                            }
                            if (error) Text(t("Could not save plugin changes."))
                            if (open && reachable) PluginSettingsContent(store, plugin)
                        }
                    }
                }
                if (ultraMax?.enabled == true) ultraMax.content()
                if (!store.available && ultraMax?.enabled != true) Text(t("No plugins installed."))
            }
            2 -> ImportStorePlugin(store, urlField) { tab = 1 }
        }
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
        Pill(t(if (store.demoInstalled) "Remove" else "Install"), primary = !store.demoInstalled) {
            error = !store.setDemo(!store.demoInstalled)
        }
    }) {
        Text(t("Adds Big Buck Bunny as a playback source."), color = Color.White, fontSize = 14.sp)
        Text(StoreDemo.attribution, color = Color.LightGray, fontSize = 12.sp)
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
