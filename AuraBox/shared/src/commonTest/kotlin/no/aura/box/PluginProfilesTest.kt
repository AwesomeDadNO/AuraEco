package no.aura.box.jvm

import no.aura.cortex.AuraGuard
import kotlin.test.*

class PluginProfilesTest {
    private class Prefs : JvmPrefs {
        private val entries = mutableMapOf<String, String>()
        override fun getString(key: String) = entries[key]
        override fun putString(key: String, value: String?): Boolean {
            if (value == null) entries.remove(key) else entries[key] = value
            return true
        }
    }

    @Test fun profilesMergeDistinctChangesAndPropagateRemoval() {
        var now = 100L
        fun device() = PluginProfiles(AuraGuard.InMemoryStorage(), Prefs(), AuraGuard.InMemoryStorage()) { now }
        val mac = device()
        val tv = device()
        assertTrue(mac.prefs("p_admin").putString("ultramax-code", "DEMO-CODE"))
        assertTrue(tv.prefs("p_admin").putBoolean("aurastreams.samsungFix", false))
        assertTrue(tv.merge("p_admin", assertNotNull(mac.snapshot("p_admin"))))
        assertTrue(mac.merge("p_admin", assertNotNull(tv.snapshot("p_admin"))))
        assertEquals(mac.snapshot("p_admin"), tv.snapshot("p_admin"))
        assertNull(tv.prefs("profile-2").getString("ultramax-code"))

        now++
        assertTrue(mac.prefs("p_admin").putString("ultramax-code", null))
        assertTrue(tv.merge("p_admin", assertNotNull(mac.snapshot("p_admin"))))
        assertNull(tv.prefs("p_admin").getString("ultramax-code"))
        assertFalse(tv.merge("p_admin", assertNotNull(mac.snapshot("p_admin"))))
    }

    @Test fun migratesLegacySettingsOnlyForTheMainProfile() {
        val legacy = Prefs().also { it.putString("aurastreams.key.torbox", "test-token") }
        val registry = AuraGuard.InMemoryStorage().also { it.put("plugins", "[]") }
        val vault = AuraGuard.InMemoryStorage()
        val profiles = PluginProfiles(vault, legacy, registry) { 100L }
        assertNull(profiles.prefs("other").getString("aurastreams.key.torbox"))
        assertEquals("test-token", profiles.prefs("p_admin").getString("aurastreams.key.torbox"))
        assertEquals("[]", profiles.prefs("p_admin").getString("plugins"))
        assertNull(legacy.getString("aurastreams.key.torbox"))
        assertNull(registry.get("plugins"))
        assertEquals("test-token", PluginProfiles(vault, legacy, registry) { 100L }.prefs("p_admin").getString("aurastreams.key.torbox"))
    }
}
