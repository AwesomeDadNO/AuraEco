package no.aura.amp.desktop

import no.aura.connect.model.DeviceInfo
import no.aura.connect.model.NodeRole
import no.aura.connect.model.Platform
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DesktopAuraConnectProtocolTest {

    @Test
    fun desktopDeviceInfoDeclaresAuraAmpIdentity() {
        val device = DeviceInfo(
            id = "test-desktop-amp",
            name = "Test Desktop AuraAmp",
            platform = Platform.DESKTOP_MACOS,
            role = NodeRole.CLIENT,
            capabilities = setOf("tag:auraamp", "aura.amp", "amp.player"),
        )

        assertEquals("test-desktop-amp", device.id)
        assertEquals(Platform.DESKTOP_MACOS, device.platform)
        assertEquals(NodeRole.CLIENT, device.role)
        assertTrue(device.capabilities.contains("tag:auraamp"))
        assertTrue(device.capabilities.contains("aura.amp"))
    }
}
