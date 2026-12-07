package no.aura.connect

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import no.aura.connect.identity.AuraConnectionStatus
import no.aura.connect.identity.AuraIdentityManager
import no.aura.connect.identity.LocalUserIdentity
import no.aura.connect.identity.UniversalEndpointProfile
import no.aura.connect.model.NodeEndpoint
import no.aura.connect.model.Platform
import no.aura.connect.sync.HlcTimestamp
import no.aura.connect.sync.ScopeNames
import no.aura.connect.sync.ScopeRecord

class FoundationCoreTest {

    @Test
    fun testZeroConfigLocalIdentityCreation() {
        val identity = AuraIdentityManager.initializeOrCreateIdentity("Test User")
        assertNotNull(identity.userRootId)
        assertTrue(identity.userRootId.startsWith("user_root_"))
        assertEquals(1, identity.activeDevices().size)
    }

    @Test
    fun testDeviceRevocation() {
        val identity = AuraIdentityManager.initializeOrCreateIdentity("Test User")
        val devId = identity.devices.first().deviceId
        AuraIdentityManager.revokeDevice(devId)
        val updated = AuraIdentityManager.currentIdentity.value
        assertNotNull(updated)
        assertEquals(0, updated.activeDevices().size)
        assertTrue(updated.devices.first().isRevoked)
    }

    @Test
    fun testLanFirstEndpointSelection() {
        val localEp = NodeEndpoint("192.168.1.100", 47290)
        val extEp = NodeEndpoint("mycore.ts.net", 47290, isTailscale = true)
        val profile = UniversalEndpointProfile(
            serverId = "server_1",
            localEndpoint = localEp,
            externalEndpoint = extEp,
            fingerprint = "fp12345",
            userRootId = "user_root_1",
        )

        assertEquals("192.168.1.100", profile.selectEndpoint(isLocalLanAvailable = true).host)
        assertEquals("mycore.ts.net", profile.selectEndpoint(isLocalLanAvailable = false).host)
    }

    @Test
    fun testHlcComparison() {
        val hlc1 = HlcTimestamp(1000L, 0, "nodeA")
        val hlc2 = HlcTimestamp(1000L, 1, "nodeA")
        val hlc3 = HlcTimestamp(1001L, 0, "nodeA")

        assertTrue(hlc1 < hlc2)
        assertTrue(hlc2 < hlc3)
    }
}
