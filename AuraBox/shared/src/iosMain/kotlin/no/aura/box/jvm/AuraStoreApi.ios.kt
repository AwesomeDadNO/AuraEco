package no.aura.box.jvm

import androidx.compose.material3.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.ktor.http.Url
import no.aura.box.*
import no.aura.os.v2.mediaserver.JsonOut
import no.aura.box.t
import no.aura.os.v2.tmdb.Json
import no.aura.os.v2.tmdb.obj
import no.aura.box.AuraStoreModule
import no.aura.box.AuraStoreBuiltInPlugin
import no.aura.box.AuraStoreSource

internal actual class AuraStoreApi actual constructor(prefs: JvmPrefs) {
    actual val supported = true
    private var activePrefs by mutableStateOf(prefs)
    private var plugins by mutableStateOf(installedPlugins(prefs))
    private var disabled by mutableStateOf(disabledPlugins(prefs))
    private var demo by mutableStateOf(prefs.getBoolean("open-films", false))

    private fun disabledPlugins(prefs: JvmPrefs) =
        (Json.parse(prefs.getString(DisabledPluginsKey)) as? List<*>).orEmpty().filterIsInstance<String>().toSet()

    private fun keyOf(item: Installed): String {
        val address = Url(item.url)
        val origin = "https://" + address.host + if (address.port == 443) "" else ":${address.port}"
        return item.id + "|" + origin
    }

    private fun setEnabled(key: String, enabled: Boolean): Boolean {
        val next = if (enabled) disabled - key else disabled + key
        if (!activePrefs.putString(DisabledPluginsKey, JsonOut.write(next.toList()))) return false
        disabled = next
        return true
    }

    private data class Installed(val url: String, val manifest: String, val id: String, val title: String, val pages: List<AuraPluginPage>)

    private fun manifestUrl(raw: String): Url? {
        val text = raw.trim().let { if (it.startsWith("stremio://", true)) "https://" + it.drop(10) else it }
        if (text.length > 8192 || !text.startsWith("https://", ignoreCase = true) || text.any { it.isWhitespace() || it == '\\' }) return null
        return runCatching { Url(text) }.getOrNull()?.takeIf {
            it.host.matches(Regex("[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,}")) &&
                !it.host.endsWith(".localhost", true) && !it.host.endsWith(".local", true) &&
                it.user == null && it.password == null && it.fragment.isEmpty()
        }
    }

    private fun candidate(rawUrl: String, manifest: String): Installed? {
        val url = manifestUrl(rawUrl) ?: return null
        val root = pluginJson(manifest) ?: return null
        val id = pluginText(root["id"], 120)?.takeIf { it.matches(Regex("[A-Za-z0-9][A-Za-z0-9._-]*")) } ?: return null
        if (id == AuraIptvId && url.toString() != AuraIptvUrl) return null
        val name = pluginText(root["name"], 80) ?: return null
        if ("schemaVersion" in root && root["schemaVersion"] != 1.0) return null
        if (pluginText(root["version"], 50)?.matches(Regex("[0-9]+\\.[0-9]+\\.[0-9]+(?:[-+][A-Za-z0-9.+-]+)?")) != true) return null
        val origin = "https://" + url.host + if (url.port == 443) "" else ":${url.port}"
        val base = url.toString().substringBefore('?').substringBeforeLast('/')
        val pages = manifestPages(root, origin, id, base) ?: return null
        return Installed(url.toString(), manifest, id, name, pages)
    }

    private fun storedRows(prefs: JvmPrefs) = pluginRows(prefs)

    private fun installedPlugins(prefs: JvmPrefs) = storedRows(prefs).mapNotNull { item ->
            candidate(item["url"] as? String ?: return@mapNotNull null,
                      item["manifest"] as? String ?: return@mapNotNull null)
    }

    private fun save(items: List<Installed>): Boolean {
        val known = plugins.map { it.url }.toSet()
        val remaining = storedRows(activePrefs).filter { it["url"] !in known }
        val rows = remaining + items.map { mapOf("url" to it.url, "manifest" to it.manifest) }
        if (rows.size + (if (demo) 1 else 0) > MaxInstalledPlugins || !activePrefs.putString("plugins", JsonOut.write(rows))) return false
        plugins = items
        return true
    }

    actual val pages get() = plugins.filter { keyOf(it) !in disabled }.flatMap { it.pages }.distinctBy { it.key }.sortedBy { it.order }
    actual suspend fun pageDocument(endpoint: String) = publicPluginPage(endpoint)

    actual fun installed(id: String) = plugins.any { it.id == id && keyOf(it) !in disabled }
    actual val installedCount get() = plugins.size + if (demo) 1 else 0
    actual fun select(prefs: JvmPrefs) {
        activePrefs = prefs
        plugins = installedPlugins(prefs)
        disabled = disabledPlugins(prefs)
        demo = prefs.getBoolean("open-films", false)
    }

    @Composable
    actual fun ProfileSwitches(ultraMax: no.aura.box.UltraMaxPluginState?) {
        if (installedCount == 0 && ultraMax == null) return
        PluginSwitchList {
            if (ultraMax != null) ProfilePluginSwitch("UltraMax", ultraMax.enabled, ultraMax::setEnabled)
            if (demo) ProfilePluginSwitch("Open Films", "demo" !in disabled) { setEnabled("demo", it) }
            plugins.forEach { plugin ->
                val id = keyOf(plugin)
                key(id) { ProfilePluginSwitch(plugin.title, id !in disabled) { setEnabled(id, it) } }
            }
        }
    }

    @Composable
    actual fun Configure(ultraMax: AuraStoreBuiltInPlugin) {
        val tabs = buildMap {
            put("ultra", "UltraMax")
            if (demo) put("demo", "Open Films")
            plugins.forEach { put(keyOf(it), it.title) }
        }
        PluginTabs(tabs) { selected ->
            val item = plugins.firstOrNull { keyOf(it) == selected }
            if (item != null) SharePluginButton(item.title, item.url, item.manifest)
            when (val id = item?.id ?: selected) {
                "demo" -> SharePluginButton("Open Films")
                "ultra" -> ultraMax.content()
                "no.aura.streams" -> {
                    val settings = AuraStreamsProfileSettings(activePrefs)
                    PluginSettingsContent(id, "", { settings.load() }, settings::save)
                }
                "no.aura.iptv" -> {
                    val settings = AuraIptvProfileSettings(activePrefs)
                    PluginSettingsContent(id, "", { settings.load() }, { settings.save(it) to null })
                }
                else -> Text(t("Configure this plugin on another AuraBox device."))
            }
        }
    }
    actual fun supports(titleKey: String) = demo && "demo" !in disabled && titleKey == "tmdb:movie:10378"
    actual suspend fun sources(titleKey: String, imdb: String?, season: Int?, episode: Int?): List<AuraStoreSource> =
        if (supports(titleKey)) listOf(AuraStoreSource("Big Buck Bunny", "Open Films", 0, "https://media.w3.org/2010/05/bunny/movie.mp4"))
        else emptyList()
    @Composable
    actual fun Content(modules: List<AuraStoreModule>, ultraMax: AuraStoreBuiltInPlugin,
                       urlField: (@Composable (String, (String) -> Unit) -> Unit)?) {
        key(activePrefs) {
            var input by remember { mutableStateOf("") }
            var fetching by remember { mutableStateOf(false) }
            var request by remember { mutableIntStateOf(0) }
            var failure by remember { mutableStateOf(false) }
            var preview by remember { mutableStateOf<Installed?>(null) }
            LaunchedEffect(request) {
                if (request == 0) return@LaunchedEffect
                fetching = true
                failure = false
                val url = manifestUrl(input)?.toString()
                preview = url?.let { address ->
                    val answer = publicPluginPage(address)
                    answer?.let { candidate(address, it) }?.takeIf { it.pages.isNotEmpty() }
                }
                failure = preview == null
                fetching = false
            }
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                UltraMaxStoreListing(ultraMax)
                if (plugins.none { it.id == AuraIptvId }) {
                    Text("AuraLive / IPTV")
                    OutlinedButton({
                        failure = candidate(AuraIptvUrl, AuraIptvManifest)?.let { save(plugins + it) } != true
                    }) { Text(t("Install")) }
                }
                Text(t("Installed") + " (" + installedCount + ")")
                if (demo) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Open Films", Modifier.weight(1f))
                        Switch("demo" !in disabled, { enabled ->
                            val next = if (enabled) disabled - "demo" else disabled + "demo"
                            failure = !activePrefs.putString(DisabledPluginsKey, JsonOut.write(next.toList()))
                            if (!failure) disabled = next
                        })
                        SharePluginButton("Open Films")
                        OutlinedButton({
                            failure = !activePrefs.putBoolean("open-films", false)
                            if (!failure) demo = false
                        }) { Text(t("Remove")) }
                    }
                }
                plugins.forEach { item ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(item.title, Modifier.weight(1f))
                        val enabled = keyOf(item) !in disabled
                        Switch(enabled, { failure = !setEnabled(keyOf(item), it) })
                        SharePluginButton(item.title, item.url, item.manifest)
                        OutlinedButton({
                            failure = !save(plugins - item)
                            if (!failure) setEnabled(keyOf(item), true)
                        }) { Text(t("Remove")) }
                    }
                }
                OutlinedTextField(input, { input = it.take(8192) }, label = { Text(t("Manifest URL")) }, singleLine = true)
                OutlinedButton({ preview = null; request++ }, enabled = input.isNotBlank() && !fetching) {
                    Text(t("Preview"))
                }
                if (fetching) CircularProgressIndicator()
                if (failure) Text(t("Could not load or save the plugin."), color = MaterialTheme.colorScheme.error)
                preview?.let { item ->
                    Text(item.title)
                    OutlinedButton({
                        failure = !save(plugins.filterNot { it.id == item.id && it.url == item.url } + item)
                        if (!failure) preview = null
                    }) { Text(t("Install")) }
                }
            }
        }
    }
}
