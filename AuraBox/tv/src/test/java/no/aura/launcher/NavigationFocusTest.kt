package no.aura.launcher

import kotlin.test.Test
import kotlin.test.assertEquals

class NavigationFocusTest {
    @Test
    fun `menu entry follows active visible page instead of jumping home`() {
        val visible = listOf(Destination.Home, Destination.Movies, Destination.Settings)

        assertEquals(Destination.Movies, menuEntryFor(Destination.Movies, visible))
        assertEquals(Destination.Home, menuEntryFor(Destination.Music, visible))
    }
}
