package no.aura.box.ipad

import androidx.compose.runtime.Composable
import no.aura.box.jvm.JvmEnv
import no.aura.box.jvm.JvmPrefs
import no.aura.box.jvm.VaultMediaAccountStore
import no.aura.box.jvm.VaultSimklTokens
import no.aura.box.jvm.VaultUltraCodeStore
import no.aura.box.jvm.VideoSession
import no.aura.compat.Executor
import no.aura.compat.synchronized
import no.aura.connect.model.Platform
import no.aura.connect.storage.SecureStorage
import platform.Foundation.NSUserDefaults
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

/**
 * iPad: secrets in the Keychain, settings in NSUserDefaults, and VLCKit for video.
 * The shared AuraBox integrations run on top (JvmExtensions).
 */
class IosEnv(private val bridge: NativeBridge) : JvmEnv {
    override val deviceName = "AuraBox iPad"
    override val deviceType = Platform.IOS
    private val vaults = HashMap<String, SecureStorage>()

    override fun vault(namespace: String): SecureStorage = synchronized(this) {
        vaults.getOrPut(namespace) { KeychainStorage(bridge, "no.aura.box.$namespace") }
    }

    override fun prefs(namespace: String): JvmPrefs = object : JvmPrefs {
        private val defaults = NSUserDefaults.standardUserDefaults
        override fun getString(key: String): String? = defaults.stringForKey("$namespace.$key")
        override fun putString(key: String, value: String?): Boolean {
            if (value == null) defaults.removeObjectForKey("$namespace.$key") else defaults.setObject(value, "$namespace.$key")
            return true
        }
    }

    override val ultraCodeStore = VaultUltraCodeStore(vault("aura_v2_ultramax"))
    override val simklTokens = VaultSimklTokens(vault("aura_v2_simkl_tokens"))
    override val mediaAccounts = VaultMediaAccountStore(vault("aura_v2_media_servers"))
    override val callbackExecutor = Executor { block -> dispatch_async(dispatch_get_main_queue()) { block() } }

    @Composable
    override fun VideoPlayer(session: VideoSession, expanded: Boolean, onExpand: (Boolean) -> Unit, onClose: () -> Unit) =
        IpadVideoView(bridge, session, expanded, onExpand, onClose)
}

/** AuraGuard storage in the Keychain, one service per area. */
internal class KeychainStorage(private val bridge: NativeBridge, private val service: String) : SecureStorage {
    override fun get(key: String): String? = bridge.keychainGet(service, key)
    override fun put(key: String, value: String) { check(bridge.keychainSet(service, key, value)) { "Keychain write failed" } }
    override fun remove(key: String) = bridge.keychainRemove(service, key)
    override fun keys(): Set<String> = emptySet()
}
