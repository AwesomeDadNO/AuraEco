package no.aura.box.jvm

import androidx.compose.runtime.Composable
import no.aura.box.AuraStoreModule
import no.aura.box.AuraStoreBuiltInPlugin
import no.aura.cortex.AuraGuard

internal actual class AuraStoreApi actual constructor(prefs: JvmPrefs, vault: AuraGuard.SecureStorage) {
    private val store = AuraStore(object : JvmPrefs by prefs {
        override fun getString(key: String): String? {
            if (key != "plugins") return prefs.getString(key)
            return vault.get(key) ?: prefs.getString(key)?.also { legacy ->
                if (putString(key, legacy)) prefs.putString(key, null)
            }
        }

        override fun putString(key: String, value: String?): Boolean {
            if (key != "plugins") return prefs.putString(key, value)
            return runCatching {
                if (value == null) vault.remove(key) else vault.put(key, value)
                vault.get(key) == value
            }.getOrDefault(false)
        }
    }, AuraStoreNetwork::json, AuraStoreNetwork::relay, AuraStoreNetwork::relayStremio, AuraStoreNetwork::settings)
    actual val supported = true
    actual val installedCount get() = store.plugins.size + if (store.demoInstalled) 1 else 0
    actual fun supports(titleKey: String) = store.supports(titleKey)
    actual suspend fun sources(titleKey: String, imdb: String?, season: Int?, episode: Int?) =
        store.sources(titleKey, imdb, season, episode)
    @Composable
    actual fun Content(modules: List<AuraStoreModule>, ultraMax: AuraStoreBuiltInPlugin, urlField: (@Composable (String, (String) -> Unit) -> Unit)?) =
        AuraStoreContent(store, modules, urlField, ultraMax)
}
