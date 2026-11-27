package no.aura.box.ipad

import kotlinx.coroutines.runBlocking
import no.aura.box.jvm.JvmExtensions
import platform.UIKit.UIView
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** The iPad's startup without UI: the whole integration layer (AuraAmp, AMC, SIMKL, Spotify, UltraMax, servers) on a fake native side. */
class StartupTest {
    private class FakePlayer : NativePlayer {
        override fun load(url: String) {}
        override fun play() {}
        override fun pause() {}
        override fun stop() {}
        override fun seekTo(ms: Long) {}
        override fun setVolume(value: Float) {}
        override fun positionMs() = 0L
        override fun durationMs() = 0L
        override fun seekable() = false
        override fun playing() = false
        override fun audioTracks() = emptyList<NativeTrack>()
        override fun currentAudioTrack() = -1
        override fun selectAudioTrack(id: Int) {}
        override fun subtitleTracks() = emptyList<NativeTrack>()
        override fun currentSubtitleTrack() = -1
        override fun selectSubtitleTrack(id: Int) {}
        override fun videoView() = UIView()
        override fun setListener(listener: NativePlayerListener?) {}
        override fun dispose() {}
    }

    private class FakeBridge : NativeBridge {
        val keychain = HashMap<String, String>()
        override fun keychainGet(service: String, key: String) = keychain["$service/$key"]
        override fun keychainSet(service: String, key: String, value: String): Boolean { keychain["$service/$key"] = value; return true }
        override fun keychainRemove(service: String, key: String) { keychain.remove("$service/$key") }
        override fun createPlayer(): NativePlayer = FakePlayer()
        override fun webAuthenticate(url: String, callbackScheme: String, completion: (String?) -> Unit) = completion(null)
        override fun keepScreenOn(on: Boolean) {}
    }

    @Test fun integrationsStart() {
        val bridge = FakeBridge()
        val env = IosEnv(bridge)
        val ext = JvmExtensions(env)
        assertNotNull(ext.importedWatchlist)
        // AMC keeps its device id in the Keychain.
        assertNotNull(bridge.keychain.keys.firstOrNull { it.startsWith("no.aura.box.aura_amc/") })
        env.prefs("test").putString("k", "v"); assertEquals("v", env.prefs("test").getString("k"))
        env.prefs("test").putString("k", null); assertNull(env.prefs("test").getString("k"))
        env.vault("v").put("a", "b"); assertEquals("b", env.vault("v").get("a"))
    }

    @Test fun auraConnectStartsOnIpad() = runBlocking {
        val env = IosEnv(FakeBridge())
        no.aura.cortex.AuraCortex.start(no.aura.cortex.AuraCortex.Config(env.vault("aura_cortex"), env.deviceName, env.deviceType))
        val offer = no.aura.cortex.AuraCortex.connect.startAdvertisingAsReceiver()
        assertNotNull(offer)
        no.aura.cortex.AuraCortex.stop()
    }
}
