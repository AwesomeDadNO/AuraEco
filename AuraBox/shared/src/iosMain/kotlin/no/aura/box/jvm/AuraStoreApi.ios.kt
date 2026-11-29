package no.aura.box.jvm

import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.material3.Text
import no.aura.box.t
import no.aura.os.v2.tmdb.Json
import no.aura.os.v2.tmdb.obj
import no.aura.box.AuraStoreModule
import no.aura.box.AuraStoreBuiltInPlugin
import no.aura.box.AuraStoreSource

internal actual class AuraStoreApi actual constructor(prefs: JvmPrefs) {
    actual val supported = false
    private var activePrefs by mutableStateOf(prefs)
    private var plugins by mutableStateOf(runCatching { names(prefs) }.getOrDefault(emptyMap()))

    private fun names(prefs: JvmPrefs) = (Json.parse(prefs.getString("plugins")) as? List<*>).orEmpty()
        .mapNotNull { item ->
            val row = item.obj() ?: return@mapNotNull null
            val doc = Json.parse(row["manifest"] as? String).obj() ?: return@mapNotNull null
            val id = doc["id"] as? String ?: return@mapNotNull null
            val title = doc["name"] as? String ?: return@mapNotNull null
            id to title
        }.toMap()

    actual fun installed(id: String) = id in plugins
    actual val installedCount get() = plugins.size
    actual fun select(prefs: JvmPrefs) {
        activePrefs = prefs
        plugins = runCatching { names(prefs) }.getOrDefault(emptyMap())
    }

    @Composable
    actual fun Configure(ultraMax: AuraStoreBuiltInPlugin) {
        val tabs = mapOf("ultra" to "UltraMax") + plugins
        PluginTabs(tabs) { id ->
            when (id) {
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
    actual fun supports(titleKey: String) = false
    actual suspend fun sources(titleKey: String, imdb: String?, season: Int?, episode: Int?): List<AuraStoreSource> = emptyList()
    @Composable
    actual fun Content(modules: List<AuraStoreModule>, ultraMax: AuraStoreBuiltInPlugin, urlField: (@Composable (String, (String) -> Unit) -> Unit)?) {}
}
