package com.aura.amp

import no.aura.connect.model.DeviceInfo
import no.aura.connect.model.NodeRole
import no.aura.connect.model.Platform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AuraConnectProtocolTest {

    @Test
    fun deviceInfoIncludesRequiredAuraAmpTagAndCapabilities() {
        val device = DeviceInfo(
            id = "test-amp-device-01",
            name = "Test AuraAmp Phone",
            platform = Platform.ANDROID,
            role = NodeRole.CLIENT,
            capabilities = setOf("tag:auraamp", "aura.amp", "amp.player"),
        )

        assertEquals("test-amp-device-01", device.id)
        assertEquals(Platform.ANDROID, device.platform)
        assertEquals(NodeRole.CLIENT, device.role)
        assertTrue(device.capabilities.contains("tag:auraamp"))
        assertTrue(device.capabilities.contains("aura.amp"))
        assertTrue(device.capabilities.contains("amp.player"))
    }
}
