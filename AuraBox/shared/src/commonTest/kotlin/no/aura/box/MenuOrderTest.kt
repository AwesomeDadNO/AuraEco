package no.aura.box

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MenuOrderTest {
    @Test
    fun visibilityPersistsPerProfile() {
        val store = MemoryStore()
        val first = MenuOrder(store, "menu.order.first")
        val second = MenuOrder(store, "menu.order.second")
        val optional = listOf("Popular", "ComingSoon", "Photos")

        optional.forEach { id ->
            assertTrue(first.isVisible(id))
            first.setVisible(id, false)
            assertTrue(second.isVisible(id))
        }
        val restored = MenuOrder(store, "menu.order.first")
        optional.forEach { assertFalse(restored.isVisible(it)) }
        restored.setVisible("ComingSoon", true)
        restored.setVisible("Home", false)

        assertTrue(MenuOrder(store, "menu.order.first").isVisible("ComingSoon"))
        assertTrue(restored.isVisible("Home"))
    }

    @Test
    fun hidingAnEntryKeepsItsOrder() {
        val store = MemoryStore()
        val entries = menuEntries(listOf(Destination.Home, Destination.Popular, Destination.ComingSoon), emptyList())
        val order = MenuOrder(store)
        assertTrue(order.move(entries, "ComingSoon", -1))
        order.setVisible("ComingSoon", false)
        assertEquals(listOf("Home", "Popular"), order.arrange(entries).filter { order.isVisible(it.id) }.map { it.id })

        val restored = MenuOrder(store)
        restored.setVisible("ComingSoon", true)
        assertEquals(listOf("Home", "ComingSoon", "Popular"), restored.arrange(entries).map { it.id })
    }

    private class MemoryStore : KeyValueStore {
        private val values = mutableMapOf<String, String>()
        override fun get(key: String): String? = values[key]
        override fun put(key: String, value: String?) {
            if (value == null) values.remove(key) else values[key] = value
        }
    }
}
