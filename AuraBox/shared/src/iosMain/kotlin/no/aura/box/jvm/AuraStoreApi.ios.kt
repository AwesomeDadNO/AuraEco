package no.aura.box.jvm

import androidx.compose.runtime.Composable
import no.aura.box.AuraStoreModule
import no.aura.box.AuraStoreBuiltInPlugin
import no.aura.cortex.AuraGuard
import no.aura.box.AuraStoreSource

internal actual class AuraStoreApi actual constructor(prefs: JvmPrefs, vault: AuraGuard.SecureStorage) {
    actual val supported = false
    actual val installedCount = 0
    actual fun supports(titleKey: String) = false
    actual suspend fun sources(titleKey: String, imdb: String?, season: Int?, episode: Int?): List<AuraStoreSource> = emptyList()
    @Composable
    actual fun Content(modules: List<AuraStoreModule>, ultraMax: AuraStoreBuiltInPlugin, urlField: (@Composable (String, (String) -> Unit) -> Unit)?) {}
}
