package no.aura.box.ipad

import kotlinx.coroutines.runBlocking
import no.aura.box.jvm.JvmExtensions
import platform.UIKit.UIView
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** The iPad's startup without UI: the shared video and AuraConnect integrations on a fake native side. */
class StartupTest {
    private class FakePlayer : NativePlayer {
        override fun load(url: String) {}
        override fun play() {}
        override fun pause() {}
        override fun seekTo(ms: Long) {}
        override fun positionMs() = 0L
        override fun durationMs() = 0L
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
        override fun setVideoMode(active: Boolean) {}
    }

    @Test fun integrationsStart() {
        val bridge = FakeBridge()
        val env = IosEnv(bridge)
        val ext = JvmExtensions(env)
        assertNotNull(ext.importedWatchlist)
        env.prefs("test").putString("k", "v"); assertEquals("v", env.prefs("test").getString("k"))
        env.prefs("test").putString("k", null); assertNull(env.prefs("test").getString("k"))
        env.vault("v").put("a", "b"); assertEquals("b", env.vault("v").get("a"))
    }

    @Test fun auraConnectStartsOnIpad() = runBlocking {
        val env = IosEnv(FakeBridge())
        val node = no.aura.connect.AuraConnectNode(
            device = no.aura.connect.model.DeviceInfo("ipad-test", env.deviceName, env.deviceType, no.aura.connect.model.NodeRole.CLIENT),
            storage = env.vault("auraconnect_v1"),
        )
        val offer = node.startPairingSession()
        assertNotNull(offer.pin)
        node.stop()
    }
}
