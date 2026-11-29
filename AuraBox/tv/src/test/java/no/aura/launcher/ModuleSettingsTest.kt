package no.aura.launcher

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ModuleSettingsTest {
    @Test
    fun `module flags and server availability filter destinations`() {
        val visible = visibleDestinations(ModuleFlags(amp = false, sports = true, live = false), hasVideoServer = false)

        assertFalse(Destination.Music in visible)
        assertTrue(Destination.Sports in visible)
        assertFalse(Destination.Live in visible)
        assertFalse(Destination.MediaServer in visible)
        assertTrue(Destination.Home in visible)
        assertTrue(Destination.Settings in visible)
    }

    @Test
    fun `AuraHome is enabled by default and can be hidden`() {
        assertTrue(Destination.SmartHome in visibleDestinations(ModuleFlags(), hasVideoServer = false))
        assertFalse(Destination.SmartHome in visibleDestinations(ModuleFlags(auraHome = false), hasVideoServer = true))
    }

    @Test
    fun `active disabled module routes home`() {
        val visible = visibleDestinations(ModuleFlags(amp = false, sports = true, live = true), hasVideoServer = true)
        assertTrue(safeDestination(Destination.Music, visible) == Destination.Home)
        assertTrue(safeDestination(Destination.Sports, visible) == Destination.Sports)
    }
}
