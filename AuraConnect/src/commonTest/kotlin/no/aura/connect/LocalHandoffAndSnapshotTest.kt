package no.aura.connect

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import no.aura.connect.handoff.HandoffImportOptions
import no.aura.connect.handoff.HandoffSnapshotMerger
import no.aura.connect.handoff.InMemoryHandoffDeviceBus
import no.aura.connect.handoff.InMemoryLocalHandoffProvider
import no.aura.connect.model.AuraProfile
import no.aura.connect.model.AuraSnapshot
import no.aura.connect.model.CoreBundle
import no.aura.connect.model.DeviceInfo
import no.aura.connect.model.GlobalPreferences
import no.aura.connect.model.NodeRole
import no.aura.connect.model.PairedCoreCredentials
import no.aura.connect.model.Platform
import no.aura.connect.model.ProfileCredentials
import no.aura.connect.model.ProfileRole
import no.aura.connect.model.TrustedPeerDevice
import no.aura.connect.modules.bundles.AuraAmpBundle
import no.aura.connect.modules.bundles.AuraBoxBundle
import no.aura.connect.modules.bundles.AuraHomeBundle
import no.aura.connect.modules.bundles.HomeRoom
import no.aura.connect.modules.bundles.HomeScene
import no.aura.connect.storage.InMemorySecureStorage
import no.aura.connect.transport.InMemoryDiscoveryProvider
import no.aura.connect.transport.InMemoryTransportMesh
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class LocalHandoffAndSnapshotTest {

    @Test
    fun appToAppHandoffAndIsolatedModuleSmartMerge() = runTest {
        withContext(Dispatchers.Default) {
            val deviceBus = InMemoryHandoffDeviceBus()
            val ampHandoff = InMemoryLocalHandoffProvider("no.aura.amp", "AuraAmp", deviceBus)
            val boxHandoff = InMemoryLocalHandoffProvider("no.aura.box", "AuraBox", deviceBus)

            // 1. AuraAmp publishes a full snapshot including Deezer ARL, AuraCore pairing credentials, and amp module
            val ampSnap = AuraSnapshot(
                snapshotId = "snap_amp_1",
                createdAt = 10_000L,
                sourceApp = "no.aura.amp",
                sourceDeviceId = "tv-stue-01",
                core = CoreBundle(
                    activeProfileId = "profile_main",
                    profiles = listOf(
                        AuraProfile(
                            id = "profile_main",
                            name = "Hovedprofil",
                            role = ProfileRole.ADMIN,
                            avatarKey = "avatar_1",
                            updatedAt = 10_000L,
                            credentials = ProfileCredentials(
                                deezerArl = "d".repeat(64),
                                torboxApiKey = "tb_live_12345",
                                updatedAt = 10_000L,
                            ),
                        ),
                        AuraProfile(
                            id = "profile_guest",
                            name = "Stue / Gjest",
                            role = ProfileRole.GUEST,
                            updatedAt = 9_000L,
                        ),
                    ),
                    pairedCore = PairedCoreCredentials(
                        coreDeviceId = "auracore-master",
                        coreName = "Hjemmeserver",
                        lanUrl = "https://192.168.10.248:8989",
                        tailscaleUrl = "https://auracore.tailnet.ts.net:8989",
                        clientPrivateKeyBase64 = "cHJpdmF0ZS1rZXk=",
                        corePublicKeyBase64 = "cHVibGljLWtleQ==",
                        tlsCertFingerprint = "sha256:abcdef",
                    ),
                    trustedPeers = listOf(
                        TrustedPeerDevice(
                            deviceId = "auracore-master",
                            name = "Hjemmeserver",
                            platform = "server",
                            sharedSecretBase64 = "c2hhcmVkLXNlY3JldA==",
                        )
                    ),
                    globalPreferences = GlobalPreferences(
                        themeId = "nordic_pine_orange",
                        language = "nb",
                        screensaverIdleSeconds = 180,
                        updatedAt = 10_000L,
                    ),
                ),
            ).withModule(
                AuraAmpBundle.MODULE_KEY,
                AuraAmpBundle(
                    preferredAudioQuality = "FLAC",
                    pinnedPlaylistId = "pl_favoritter",
                    likedTrackIds = listOf("t1", "t2"),
                    updatedAt = 10_000L,
                ),
            )

            assertTrue(ampHandoff.publishLocalSnapshot(ampSnap).isSuccess)

            // 2. Fresh AuraBox starts up on the same device: discovers AuraAmp immediately without network!
            val mesh = InMemoryTransportMesh()
            val boxNode = AuraConnectNode(
                device = DeviceInfo("tv-stue-box", "AuraBox TV", Platform.ANDROID_TV, NodeRole.CLIENT),
                storage = InMemorySecureStorage(),
                discovery = InMemoryDiscoveryProvider(mesh.discoveryBus),
                transport = mesh.createTransport("tv-stue-box"),
                handoff = boxHandoff,
            )

            val discovered = boxNode.handoff.discoverLocalApps()
            assertEquals(1, discovered.size)
            assertEquals("no.aura.amp", discovered.single().packageId)
            assertEquals("AuraAmp", discovered.single().displayName)
            assertEquals("Hovedprofil", discovered.single().activeProfileName)
            assertEquals(2, discovered.single().profileCount)
            assertTrue(discovered.single().hasPairedCore)

            // 3. AuraBox imports from AuraAmp and adopts AuraCore pairing keys without any PIN!
            val imported = boxNode.handoff.importFromApp("no.aura.amp").getOrThrow()
            val adoptedCore = assertNotNull(boxNode.applyImportedPairing(imported))
            assertEquals("auracore-master", adoptedCore.device.id)
            assertEquals("192.168.10.248", adoptedCore.lastEndpoint?.host)
            assertEquals(8989, adoptedCore.lastEndpoint?.port)
            assertTrue(boxNode.pairedPeers.value.any { it.device.id == "auracore-master" })

            // 4. AuraBox writes its own "box" module and AuraHome writes its "home" module:
            //    Smart Merge must keep "amp", "box", and "home" completely intact!
            val boxLocal = imported.withModule(
                AuraBoxBundle.MODULE_KEY,
                AuraBoxBundle(
                    sportsFavoriteLeagues = listOf("eliteserien", "premier_league"),
                    preferredSubtitleLang = "nor",
                    updatedAt = 12_000L,
                ),
            )
            val homeUpdate = AuraSnapshot(
                snapshotId = "snap_home_1",
                createdAt = 15_000L,
                sourceApp = "no.aura.home",
                sourceDeviceId = "iphone-home",
                core = CoreBundle(
                    activeProfileId = "profile_main",
                    profiles = listOf(
                        AuraProfile(
                            id = "profile_main",
                            name = "Hovedprofil",
                            role = ProfileRole.ADMIN,
                            updatedAt = 8_000L, // Older profile name timestamp, newer credentials timestamp!
                            credentials = ProfileCredentials(
                                deezerArl = "e".repeat(64),
                                torboxApiKey = "tb_live_12345",
                                updatedAt = 15_000L,
                            ),
                        )
                    ),
                    globalPreferences = GlobalPreferences(updatedAt = 5_000L), // Older prefs should NOT overwrite!
                ),
            ).withModule(
                AuraHomeBundle.MODULE_KEY,
                AuraHomeBundle(
                    rooms = listOf(HomeRoom("stue", "Stue", "sofa", 0)),
                    scenes = listOf(HomeScene("movie", "Filmkveld", "movie", """{"stue_lights":"dim_20"}""")),
                    allowedGuestRoomIds = listOf("stue"),
                    updatedAt = 15_000L,
                ),
            )

            val merged = HandoffSnapshotMerger.smartMerge(boxLocal, homeUpdate)

            // All 3 isolated module pockets preserved!
            assertEquals("FLAC", merged.decodeModule<AuraAmpBundle>(AuraAmpBundle.MODULE_KEY)?.preferredAudioQuality)
            assertEquals(
                listOf("eliteserien", "premier_league"),
                merged.decodeModule<AuraBoxBundle>(AuraBoxBundle.MODULE_KEY)?.sportsFavoriteLeagues,
            )
            assertEquals("Filmkveld", merged.decodeModule<AuraHomeBundle>(AuraHomeBundle.MODULE_KEY)?.scenes?.single()?.name)

            // Credentials LWW updated ARL independently while older globalPreferences did NOT overwrite 180s!
            val mainProf = merged.core.profiles.first { it.id == "profile_main" }
            assertEquals("e".repeat(64), mainProf.credentials.deezerArl)
            assertEquals(180, merged.core.globalPreferences.screensaverIdleSeconds)
            assertEquals(2, merged.core.profiles.size)

            // Selective import option test (exclude core pairing)
            val blankLocal = AuraSnapshot(
                snapshotId = "blank",
                createdAt = 1L,
                sourceApp = "no.aura.home",
                sourceDeviceId = "new-dev",
                core = CoreBundle(activeProfileId = "local", profiles = emptyList()),
            )
            val selective = HandoffSnapshotMerger.mergeIntoLocal(
                local = blankLocal,
                imported = merged,
                options = HandoffImportOptions(
                    includeProfilesAndTokens = true,
                    includeCorePairing = false,
                    moduleKeysToImport = setOf(AuraHomeBundle.MODULE_KEY),
                ),
            )
            assertEquals(null, selective.core.pairedCore)
            assertNotNull(selective.decodeModule<AuraHomeBundle>(AuraHomeBundle.MODULE_KEY))
            assertEquals(null, selective.decodeModule<AuraAmpBundle>(AuraAmpBundle.MODULE_KEY))

            boxNode.stop()
        }
    }
}
