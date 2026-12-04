package no.aura.box.jvm

import no.aura.connect.modules.sync.AuraSyncModule
import no.aura.connect.modules.sync.ProfileBundle
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class LocalSyncPairingTest {
    @Test
    fun canonicalProfileScopeNormalizesMainAliasesAndIsolatesOtherProfiles() {
        assertEquals(ProfileBundle.MAIN_PROFILE_ID, AuraSyncModule.canonicalProfileId(""))
        assertEquals(ProfileBundle.MAIN_PROFILE_ID, AuraSyncModule.canonicalProfileId("main"))
        assertEquals(ProfileBundle.MAIN_PROFILE_ID, AuraSyncModule.canonicalProfileId("default"))
        assertNotEquals(ProfileBundle.MAIN_PROFILE_ID, AuraSyncModule.canonicalProfileId("kids"))
        assertNotEquals(ProfileBundle.MAIN_PROFILE_ID, AuraSyncModule.canonicalProfileId("other-adult"))
    }
}
