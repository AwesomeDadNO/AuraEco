package no.aura.connect.pairing

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject

class DesktopCoreBrokerTest {
    private val profile = SharedCoreProfile(
        "core", "https://core.local", "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=", tailnetTag = "tag:desktop",
    )

    @Test
    fun reusesSponsorRouteAndReturnsSeparateCredentials() = runBlocking {
        val directory = Files.createTempDirectory("aura-desktop-broker").toFile()
        val grant = SiblingRegistration(profile, "ac_fixture_token_for_amp", JsonObject(emptyMap()))
        try {
            DesktopCoreBroker(AuraApp.Box, directory.toPath()).use { box ->
                DesktopCoreBroker(AuraApp.Amp, directory.toPath()).use { amp ->
                    assertTrue(box.start({ app, id ->
                        grant.takeIf { app == AuraApp.Amp && id == "amp-device" }
                    }, { base, port ->
                        "127.0.0.1:16661".takeIf { base == profile.address && port == 9450 }
                    }))
                    assertEquals(grant, amp.registerFromPeer("amp-device"))
                    assertNull(amp.registerFromPeer("other-device"))
                    assertEquals("127.0.0.1:16661", amp.peerGuardRoute(profile.address, 9450))
                    assertNull(amp.peerGuardRoute("https://other.local", 9450))
                }
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun grantIsBoundToRecipientAndDeviceType() {
        val response = """{"application":"auraamp","device_id":"amp-device","tag":"tag:desktop","token":"ac_fixture_token_for_amp","guard_offer":{}}"""
        assertEquals("ac_fixture_token_for_amp", SiblingRegistration.fromCore(profile, AuraApp.Amp, "amp-device", response)?.token)
        assertNull(SiblingRegistration.fromCore(profile, AuraApp.Box, "amp-device", response))
        assertNull(SiblingRegistration.fromCore(profile, AuraApp.Amp, "another-device", response))
        assertNull(SiblingRegistration.fromCore(profile.copy(tailnetTag = "tag:mobile"), AuraApp.Amp, "amp-device", response))
    }
}
