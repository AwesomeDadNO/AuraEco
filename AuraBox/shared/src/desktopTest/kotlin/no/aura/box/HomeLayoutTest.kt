package no.aura.box

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HomeLayoutTest {
    @Test
    fun rowPreferencesPersistForOneProfile() {
        val parentStore = MemoryStore()
        val childStore = MemoryStore()
        val available = listOf(HomeRow.Apps, HomeRow.Movies, HomeRow.Family)
        val layout = HomeLayout(parentStore)
        layout.move(HomeRow.Family, -1, available)
        layout.toggle(HomeRow.Apps, default = true)
        layout.toggle(HomeRow.Family, default = false)

        val reopened = HomeLayout(parentStore)
        assertEquals(listOf(HomeRow.Apps, HomeRow.Family, HomeRow.Movies), reopened.arranged(available))
        assertFalse(reopened.isShown(HomeRow.Apps))
        assertTrue(reopened.isShown(HomeRow.Family))
        assertEquals(available, HomeLayout(childStore).arranged(available))
        assertTrue(HomeLayout(childStore).isShown(HomeRow.Apps))
        assertEquals(listOf(HomeRow.Family, HomeRow.Movies, HomeRow.Series),
            reopened.arranged(listOf(HomeRow.Movies, HomeRow.Family, HomeRow.Series)))
    }

    @Test
    fun approvedAppsRecheckPermissionAtLaunch() = runBlocking {
        val store = MemoryStore()
        val apps = listOf(AppEntry("one", "One", null), AppEntry("two", "Two", null))
        val catalog = object : AppCatalog {
            override suspend fun list() = apps
            override fun launch(id: String) = apps.any { it.id == id }
        }.approvedHomeApps(store)

        store.put(ApprovedHomeAppsKey, "one")
        assertEquals(listOf("one"), catalog.list().map { it.id })
        assertTrue(catalog.launch("one"))
        store.put(ApprovedHomeAppsKey, null)
        assertFalse(catalog.launch("one"))
        assertFalse(catalog.launch("two"))
    }

    private class MemoryStore : KeyValueStore {
        private val values = mutableMapOf<String, String>()
        override fun get(key: String) = values[key]
        override fun put(key: String, value: String?) {
            if (value == null) values.remove(key) else values[key] = value
        }
    }
}
