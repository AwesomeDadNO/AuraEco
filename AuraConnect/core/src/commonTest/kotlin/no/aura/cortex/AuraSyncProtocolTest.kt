package no.aura.cortex

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AuraSyncProtocolTest {

    @Test
    fun nodeHelloWireRoundTrip() {
        val hello = AuraNodeHello(
            protocolVersion = AuraConnectContract.AURASYNC_PROTOCOL_VERSION,
            deviceId = "dev-mac-1",
            name = "AuraAmp Mac",
            role = "client",
            deviceType = "DESKTOP",
            activeProfileId = "main",
            capabilities = setOf(AuraCapabilities.SYNC_BUNDLE, AuraCapabilities.AUTH_DEEZER, AuraCapabilities.PLAY_RECEIVER),
            bundleUpdatedAt = 1_765_000_000_000L,
        )
        val parsed = AuraNodeHello.fromWire(hello.toWire())
        assertNotNull(parsed)
        assertEquals("dev-mac-1", parsed.deviceId)
        assertEquals("p_admin", parsed.activeProfileId)
        assertTrue(AuraCapabilities.SYNC_BUNDLE in parsed.capabilities)
        assertTrue(AuraCapabilities.AUTH_DEEZER in parsed.capabilities)
        assertEquals(1_765_000_000_000L, parsed.bundleUpdatedAt)
    }

    @Test
    fun profileBundleAtomicallyBindsArlToProfileId() {
        val sampleArl = "a1b2c3d4e5f60718293a4b5c6d7e8f90a1b2c3d4e5f60718293a4b5c6d7e8f90"
        val bundle = AuraProfileBundle(
            profileId = "main",
            name = "Stian",
            avatarIndex = 7,
            preferredQuality = "LOSSLESS",
            screensaverIdleMinutes = 5,
            deezerArl = sampleArl,
            likedTracks = listOf(
                AuraTrackReference("deezer:3135556", "Harder, Better, Faster, Stronger", "Daft Punk", 224_000L, source = AuraPlaySource.DEEZER, sourceRef = "3135556")
            ),
            followedArtists = listOf(AuraFollowedArtistWire("The Weeknd", "4050205", "https://example.com/w.jpg")),
            playlists = listOf(
                AuraPlaylistReference("pl_1", "Senkveld", "Chill", listOf(
                    AuraTrackReference("amc:42", "Blinding Lights", "The Weeknd", 200_000L, source = AuraPlaySource.AMC, sourceRef = "42")
                ))
            ),
            updatedAt = 1_765_000_123_456L,
        )

        val parsed = AuraProfileBundle.fromWire(bundle.toWire())
        assertNotNull(parsed)
        assertEquals("p_admin", parsed.profileId)
        assertEquals("Stian", parsed.name)
        assertEquals(7, parsed.avatarIndex)
        assertEquals("LOSSLESS", parsed.preferredQuality)
        assertEquals(sampleArl, parsed.deezerArl)
        assertEquals(1, parsed.likedTracks.size)
        assertEquals(1, parsed.followedArtists.size)
        assertEquals(1, parsed.playlists.size)
        assertEquals(1_765_000_123_456L, parsed.updatedAt)
    }

    @Test
    fun shortInvalidArlIsDroppedFromWire() {
        val bundle = AuraProfileBundle(
            profileId = "p_guest",
            name = "Gjest",
            deezerArl = "too-short",
            updatedAt = 100L,
        )
        val parsed = AuraProfileBundle.fromWire(bundle.toWire())
        assertNotNull(parsed)
        assertEquals("p_guest", parsed.profileId)
        assertNull(parsed.deezerArl)
    }

    @Test
    fun unifiedContractMapsAllNamespacePermissions() {
        assertEquals(Permission.PLAYBACK_STATUS, AuraConnectContract.permissionFor(AuraConnectContract.SYNC_HELLO))
        assertEquals(Permission.USER_SYNC, AuraConnectContract.permissionFor(AuraConnectContract.SYNC_PUSH_BUNDLE))
        assertEquals(Permission.USER_SYNC, AuraConnectContract.permissionFor(AuraConnectContract.SYNC_PULL_BUNDLE))
        assertEquals(Permission.PLAYBACK_CONTROL, AuraConnectContract.permissionFor(AuraConnectContract.PLAY_CAST))
        assertEquals(Permission.PLAYBACK_CONTROL, AuraConnectContract.permissionFor(AuraConnectContract.PLAY_COMMAND))
        assertEquals(Permission.USER_SYNC, AuraConnectContract.permissionFor(AuraConnectContract.BACKUP_EXPORT))
        assertEquals(Permission.USER_SYNC, AuraConnectContract.permissionFor(AuraConnectContract.BACKUP_RESTORE))
    }
}
