package no.aura.box

import kotlin.test.Test
import kotlin.test.assertEquals

class AuraManualSyncTest {
    @Test fun pendingChangesRetainOfflineAdditionsAndRemovals() {
        val values = mutableMapOf("watchlist" to "tmdb:movie:2", "aurasync.core.watchlist" to "tmdb:movie:1",
            "liked" to "tmdb:tv:3", "aurasync.core.liked" to "tmdb:tv:3")
        val store = object : KeyValueStore {
            override fun get(key: String) = values[key]
            override fun put(key: String, value: String?) { if (value == null) values.remove(key) else values[key] = value }
        }
        assertEquals(listOf(AuraVideoChange("tmdb:movie:2", true, true), AuraVideoChange("tmdb:movie:1", true, false)), Library(store).pendingAuraSync("core"))
    }
}
