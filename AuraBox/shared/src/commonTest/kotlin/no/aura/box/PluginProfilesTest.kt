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

    @Test fun sharingStopsAtFiftyAndKeepsPrivateSettingsSeparate() {
        val profiles = PluginProfiles(AuraGuard.InMemoryStorage(), Prefs(), AuraGuard.InMemoryStorage()) { 100L }
        val target = profiles.prefs("child")
        val url = "https://example.org/manifest.json"
        val manifests = (1..51).map { """{"id":"test.plugin$it","name":"Test","version":"1.0.0"}""" }
        assertTrue(profiles.prefs("p_admin").putString("auraiptv.xtream_pass", "private"))
        fun registry(items: List<String>) = no.aura.os.v2.mediaserver.JsonOut.write(items.map {
            mapOf("url" to url, "manifest" to it)
        })
        assertTrue(profiles.prefs("p_admin").putString("plugins", registry(manifests.take(50))))
        assertTrue(target.putString("plugins", registry(listOf(manifests.last()))))
        manifests.take(49).forEach { assertTrue(profiles.share("child", url, it)) }
        assertFalse(profiles.share("child", url, manifests[49]))
        assertTrue(profiles.share("child", url, manifests.first()))
        assertEquals(50, pluginRows(target).size)
        assertNull(target.getString("auraiptv.xtream_pass"))
        assertTrue(target.putString(DisabledPluginsKey, """["test.plugin1|https://example.org"]"""))
        val receiver = PluginProfiles(AuraGuard.InMemoryStorage(), Prefs(), AuraGuard.InMemoryStorage()) { 100L }
        assertTrue(receiver.merge("child", assertNotNull(profiles.snapshot("child"))))
        assertEquals(50, pluginRows(receiver.prefs("child")).size)
        assertEquals(target.getString(DisabledPluginsKey), receiver.prefs("child").getString(DisabledPluginsKey))
    }

    @Test fun recipientsKeepTheirOwnSwitchesUntilTheOwnerUninstalls() {
        val ownerDevice = PluginProfiles(AuraGuard.InMemoryStorage(), Prefs(), AuraGuard.InMemoryStorage()) { 100L }
        val remoteDevice = PluginProfiles(AuraGuard.InMemoryStorage(), Prefs(), AuraGuard.InMemoryStorage()) { 100L }
        val admin = ownerDevice.prefs("p_admin")
        val child = ownerDevice.prefs("child")
        val url = "https://example.org/manifest.json"
        val manifest = """{"id":"test.plugin","name":"Test","version":"1.0.0"}"""
        val registry = no.aura.os.v2.mediaserver.JsonOut.write(listOf(mapOf("url" to url, "manifest" to manifest)))
        assertTrue(admin.putString("plugins", registry))
        assertTrue(ownerDevice.prefs("independent").putString("plugins", registry))
        assertTrue(ownerDevice.share("child", url, manifest))
        assertTrue(admin.putString(DisabledPluginsKey, """["test.plugin|https://example.org"]"""))
        assertNull(child.getString(DisabledPluginsKey))
        assertEquals(1, pluginRows(child).size)
        assertTrue(child.putString(DisabledPluginsKey, "[]"))
        assertTrue(remoteDevice.merge("child", assertNotNull(ownerDevice.snapshot("child"))))
        assertEquals(1, pluginRows(remoteDevice.prefs("child")).size)

        assertTrue(admin.putString("plugins", "[]"))
        assertTrue(remoteDevice.merge("p_admin", assertNotNull(ownerDevice.snapshot("p_admin"))))
        assertTrue(pluginRows(remoteDevice.prefs("child")).isEmpty())
        assertTrue(pluginRows(child).isEmpty())
        assertEquals(1, pluginRows(ownerDevice.prefs("independent")).size)
        assertTrue(admin.putString("plugins", registry))
        assertTrue(pluginRows(child).isEmpty())
        assertTrue(ownerDevice.share("child", url, manifest))
        assertEquals(1, pluginRows(child).size)
    }

}
