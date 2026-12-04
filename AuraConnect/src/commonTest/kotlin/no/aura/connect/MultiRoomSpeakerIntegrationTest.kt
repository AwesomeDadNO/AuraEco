package no.aura.connect

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import no.aura.connect.model.DeviceInfo
import no.aura.connect.model.NodeEndpoint
import no.aura.connect.model.NodeRole
import no.aura.connect.model.Platform
import no.aura.connect.modules.play.AuraPlayModule
import no.aura.connect.modules.play.CastRequest
import no.aura.connect.modules.play.PlayMediaItem
import no.aura.connect.modules.play.SyncPlaybackSchedule
import no.aura.connect.modules.speaker.AudioOutputDescriptor
import no.aura.connect.modules.speaker.AudioOutputKind
import no.aura.connect.modules.speaker.AuraSpeakerModule
import no.aura.connect.modules.speaker.SpeakerConfigureRequest
import no.aura.connect.modules.speaker.SpeakerGroup
import no.aura.connect.modules.speaker.SpeakerStatus
import no.aura.connect.modules.speaker.SpeakerSyncMode
import no.aura.connect.storage.InMemorySecureStorage
import no.aura.connect.transport.InMemoryDiscoveryProvider
import no.aura.connect.transport.InMemoryTransportMesh
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class MultiRoomSpeakerIntegrationTest {

    @Test
    fun headlessPiSpeakerOnboardingClockSyncAndMultiRoomPlayback() = runTest {
        withContext(Dispatchers.Default) {
            val mesh = InMemoryTransportMesh()

            // Simulated clocks: CORE master is at 100_000ms; Pi-Stue runs 120ms behind; Pi-Uteplass runs 50ms ahead
            val coreClock = { 100_000L }
            val piStueClock = { 99_880L } // offset = +120ms (master - local)
            val piUteClock = { 100_050L } // offset = -50ms (master - local)

            // 1. CORE node (clock master + speaker directory)
            val core = AuraConnectNode(
                device = DeviceInfo("core-01", "AuraCore", Platform.SERVER, NodeRole.CORE),
                storage = InMemorySecureStorage(),
                discovery = InMemoryDiscoveryProvider(mesh.discoveryBus),
                transport = mesh.createTransport("core-01"),
            )
            val coreSpeaker = core.register(AuraSpeakerModule(isSink = false, isController = true, clockProvider = coreClock))

            // 2. AuraAmp controller app
            val amp = AuraConnectNode(
                device = DeviceInfo("amp-mac", "AuraAmp Desktop", Platform.DESKTOP_MACOS, NodeRole.CLIENT),
                storage = InMemorySecureStorage(),
                discovery = InMemoryDiscoveryProvider(mesh.discoveryBus),
                transport = mesh.createTransport("amp-mac"),
            )
            val ampSpeaker = amp.register(AuraSpeakerModule(isSink = false, isController = true, clockProvider = coreClock))
            val ampPlay = amp.register(AuraPlayModule(isReceiver = false, isController = true))

            // 3. Headless Pi #1 (Stue: Optical/SPDIF + 3.5mm Jack, initially unconfigured)
            val stueCasts = mutableListOf<CastRequest>()
            val piStue = AuraConnectNode(
                device = DeviceInfo("pi-stue", "Ukonfigurert AuraSpeaker (Pi-stue)", Platform.LINUX_SPEAKER, NodeRole.SPEAKER),
                storage = InMemorySecureStorage(),
                discovery = InMemoryDiscoveryProvider(mesh.discoveryBus),
                transport = mesh.createTransport("pi-stue"),
            )
            val piStueSpeaker = piStue.register(
                AuraSpeakerModule(
                    isSink = true,
                    isController = false,
                    initialLocalStatus = SpeakerStatus(
                        deviceId = "pi-stue",
                        displayName = "Ukonfigurert AuraSpeaker (Pi-stue)",
                        configured = false,
                        outputs = listOf(
                            AudioOutputDescriptor("jack", "3.5mm Jack", AudioOutputKind.JACK_3_5MM, active = true, hardwareLatencyMs = 28),
                            AudioOutputDescriptor("optical", "Optical / S-PDIF", AudioOutputKind.OPTICAL_SPDIF, listOf(44_100, 48_000, 96_000, 192_000), 24, active = false, hardwareLatencyMs = 45),
                        ),
                        activeOutputId = "jack",
                        latencyMs = 28,
                    ),
                    clockProvider = piStueClock,
                )
            )
            piStue.register(AuraPlayModule(isReceiver = true, isController = false, onCast = { _, req -> stueCasts += req }))

            // 4. Headless Pi #2 (Uteplass: 3.5mm Jack + USB DAC)
            val uteCasts = mutableListOf<CastRequest>()
            val piUte = AuraConnectNode(
                device = DeviceInfo("pi-ute", "Ukonfigurert AuraSpeaker (Pi-ute)", Platform.LINUX_SPEAKER, NodeRole.SPEAKER),
                storage = InMemorySecureStorage(),
                discovery = InMemoryDiscoveryProvider(mesh.discoveryBus),
                transport = mesh.createTransport("pi-ute"),
            )
            val piUteSpeaker = piUte.register(
                AuraSpeakerModule(
                    isSink = true,
                    isController = false,
                    initialLocalStatus = SpeakerStatus(
                        deviceId = "pi-ute",
                        displayName = "Ukonfigurert AuraSpeaker (Pi-ute)",
                        configured = false,
                        outputs = listOf(
                            AudioOutputDescriptor("jack", "3.5mm Jack", AudioOutputKind.JACK_3_5MM, active = true, hardwareLatencyMs = 30),
                            AudioOutputDescriptor("usbdac", "USB Hi-Fi DAC", AudioOutputKind.USB_DAC, listOf(44_100, 48_000, 96_000, 192_000), 32, active = false, hardwareLatencyMs = 18),
                        ),
                        activeOutputId = "jack",
                        latencyMs = 30,
                    ),
                    clockProvider = piUteClock,
                )
            )
            piUte.register(AuraPlayModule(isReceiver = true, isController = false, onCast = { _, req -> uteCasts += req }))

            core.startAndAwaitReady()
            amp.startAndAwaitReady()
            piStue.startAndAwaitReady()
            piUte.startAndAwaitReady()

            val coreEp = NodeEndpoint("mem://core-01", NodeEndpoint.DEFAULT_PORT)

            // Pair all 3 nodes with CORE using 6-digit PINs
            assertTrue(amp.pairWithPin(coreEp, core.startPairingSession().pin).isSuccess)
            assertTrue(piStue.pairWithPin(coreEp, core.startPairingSession().pin).isSuccess)
            assertTrue(piUte.pairWithPin(coreEp, core.startPairingSession().pin).isSuccess)

            // Wait for capabilities & speaker announcements to reach CORE and AuraAmp
            withTimeout(3_000L) {
                core.connectedPeers.first { peers ->
                    peers.any { it.device.id == "pi-stue" && "speaker.sink" in it.capabilities && "audio.optical" in it.capabilities } &&
                        peers.any { it.device.id == "pi-ute" && "speaker.sink" in it.capabilities && "audio.usb_dac" in it.capabilities }
                }
                ampSpeaker.speakers.first { it.containsKey("pi-stue") && it.containsKey("pi-ute") }
            }

            // Verify both Pi nodes initially show up as unconfigured
            assertFalse(ampSpeaker.speakers.value["pi-stue"]!!.configured)
            assertFalse(ampSpeaker.speakers.value["pi-ute"]!!.configured)

            // 5. Configure Pi-Stue -> "Stue Anlegg (Optisk)" on Optical/SPDIF output & room "stue"
            val configuredStue = assertNotNull(
                ampSpeaker.configureSpeaker(
                    "pi-stue",
                    SpeakerConfigureRequest(
                        displayName = "Stue Anlegg (Optisk)",
                        roomId = "stue",
                        activeOutputId = "optical",
                        volume = 0.80f,
                    ),
                )
            )
            assertTrue(configuredStue.configured)
            assertEquals("Stue Anlegg (Optisk)", configuredStue.displayName)
            assertEquals("stue", configuredStue.roomId)
            assertEquals(AudioOutputKind.OPTICAL_SPDIF, configuredStue.activeOutput?.kind)
            assertEquals(45, configuredStue.latencyMs)

            // Configure Pi-Uteplass -> "Uteplass (Jack)" on 3.5mm Jack & room "uteplass"
            val configuredUte = assertNotNull(
                ampSpeaker.configureSpeaker(
                    "pi-ute",
                    SpeakerConfigureRequest(
                        displayName = "Uteplass (Jack)",
                        roomId = "uteplass",
                        activeOutputId = "jack",
                        volume = 0.65f,
                    ),
                )
            )
            assertEquals("Uteplass (Jack)", configuredUte.displayName)
            assertEquals(30, configuredUte.latencyMs)

            // 6. Verify 4-timestamp clock sync against CORE master
            val stueClockSync = assertNotNull(piStueSpeaker.syncClock("core-01"))
            val uteClockSync = assertNotNull(piUteSpeaker.syncClock("core-01"))
            assertEquals(120L, stueClockSync.clockOffsetMs) // 100_000 - 99_880 = +120ms
            assertEquals(-50L, uteClockSync.clockOffsetMs) // 100_000 - 100_050 = -50ms

            // 7. Synchronized Multi-Speaker Group cast ("Stue + Uteplass")
            val partyGroup = SpeakerGroup(
                id = "grp_hus",
                name = "Stue + Uteplass",
                memberDeviceIds = listOf("pi-stue", "pi-ute"),
                masterDeviceId = "core-01",
                syncMode = SpeakerSyncMode.SYNCED_MULTIROOM,
            )
            assertTrue(ampSpeaker.upsertGroup(partyGroup))

            val track = PlayMediaItem(
                id = "flac-instant-crush",
                title = "Instant Crush",
                artist = "Daft Punk",
                durationMs = 337_000L,
            )
            val sent = ampPlay.castToGroup(
                targetDeviceIds = partyGroup.memberDeviceIds,
                groupId = partyGroup.id,
                items = listOf(track),
                leadTimeMs = 500L,
                masterDeviceId = "core-01",
                masterClockNowMs = coreClock(),
            )
            assertEquals(2, sent)

            withTimeout(3_000L) {
                while (stueCasts.isEmpty() || uteCasts.isEmpty()) kotlinx.coroutines.delay(10)
            }

            // Both speakers received the exact same master target timestamp (100_500ms)
            val schedStue = assertNotNull(stueCasts.single().syncSchedule)
            val schedUte = assertNotNull(uteCasts.single().syncSchedule)
            assertEquals(100_500L, schedStue.startAtMasterTimeMs)
            assertEquals(100_500L, schedUte.startAtMasterTimeMs)
            assertEquals(SyncPlaybackSchedule.SYNC_MODE_MULTIROOM, schedStue.syncMode)

            // Phase-aligned local start times compensate for BOTH clockOffsetMs and hardwareLatencyMs!
            // Pi-Stue: 100_500 - 120 (clockOffset) - 45 (optical latency) = 100_335ms local
            // Pi-Ute:  100_500 - (-50) (clockOffset) - 30 (jack latency) = 100_520ms local
            assertEquals(100_335L, schedStue.localStartTimeMs(stueClockSync.clockOffsetMs, configuredStue.latencyMs))
            assertEquals(100_520L, schedUte.localStartTimeMs(uteClockSync.clockOffsetMs, configuredUte.latencyMs))

            // 8. Independent Multi-Zone control: mute & standby Pi-Ute without affecting Pi-Stue!
            val mutedUte = assertNotNull(
                ampSpeaker.configureSpeaker("pi-ute", SpeakerConfigureRequest(muted = true, standby = true))
            )
            assertTrue(mutedUte.muted)
            assertTrue(mutedUte.standby)
            assertFalse(piStueSpeaker.localStatus.value!!.muted)

            // Verify CORE directory tracks both configured speakers
            val listed = assertNotNull(ampSpeaker.listSpeakers("core-01"))
            assertEquals(2, listed.speakers.size)
            assertNotNull(coreSpeaker)

            piUte.stop()
            piStue.stop()
            amp.stop()
            core.stop()
        }
    }
}
