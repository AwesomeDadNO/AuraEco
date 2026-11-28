package no.aura.box.jvm

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LocalSyncPairingTest {
    @Test
    fun reciprocalPairingAllowsUnassignedInitiatorWithoutOpeningOtherProfileScopes() {
        assertTrue(localSyncPairingScope(""))
        assertTrue(localSyncPairingScope("main"))
        assertFalse(localSyncPairingScope("kids"))
        assertFalse(localSyncPairingScope("other-adult"))
    }
}
