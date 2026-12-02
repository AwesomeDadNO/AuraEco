package no.aura.box.jvm

import androidx.compose.runtime.Composable
import no.aura.box.AuraStoreModule
import no.aura.box.AuraStoreBuiltInPlugin
import no.aura.box.AuraStoreSource

internal expect class AuraStoreApi(prefs: JvmPrefs) {
    val supported: Boolean
    val installedCount: Int
    val pages: List<no.aura.box.AuraPluginPage>
    suspend fun pageDocument(endpoint: String): String?
    fun select(prefs: JvmPrefs)
    fun installed(id: String): Boolean
    @Composable fun ProfileSwitches(ultraMax: no.aura.box.UltraMaxPluginState?)
    @Composable fun Configure(ultraMax: AuraStoreBuiltInPlugin)
    fun supports(titleKey: String): Boolean
    suspend fun sources(titleKey: String, imdb: String?, season: Int?, episode: Int?): List<AuraStoreSource>
    @Composable fun Content(modules: List<AuraStoreModule>, ultraMax: AuraStoreBuiltInPlugin, urlField: (@Composable (String, (String) -> Unit) -> Unit)?)
}
