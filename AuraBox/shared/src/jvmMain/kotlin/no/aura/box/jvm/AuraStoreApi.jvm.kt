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

    private fun create(prefs: JvmPrefs) = AuraStore(prefs, AuraStoreNetwork::json, AuraStoreNetwork::relay,
        AuraStoreNetwork::relayStremio, AuraStoreNetwork::settings)

    actual fun select(prefs: JvmPrefs) { store = create(prefs) }

    @Composable
    actual fun Configure(ultraMax: AuraStoreBuiltInPlugin) = InstalledPluginTabs(store, ultraMax)
    actual val supported = true
    actual val pages get() = store.pages
    actual suspend fun pageDocument(endpoint: String) = AuraStoreNetwork.json(endpoint)
    actual fun installed(id: String) = store.plugins.any { it.id == id }
    actual val installedCount get() = store.plugins.size + if (store.demoInstalled) 1 else 0
    actual fun supports(titleKey: String) = store.supports(titleKey)
    actual suspend fun sources(titleKey: String, imdb: String?, season: Int?, episode: Int?) =
        store.sources(titleKey, imdb, season, episode)
    @Composable
    actual fun Content(modules: List<AuraStoreModule>, ultraMax: AuraStoreBuiltInPlugin, urlField: (@Composable (String, (String) -> Unit) -> Unit)?) =
        key(store) { AuraStoreContent(store, modules, urlField, ultraMax) }
}
