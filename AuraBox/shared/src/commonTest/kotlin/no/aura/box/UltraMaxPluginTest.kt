package no.aura.box

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class UltraMaxPluginTest {
    @Test fun keepsExistingCodeAndHonorsAnExplicitOffSetting() {
        var saved: Boolean? = null
        val state = UltraMaxPluginState(saved) { saved = it; true }
        assertFalse(state.enabled)
        state.configured = true
        assertTrue(state.connected)
        assertTrue(state.setEnabled(false))
        assertTrue(state.configured)
        assertFalse(state.connected)
        val restored = UltraMaxPluginState(saved) { saved = it; true }
        restored.configured = true
        assertFalse(restored.connected)
        assertTrue(restored.setEnabled(true))
        assertTrue(restored.connected)
    }
}
