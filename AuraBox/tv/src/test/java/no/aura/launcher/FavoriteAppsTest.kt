package no.aura.launcher

import kotlin.test.Test
import kotlin.test.assertEquals

class FavoriteAppsTest {
    @Test
    fun reordersAnAppInBothDirections() {
        val favorites = listOf("one", "two", "three")
        assertEquals(listOf("two", "one", "three"), moveFavoriteApp(favorites, "two", -1))
        assertEquals(listOf("one", "three", "two"), moveFavoriteApp(favorites, "two", 1))
        assertEquals(favorites, moveFavoriteApp(favorites, "one", -1))
        assertEquals(favorites, moveFavoriteApp(favorites, "missing", 1))
    }
}
