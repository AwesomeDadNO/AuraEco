package no.aura.box.ipad

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.UIKitInteropProperties
import androidx.compose.ui.viewinterop.UIKitView
import no.aura.box.jvm.ScreensaverResources
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import no.aura.box.jvm.AudioBackend
import no.aura.box.jvm.JvmEnv
import no.aura.box.jvm.JvmPrefs
import no.aura.box.jvm.SpotifyRedirect
import no.aura.box.jvm.VaultMediaAccountStore
import no.aura.box.jvm.VaultSimklTokens
import no.aura.box.jvm.VaultUltraCodeStore
import no.aura.box.jvm.VideoSession
import no.aura.compat.Executor
import no.aura.compat.synchronized
import no.aura.cortex.AuraConnect
import no.aura.cortex.AuraGuard
import platform.Foundation.NSUserDefaults
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import kotlin.coroutines.resume

/**
 * iPad: secrets in the Keychain, small settings in NSUserDefaults, VLCKit for music and video, and
 * ASWebAuthenticationSession for Spotify. The same integrations as Android and desktop run on top (JvmExtensions).
 */
class IosEnv(private val bridge: NativeBridge) : JvmEnv {
    override val deviceName = "AuraBox iPad"
    override val deviceType = AuraConnect.DeviceType.TABLET
    private val vaults = HashMap<String, AuraGuard.SecureStorage>()

    override fun vault(namespace: String): AuraGuard.SecureStorage = synchronized(this) {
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
    override fun audio(): AudioBackend = VlcAudio(bridge.createPlayer())
    override val spotify: SpotifyRedirect = WebAuthSpotifyRedirect(bridge)

    @OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
    @Composable
    override fun ScreensaverVideo(resourcePath: String, modifier: Modifier) {
        val player = remember(resourcePath) { bridge.createPlayer() }
        UIKitView(factory = { player.videoView() }, modifier = modifier,
            properties = UIKitInteropProperties(isInteractive = false, isNativeAccessibilityEnabled = false))
        DisposableEffect(player) {
            bridge.keepScreenOn(true)
            val uri = ScreensaverResources.uri(resourcePath)
            player.setListener(object : NativePlayerListener {
                override fun playingChanged(playing: Boolean) {}
                override fun error() {}
                override fun ended() { player.seekTo(0); player.play() }
            })
            player.load(uri)
            player.play()
            onDispose { player.dispose(); bridge.keepScreenOn(false) }
        }
    }

    @Composable
    override fun VideoPlayer(session: VideoSession, expanded: Boolean, onExpand: (Boolean) -> Unit, onClose: () -> Unit) =
        IpadVideoView(bridge, session, expanded, onExpand, onClose)
}

/** AuraGuard storage in the Keychain, one service per area. */
internal class KeychainStorage(private val bridge: NativeBridge, private val service: String) : AuraGuard.SecureStorage {
    override fun get(key: String): String? = bridge.keychainGet(service, key)
    override fun put(key: String, value: String) { check(bridge.keychainSet(service, key, value)) { "Keychain write failed" } }
    override fun remove(key: String) = bridge.keychainRemove(service, key)
}

/** AuraAmp's player on VLCKit: everything plays inside the app (position, seeking and "ended" are known). */
internal class VlcAudio(private val player: NativePlayer) : AudioBackend {
    private var finished = false
    private var error = false
    override val inApp = true
    override var listener: AudioBackend.Listener? = null

    init {
        player.setListener(object : NativePlayerListener {
            override fun playingChanged(playing: Boolean) { if (playing) finished = false; listener?.playingChanged(playing) }
            override fun ended() { finished = true; listener?.playingChanged(false); listener?.ended() }
            override fun error() { error = true; listener?.error() }
        })
    }

    override fun load(url: String) { error = false; finished = false; player.load(url) }
    override fun play() { if (finished) { finished = false; player.seekTo(0) }; player.play() }
    override fun pause() = player.pause()
    override fun stop() = player.stop()
    override fun seekTo(ms: Long) = player.seekTo(ms)
    override fun setVolume(value: Float) = player.setVolume(value)
    override val position get() = player.positionMs()
    override val duration get() = player.durationMs()
    override val seekable get() = player.seekable()
    override val ended get() = finished
    override val failed get() = error
    override fun release() = player.dispose()
}

/** Spotify's redirect `auraamp://spotify/callback` (the one AuraAmp registers) through ASWebAuthenticationSession. */
private class WebAuthSpotifyRedirect(private val bridge: NativeBridge) : SpotifyRedirect {
    override val redirectUri = "auraamp://spotify/callback"
    override suspend fun authorize(authorizeUrl: String, timeoutMs: Long): String? = withTimeoutOrNull(timeoutMs) {
        suspendCancellableCoroutine { cont ->
            dispatch_async(dispatch_get_main_queue()) {
                bridge.webAuthenticate(authorizeUrl, "auraamp") { url -> if (cont.isActive) cont.resume(url) }
            }
        }
    }
}
