package no.aura.launcher

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SettingsInputModelTest {
    @Test
    fun `edit can be cancelled without changing stored value`() {
        val started = SettingsInputModel("server.local", secret = false).begin().type("other.local")
        val cancelled = started.cancel()

        assertEquals("server.local", cancelled.value)
        assertFalse(cancelled.editing)
    }

    @Test
    fun `save commits draft and secret display stays masked`() {
        val saved = SettingsInputModel("old", secret = true).begin().type("new-secret").save()

        assertEquals("new-secret", saved.value)
        assertEquals("••••••••", saved.displayValue)
        assertTrue(saved.secret)
        assertFalse(saved.editing)
    }
}
