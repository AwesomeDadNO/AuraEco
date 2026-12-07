package no.aura.connect.pairing

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SharedCoreProfileTest {
    @Test
    fun callerMustMatchPackageAndEveryCurrentSigner() {
        val amp = "4c753e5b838a80843fc875b508f50d0730c4a3f3fd30a51f0606322bfb29d3e9"
        val box = "c96f9835ccb850a7d318adf24f644d5d11f01f0cb0373039410bf1461439b65b"
        assertTrue(AuraApp.Amp.trustsCaller("no.aura.box.tablet.preview", listOf(box)))
        assertTrue(AuraApp.Box.trustsCaller("com.aura.amp", listOf(amp)))
        assertFalse(AuraApp.Box.trustsCaller("com.aura.amp", listOf(box)))
        assertFalse(AuraApp.Box.trustsCaller("unrelated.app", listOf(amp)))
        assertFalse(AuraApp.Box.trustsCaller("com.aura.amp", emptyList()))
        assertFalse(AuraApp.Box.trustsCaller("com.aura.amp", listOf(amp, box)))
    }

    @Test
    fun appsReadEachOthersProfileAndRemoveOnlyTheirOwn() {
        val temp = Files.createTempDirectory("aura-profile-test").toFile()
        try {
            val store = SharedCoreProfileStore(temp.toPath().resolve("connections"))
            val box = SharedCoreProfile("core-1", "https://home.local:9443", "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=", "https://core.example.ts.net")
            val amp = box.copy(serverId = "core-2")
            assertTrue(box.isValid(), "test profile is valid")
            assertTrue(store.publish(AuraApp.Box, box), "AuraBox profile is written")
            assertTrue(store.publish(AuraApp.Amp, amp), "AuraAmp profile is written")
            assertEquals(box, store.read(AuraApp.Amp.peer))
            assertEquals(amp, store.read(AuraApp.Box.peer))
            store.clear(AuraApp.Box)
            assertNull(store.read(AuraApp.Box))
            assertEquals(amp, store.read(AuraApp.Amp))
        } finally {
            temp.deleteRecursively()
        }
    }

    @Test
    fun invalidOrReplacedProfilesFailClosed() {
        val temp = Files.createTempDirectory("aura-profile-test").toFile()
        try {
            val folder = temp.toPath()
            val store = SharedCoreProfileStore(folder)
            Files.writeString(folder.resolve("aurabox.json"), """{"serverId":"core","address":"http://host:80","fingerprint":"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="}""")
            assertNull(store.read(AuraApp.Box))
            Files.writeString(folder.resolve("aurabox.json"), "{")
            assertNull(store.read(AuraApp.Box))
        } finally {
            temp.deleteRecursively()
        }
    }
}
