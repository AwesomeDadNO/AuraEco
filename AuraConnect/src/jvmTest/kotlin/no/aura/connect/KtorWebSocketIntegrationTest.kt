package no.aura.connect

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import no.aura.connect.model.DeviceInfo
import no.aura.connect.model.NodeEndpoint
import no.aura.connect.model.NodeRole
import no.aura.connect.model.Platform
import no.aura.connect.modules.play.AuraPlayModule
import no.aura.connect.modules.play.CastRequest
import no.aura.connect.modules.play.PlayMediaItem
import no.aura.connect.modules.play.PlaybackState
import no.aura.connect.modules.sync.AuraSyncModule
import no.aura.connect.modules.sync.ProfileBundle
import no.aura.connect.storage.InMemorySecureStorage
import no.aura.connect.transport.InMemoryDiscoveryProvider
import no.aura.connect.transport.KtorJvmNodeTransport
import java.net.ServerSocket
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class KtorWebSocketIntegrationTest {

    private fun freePort(): Int = ServerSocket(0).use { it.localPort }

    @Test
    fun realKtorWebSocketPairingSyncAndCastOverLoopback() = runBlocking {
        val corePort = freePort()
        val clientAPort = freePort()
        val clientBPort = freePort()

        val core = AuraConnectNode(
            device = DeviceInfo("ws-core", "AuraCore WS", Platform.SERVER, NodeRole.CORE),
            storage = InMemorySecureStorage(),
            listenPort = corePort,
            discovery = InMemoryDiscoveryProvider(),
            transport = KtorJvmNodeTransport(),
        )
        val coreSync = core.register(AuraSyncModule())

        val clientA = AuraConnectNode(
            device = DeviceInfo("ws-client-a", "MacBook Pro", Platform.DESKTOP_MACOS, NodeRole.CLIENT),
            storage = InMemorySecureStorage(),
            listenPort = clientAPort,
            discovery = InMemoryDiscoveryProvider(),
            transport = KtorJvmNodeTransport(),
        )
        val syncA = clientA.register(AuraSyncModule())
        val playA = clientA.register(AuraPlayModule(isReceiver = false, isController = true))

        var tvState = PlaybackState(deviceId = "ws-client-b", playing = false)
        val clientB = AuraConnectNode(
            device = DeviceInfo("ws-client-b", "Google TV", Platform.ANDROID_TV, NodeRole.CLIENT),
            storage = InMemorySecureStorage(),
            listenPort = clientBPort,
            discovery = InMemoryDiscoveryProvider(),
            transport = KtorJvmNodeTransport(),
        )
        val syncB = clientB.register(AuraSyncModule())
        clientB.register(
            AuraPlayModule(
                isReceiver = true,
                localStateProvider = { tvState },
                onCast = { _, req ->
                    tvState = PlaybackState(
                        deviceId = "ws-client-b",
                        playing = req.autoPlay,
                        currentItem = req.items.firstOrNull(),
                        queue = req.items,
                    )
                },
            )
        )

        try {
            core.startAndAwaitReady()
            clientA.startAndAwaitReady()
            clientB.startAndAwaitReady()

            val endpoint = NodeEndpoint(host = "127.0.0.1", port = corePort)

            val pinA = core.startPairingSession().pin
            assertTrue(clientA.pairWithPin(endpoint, pinA).isSuccess)

            val pinB = core.startPairingSession().pin
            assertTrue(clientB.pairWithPin(endpoint, pinB).isSuccess)

            withTimeout(5_000L) {
                core.connectedPeers.first { peers ->
                    peers.any { it.device.id == "ws-client-a" } && peers.any { it.device.id == "ws-client-b" }
                }
            }

            val arl = "f".repeat(64)
            syncA.pushBundle(
                ProfileBundle(profileId = "p_admin", name = "Stueprofil", updatedAt = 9_999L)
                    .withDeezerArl(arl, updatedAtMs = 9_999L)
            )

            withTimeout(5_000L) {
                syncB.bundles.first { it["p_admin"]?.deezerArl == arl }
            }
            assertEquals(arl, coreSync.getBundle("p_admin")?.deezerArl)
            assertEquals("Stueprofil", syncB.getBundle("p_admin")?.name)

            playA.cast(
                targetId = "ws-client-b",
                request = CastRequest(
                    items = listOf(PlayMediaItem(id = "ws-track-1", title = "Starboy", artist = "The Weeknd")),
                    autoPlay = true,
                ),
            )
            withTimeout(5_000L) {
                playA.remoteStates.first { it["ws-client-b"]?.currentItem?.title == "Starboy" }
            }
            assertTrue(playA.remoteStates.value["ws-client-b"]?.playing == true)
        } finally {
            clientB.stop()
            clientA.stop()
            core.stop()
        }
    }
}
