package no.aura.connect

import kotlinx.coroutines.runBlocking
import no.aura.connect.handoff.JvmLocalHandoffProvider
import no.aura.connect.model.AuraProfile
import no.aura.connect.model.AuraSnapshot
import no.aura.connect.model.CoreBundle
import no.aura.connect.model.ProfileCredentials
import no.aura.connect.model.ProfileRole
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class JvmLocalHandoffTest {

    @Test
    fun jvmHandoffEncryptsOnDiskAndDiscoversSisterApp() = runBlocking {
        val tempDir = Files.createTempDirectory("aurahandoff-test").toFile()
        try {
            val ampProvider = JvmLocalHandoffProvider("no.aura.amp", "AuraAmp", baseDirOverride = tempDir)
            val boxProvider = JvmLocalHandoffProvider("no.aura.box", "AuraBox", baseDirOverride = tempDir)

            val secretArl = "super_secret_deezer_arl_token_1234567890"
            val snap = AuraSnapshot(
                snapshotId = "jvm_snap_1",
                createdAt = 123_456L,
                sourceApp = "no.aura.amp",
                sourceDeviceId = "macbook-01",
                core = CoreBundle(
                    activeProfileId = "profile_main",
                    profiles = listOf(
                        AuraProfile(
                            id = "profile_main",
                            name = "Hovedprofil",
                            role = ProfileRole.ADMIN,
                            updatedAt = 123_456L,
                            credentials = ProfileCredentials(deezerArl = secretArl, updatedAt = 123_456L),
                        )
                    ),
                ),
            )

            assertTrue(ampProvider.publishLocalSnapshot(snap).isSuccess)

            // Verify ARL is NOT stored in plaintext on disk!
            val diskRaw = tempDir.resolve("no.aura.amp.json").readText(Charsets.UTF_8)
            assertFalse(diskRaw.contains(secretArl), "Tokens must be AES-256-GCM sealed on disk")

            // AuraBox discovers AuraAmp and decrypts the full snapshot seamlessly
            val apps = boxProvider.discoverLocalApps()
            assertEquals(1, apps.size)
            assertEquals("AuraAmp", apps.single().displayName)
            assertEquals("Hovedprofil", apps.single().activeProfileName)

            val imported = boxProvider.importFromApp("no.aura.amp").getOrThrow()
            assertEquals(secretArl, imported.core.profiles.single().credentials.deezerArl)
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
