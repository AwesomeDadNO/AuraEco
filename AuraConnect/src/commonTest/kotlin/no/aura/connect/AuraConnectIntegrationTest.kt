package no.aura.connect

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import no.aura.connect.model.DeviceInfo
import no.aura.connect.model.NodeEndpoint
import no.aura.connect.model.NodeRole
import no.aura.connect.model.Platform
import no.aura.connect.model.SessionState
import no.aura.connect.modules.backup.AuraBackupModule
import no.aura.connect.modules.media.AuraMediaModule
import no.aura.connect.modules.media.MediaKind
import no.aura.connect.modules.media.MediaLibraryResponse
import no.aura.connect.modules.media.MediaStreamResolveRequest
import no.aura.connect.modules.media.MediaVideoItem
import no.aura.connect.modules.media.TmdbMetadata
import no.aura.connect.modules.media.TorBoxStreamSource
import no.aura.connect.modules.music.AuraMusicModule
import no.aura.connect.modules.music.MusicLibraryResponse
import no.aura.connect.modules.music.MusicStreamDescriptor
import no.aura.connect.modules.music.MusicTrack
import no.aura.connect.modules.play.AuraPlayModule
import no.aura.connect.modules.play.CastRequest
import no.aura.connect.modules.play.PlayAction
import no.aura.connect.modules.play.PlayCommand
import no.aura.connect.modules.play.PlayMediaItem
import no.aura.connect.modules.play.PlaybackState
import no.aura.connect.modules.remote.AuraRemoteModule
import no.aura.connect.modules.remote.RemoteInputEvent
import no.aura.connect.modules.remote.RemoteKey
import no.aura.connect.modules.sync.AuraSyncModule
import no.aura.connect.modules.sync.ProfileBundle
import no.aura.connect.modules.sync.SyncedPlaylist
import no.aura.connect.modules.sync.SyncedTrackRef
import no.aura.connect.storage.InMemorySecureStorage
import no.aura.connect.transport.DiscoveryProvider
import no.aura.connect.transport.InMemoryDiscoveryProvider
import no.aura.connect.transport.InMemoryTransportMesh
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class AuraConnectIntegrationTest {

    @Test
    fun fullMeshPairingSyncCastRemoteBackupAndContracts() = runTest {
        withContext(Dispatchers.Default) {
            runFullMeshScenario()
        }
    }

    @Test
    fun pushTriggeredPairingPromptLinksDesktopAndPhoneDirectly() = runTest {
        withContext(Dispatchers.Default) {
            val mesh = InMemoryTransportMesh()
            val desktop = AuraConnectNode(
                device = DeviceInfo(
                    id = "aurabox-desktop-1",
                    name = "AuraBox Desktop",
                    platform = Platform.DESKTOP_MACOS,
                    role = NodeRole.CLIENT,
                ),
                storage = InMemorySecureStorage(),
                discovery = InMemoryDiscoveryProvider(mesh.discoveryBus),
                transport = mesh.createTransport("aurabox-desktop-1"),
            )
            val phone = AuraConnectNode(
                device = DeviceInfo(
                    id = "aurabox-phone-1",
                    name = "AuraBox Phone",
                    platform = Platform.ANDROID,
                    role = NodeRole.CLIENT,
                ),
                storage = InMemorySecureStorage(),
                discovery = InMemoryDiscoveryProvider(mesh.discoveryBus),
                transport = mesh.createTransport("aurabox-phone-1"),
            )
            val desktopSync = desktop.register(AuraSyncModule())
            val phoneSync = phone.register(AuraSyncModule())

            desktop.startAndAwaitReady()
            phone.startAndAwaitReady()

            val phoneEndpoint = NodeEndpoint(host = "mem://aurabox-phone-1", port = 47135)
            // 1. Desktop clicks "Connect" on AuraBox Phone -> Phone pops up 6-digit code
            val promptResp = desktop.requestPairingPrompt(phoneEndpoint).getOrThrow()
            assertTrue(promptResp.ok)
            val phonePrompt = assertNotNull(phone.incomingPairPrompt.value)
            assertEquals("AuraBox Desktop", phonePrompt.requesterName)
            assertEquals(6, phonePrompt.pin.length)

            // 2. User types the 6-digit code shown on Phone into Desktop -> linked & prompt auto-dismissed!
            val paired = desktop.pairWithPin(phoneEndpoint, phonePrompt.pin).getOrThrow()
            assertEquals("aurabox-phone-1", paired.device.id)
            assertEquals(null, phone.incomingPairPrompt.value)

            // 3. Verify bidirectional P2P sync works without AuraCore
            phoneSync.pushBundle(ProfileBundle(profileId = "p_admin", name = "Dad", updatedAt = 9_999L))
            withTimeout(3_000L) {
                desktopSync.bundles.first { it["p_admin"]?.name == "Dad" }
            }

            desktop.stop()
            phone.stop()
        }
    }

    private suspend fun runFullMeshScenario() {
        val mesh = InMemoryTransportMesh()
        val coreStorage = InMemorySecureStorage()
        val phoneStorage = InMemorySecureStorage()
        val tvStorage = InMemorySecureStorage()

        // 1. Spin up CORE + Client A (Phone) + Client B (Stue TV)
        val coreNode = AuraConnectNode(
            device = DeviceInfo(
                id = "core-home-01",
                name = "AuraCore Server",
                platform = Platform.SERVER,
                role = NodeRole.CORE,
            ),
            storage = coreStorage,
            discovery = InMemoryDiscoveryProvider(mesh.discoveryBus),
            transport = mesh.createTransport("core-home-01"),
        )
        val coreSync = coreNode.register(AuraSyncModule())
        val coreBackup = coreNode.register(
            AuraBackupModule(
                snapshotSupplier = { coreSync.bundles.value.values.toList() },
                onRestoreBundles = { list -> list.count { coreSync.applyBundleLocally(it) } },
            )
        )
        coreNode.register(
            AuraMusicModule(
                onLibraryQuery = {
                    MusicLibraryResponse(
                        tracks = listOf(
                            MusicTrack(
                                id = "flac-1",
                                title = "Instant Crush",
                                artist = "Daft Punk",
                                album = "Random Access Memories",
                                durationMs = 337_000L,
                                isLossless = true,
                                codec = "FLAC",
                            )
                        )
                    )
                },
                onResolveStream = { req ->
                    MusicStreamDescriptor(
                        trackId = req.trackId,
                        url = "https://core.local:8989/stream/${req.trackId}",
                        codec = "FLAC",
                        isLocalFile = true,
                    )
                },
            )
        )
        coreNode.register(
            AuraMediaModule(
                onLibraryQuery = {
                    MediaLibraryResponse(
                        items = listOf(
                            MediaVideoItem(
                                id = "mv-1",
                                title = "Interstella 5555",
                                kind = MediaKind.MUSIC_VIDEO,
                                resolution = "4K",
                                tmdb = TmdbMetadata(tmdbId = 11049, title = "Interstella 5555", releaseYear = 2003),
                            )
                        )
                    )
                },
                onResolveStream = { req ->
                    TorBoxStreamSource(
                        itemId = req.itemId,
                        streamUrl = "https://torbox.cdn/stream/${req.itemId}.mkv",
                        quality = req.preferredQuality,
                    )
                },
            )
        )

        val phoneNode = AuraConnectNode(
            device = DeviceInfo(
                id = "phone-a",
                name = "iPhone 16 Pro",
                platform = Platform.IOS,
                role = NodeRole.CLIENT,
            ),
            storage = phoneStorage,
            discovery = InMemoryDiscoveryProvider(mesh.discoveryBus),
            transport = mesh.createTransport("phone-a"),
        )
        val phoneSync = phoneNode.register(AuraSyncModule())
        val phonePlay = phoneNode.register(AuraPlayModule(isReceiver = false, isController = true))
        val phoneRemote = phoneNode.register(AuraRemoteModule())
        val phoneBackup = phoneNode.register(AuraBackupModule())
        val phoneMusic = phoneNode.register(AuraMusicModule())
        val phoneMedia = phoneNode.register(AuraMediaModule())

        var tvPlaybackState = PlaybackState(deviceId = "tv-stue-01", playing = false)
        val receivedCasts = mutableListOf<CastRequest>()
        val receivedCommands = mutableListOf<PlayCommand>()
        val receivedRemoteEvents = mutableListOf<RemoteInputEvent>()

        val tvNode = AuraConnectNode(
            device = DeviceInfo(
                id = "tv-stue-01",
                name = "Stue TV",
                platform = Platform.ANDROID_TV,
                role = NodeRole.CLIENT,
            ),
            storage = tvStorage,
            discovery = InMemoryDiscoveryProvider(mesh.discoveryBus),
            transport = mesh.createTransport("tv-stue-01"),
        )
        val tvSync = tvNode.register(AuraSyncModule())
        val tvPlay = tvNode.register(
            AuraPlayModule(
                isReceiver = true,
                isController = true,
                localStateProvider = { tvPlaybackState },
                onCast = { _, req ->
                    receivedCasts += req
                    tvPlaybackState = PlaybackState(
                        deviceId = "tv-stue-01",
                        playing = req.autoPlay,
                        currentItem = req.items.getOrNull(req.startIndex),
                        queue = req.items,
                        currentIndex = req.startIndex,
                        positionMs = req.positionMs,
                        durationMs = req.items.getOrNull(req.startIndex)?.durationMs ?: 0L,
                    )
                },
                onCommand = { _, cmd ->
                    receivedCommands += cmd
                    if (cmd.action == PlayAction.PAUSE) {
                        tvPlaybackState = tvPlaybackState.copy(playing = false)
                    }
                },
            )
        )
        tvNode.register(
            AuraRemoteModule(
                onInput = { ev -> receivedRemoteEvents += ev }
            )
        )

        coreNode.startAndAwaitReady()
        phoneNode.startAndAwaitReady()
        tvNode.startAndAwaitReady()

        val coreEndpoint = NodeEndpoint(host = "mem://core-home-01", port = NodeEndpoint.DEFAULT_PORT)

        // 2. Verify discovery advertised CORE node
        assertTrue(phoneNode.discoveredNodes.value.any { it.deviceId == "core-home-01" })
        assertTrue(DiscoveryProvider.isTailscaleHost("100.88.12.5"))
        assertTrue(DiscoveryProvider.isTailscaleHost("auracore.tailnet-abc.ts.net"))
        assertFalse(DiscoveryProvider.isTailscaleHost("192.168.10.50"))

        // 3. Pair Client A (Phone) with CORE — first verify wrong PIN is rejected!
        val pinSessionA = coreNode.startPairingSession()
        val wrongPin = if (pinSessionA.pin == "000000") "999999" else "000000"
        val rejected = phoneNode.pairWithPin(coreEndpoint, wrongPin)
        assertTrue(rejected.isFailure, "Wrong 6-digit PIN must be rejected cryptographically")

        // Now pair with the valid 6-digit PIN
        val pairedA = phoneNode.pairWithPin(coreEndpoint, pinSessionA.pin)
        assertTrue(pairedA.isSuccess, "Phone pairing should succeed: ${pairedA.exceptionOrNull()}")

        // 4. Pair Client B (Stue TV) with CORE
        val pinSessionB = coreNode.startPairingSession()
        val pairedB = tvNode.pairWithPin(coreEndpoint, pinSessionB.pin)
        assertTrue(pairedB.isSuccess, "TV pairing should succeed: ${pairedB.exceptionOrNull()}")

        // Wait for system.hello handshakes to complete on all sides
        withTimeout(3_000L) {
            coreNode.connectedPeers.first { peers ->
                peers.any { it.device.id == "phone-a" && "play.controller" in it.capabilities } &&
                    peers.any { it.device.id == "tv-stue-01" && "play.receiver" in it.capabilities }
            }
            phoneNode.connectedPeers.first { it.any { p -> p.device.id == "core-home-01" && "sync.bundle" in p.capabilities } }
            tvNode.connectedPeers.first { it.any { p -> p.device.id == "core-home-01" && "sync.bundle" in p.capabilities } }
        }
        assertTrue(phoneNode.sessionState.value is SessionState.Connected)
        assertTrue(tvNode.sessionState.value is SessionState.Connected)

        // 5. Atomic ProfileBundle + profile-bound Deezer ARL sync (Phone -> CORE -> TV)
        val arlToken = "a".repeat(64)
        val initialBundle = ProfileBundle(
            profileId = "p_admin",
            name = "Hovedprofil",
            avatarId = "avatar_3",
            preferredQuality = "LOSSLESS",
            screensaverIdleMinutes = 3,
            playlists = listOf(
                SyncedPlaylist(
                    id = "pl-roadtrip",
                    title = "Norsk Roadtrip",
                    tracks = listOf(SyncedTrackRef(id = "t1", title = "Blinding Lights", artist = "The Weeknd")),
                    updatedAt = 2_000L,
                )
            ),
            updatedAt = 2_000L,
        ).withDeezerArl(arlToken, updatedAtMs = 2_000L)

        assertTrue(phoneSync.pushBundle(initialBundle))

        // Verify both CORE and TV received the exact ProfileBundle + bound ARL atomically
        withTimeout(3_000L) {
            tvSync.bundles.first { it["p_admin"]?.deezerArl == arlToken }
        }
        val tvBundle = assertNotNull(tvSync.getBundle("p_admin"))
        assertEquals("Hovedprofil", tvBundle.name)
        assertEquals("LOSSLESS", tvBundle.preferredQuality)
        assertEquals(arlToken, tvBundle.deezerArl)
        assertEquals(1, tvBundle.playlists.size)
        assertEquals(arlToken, coreSync.getBundle("p_admin")?.deezerArl)

        // Verify LWW conflict resolution rejects stale updatedAt bundle
        val staleBundle = initialBundle.copy(name = "Stale Name", updatedAt = 1_000L)
        assertFalse(tvSync.applyBundleLocally(staleBundle))
        assertEquals("Hovedprofil", tvSync.getBundle("p_admin")?.name)

        // 6. AuraPlay cast from Client A (Phone) -> Client B (Stue TV) routed encrypted via CORE
        val track = PlayMediaItem(
            id = "track-blinding",
            title = "Blinding Lights",
            artist = "The Weeknd",
            album = "After Hours",
            durationMs = 200_000L,
        )
        assertTrue(
            phonePlay.cast(
                targetId = "tv-stue-01",
                request = CastRequest(items = listOf(track), startIndex = 0, positionMs = 12_000L, autoPlay = true),
            )
        )

        withTimeout(3_000L) {
            phonePlay.remoteStates.first { it["tv-stue-01"]?.currentItem?.id == "track-blinding" }
        }
        assertEquals(1, receivedCasts.size)
        assertEquals(true, phonePlay.remoteStates.value["tv-stue-01"]?.playing)

        // Send remote PAUSE command from Phone -> TV
        assertTrue(phonePlay.sendCommand("tv-stue-01", PlayCommand(action = PlayAction.PAUSE)))
        withTimeout(3_000L) {
            phonePlay.remoteStates.first { it["tv-stue-01"]?.playing == false }
        }
        assertEquals(PlayAction.PAUSE, receivedCommands.single().action)

        // 7. AuraRemote D-pad + Text input from Phone -> TV
        assertTrue(phoneRemote.sendKey("tv-stue-01", RemoteKey.OK))
        assertTrue(phoneRemote.sendText("tv-stue-01", "Daft Punk", submit = true))
        withTimeout(3_000L) {
            while (receivedRemoteEvents.size < 2) delay(10)
        }
        assertTrue(receivedRemoteEvents[0] is RemoteInputEvent.Key)
        assertEquals("Daft Punk", (receivedRemoteEvents[1] as RemoteInputEvent.Text).command.text)

        // 8. AuraBackup export from CORE + passphrase AES-256-GCM encryption/decryption
        val snapshot = assertNotNull(phoneBackup.requestBackup("core-home-01"))
        assertEquals(1, snapshot.bundles.size)
        assertEquals(arlToken, snapshot.bundles.first().deezerArl)
        val encryptedBlob = phoneBackup.encryptSnapshot(snapshot, passphrase = "super-secret-passphrase")
        val decrypted = phoneBackup.decryptSnapshot(encryptedBlob, passphrase = "super-secret-passphrase")
        assertTrue(decrypted.isSuccess)
        assertEquals(snapshot.checksumSha256, decrypted.getOrThrow().checksumSha256)
        assertTrue(phoneBackup.decryptSnapshot(encryptedBlob, passphrase = "wrong-passphrase").isFailure)

        // 9. AuraMusic & AuraMedia pure contracts over the same encrypted AuraConnect channel
        val lib = assertNotNull(phoneMusic.queryLibrary("core-home-01"))
        assertEquals("Instant Crush", lib.tracks.single().title)
        val stream = assertNotNull(phoneMusic.resolveStream("flac-1", targetId = "core-home-01"))
        assertEquals("FLAC", stream.codec)

        val videoLib = assertNotNull(phoneMedia.queryLibrary("core-home-01"))
        assertEquals(11049, videoLib.items.single().tmdb?.tmdbId)
        val torbox = assertNotNull(
            phoneMedia.resolveStream(MediaStreamResolveRequest(itemId = "mv-1", tmdbId = 11049), "core-home-01")
        )
        assertTrue(torbox.cached)

        // 10. Pair-once guarantee: restart TV node with same storage, reconnect WITHOUT re-pairing, auto-pull latest ARL!
        tvNode.stop()
        val updatedArl = "b".repeat(64)
        phoneSync.pushBundle(initialBundle.withDeezerArl(updatedArl, updatedAtMs = 5_000L))
        withTimeout(3_000L) {
            coreSync.bundles.first { it["p_admin"]?.deezerArl == updatedArl }
        }

        val restartedTv = AuraConnectNode(
            device = DeviceInfo(
                id = "tv-stue-01",
                name = "Stue TV",
                platform = Platform.ANDROID_TV,
                role = NodeRole.CLIENT,
            ),
            storage = tvStorage,
            discovery = InMemoryDiscoveryProvider(mesh.discoveryBus),
            transport = mesh.createTransport("tv-stue-01"),
        )
        val restartedTvSync = restartedTv.register(AuraSyncModule())
        restartedTv.startAndAwaitReady()

        // No pairWithPin() called! It auto-reconnects using persisted P-256 shared key and pulls newest bundle!
        withTimeout(3_000L) {
            restartedTvSync.bundles.first { it["p_admin"]?.deezerArl == updatedArl }
        }
        assertEquals(updatedArl, restartedTvSync.getBundle("p_admin")?.deezerArl)

        restartedTv.stop()
        phoneNode.stop()
        coreNode.stop()
        assertNotNull(coreBackup)
        assertNotNull(tvPlay)
    }
}
