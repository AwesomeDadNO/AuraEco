package no.aura.launcher

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ModuleSettingsTest {
    @Test
    fun `module flags and server availability filter destinations`() {
        val visible = visibleDestinations(ModuleFlags(live = false), hasVideoServer = false)

        assertFalse(Destination.Music in visible)
        assertFalse(visible.any { it.name == "Sports" })
        assertFalse(Destination.Live in visible)
        assertFalse(Destination.MediaServer in visible)
        assertTrue(Destination.Home in visible)
        assertTrue(Destination.Settings in visible)
    }

    @Test
    fun `AuraAmp appears when the separate app is installed`() {
        assertFalse(Destination.Music in visibleDestinations(ModuleFlags(), hasVideoServer = false))
        assertTrue(Destination.Music in visibleDestinations(ModuleFlags(), hasVideoServer = false, ampInstalled = true))
    }

    @Test
    fun `smart home is the AuraHome plugin, not a menu module`() {
        assertTrue(Destination.entries.none { it.name == "SmartHome" })
    }

    @Test
    fun `AuraLibrary defaults to on and returns home when disabled`() {
        assertTrue(Destination.CoreMedia in visibleDestinations(ModuleFlags(), hasVideoServer = true))
        val visible = visibleDestinations(ModuleFlags(auraLibrary = false), hasVideoServer = true)
        assertFalse(Destination.CoreMedia in visible)
        assertTrue(safeDestination(Destination.CoreMedia, visible) == Destination.Home)
    }

    @Test
    fun `active disabled module routes home`() {
        val visible = visibleDestinations(ModuleFlags(live = true), hasVideoServer = true)
        assertTrue(safeDestination(Destination.Music, visible) == Destination.Home)
        assertTrue(safeDestination(Destination.Live, visible) == Destination.Live)
    }
}
