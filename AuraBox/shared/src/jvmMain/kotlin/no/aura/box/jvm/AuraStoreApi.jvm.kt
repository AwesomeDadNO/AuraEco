package no.aura.box.jvm

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.key
import no.aura.box.AuraStoreModule
import no.aura.box.AuraStoreBuiltInPlugin

internal actual class AuraStoreApi actual constructor(prefs: JvmPrefs) {
    private var store by mutableStateOf(create(prefs))
    private var selectedTab by mutableStateOf(0)

    private fun create(prefs: JvmPrefs) = AuraStore(prefs, AuraStoreNetwork::json, AuraStoreNetwork::relay,
        AuraStoreNetwork::relayStremio, AuraStoreNetwork::settings)

    actual fun select(prefs: JvmPrefs) { store = create(prefs) }

    @Composable
    actual fun ProfileSwitches(ultraMax: no.aura.box.UltraMaxPluginState?) {
        if (store.count == 0 && ultraMax == null) return
        PluginSwitchList {
            if (ultraMax != null) ProfilePluginSwitch("UltraMax", ultraMax.enabled, ultraMax::setEnabled)
            if (store.demoInstalled) ProfilePluginSwitch(StoreDemo.name, store.demoEnabled, store::setDemoEnabled)
            store.plugins.forEach { plugin ->
                key(plugin.id, plugin.origin) {
                    ProfilePluginSwitch(plugin.name, store.isEnabled(plugin)) { store.setEnabled(plugin, it) }
                }
            }
        }
    }

    @Composable
    actual fun Configure(ultraMax: AuraStoreBuiltInPlugin) = InstalledPluginTabs(store, ultraMax)
    actual val supported = true
    actual val pages get() = store.pages
    actual suspend fun pageDocument(endpoint: String) = AuraStoreNetwork.json(endpoint)
    actual fun installed(id: String) = store.active(id)
    actual val installedCount get() = store.count
    actual fun supports(titleKey: String) = store.supports(titleKey)
    actual suspend fun sources(titleKey: String, imdb: String?, season: Int?, episode: Int?) =
        store.sources(titleKey, imdb, season, episode)
    // A store refresh must not dispose a finger press between down and up.
    @Composable
    actual fun Content(modules: List<AuraStoreModule>, ultraMax: AuraStoreBuiltInPlugin, urlField: (@Composable (String, (String) -> Unit) -> Unit)?) =
        AuraStoreContent(store, modules, urlField, ultraMax, selectedTab) { selectedTab = it }
}
