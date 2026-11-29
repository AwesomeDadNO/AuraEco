package no.aura.box.jvm

import kotlinx.coroutines.runBlocking
import no.aura.compat.HttpExchange
import kotlin.test.*

class AuraStreamsProfileSettingsTest {
    private class Prefs : JvmPrefs {
        val fields = mutableMapOf<String, String>()
        var canSave = true
        override fun getString(key: String) = fields[key]
        override fun putString(key: String, value: String?): Boolean {
            if (!canSave) return false
            if (value == null) fields.remove(key) else fields[key] = value
            return true
        }
    }

    @Test fun verifiesAndLoadsTorBoxKeyFromProfile() = runBlocking {
        val prefs = Prefs()
        val token = "example-long-torbox-token"
        var checks = 0
        val form = AuraStreamsProfileSettings(prefs) {
            assertEquals(token, it)
            checks++
            HttpExchange(200, """{"success":true}""")
        }
        val saved = form.save(mapOf("key.torbox" to token))
        assertNull(saved.second)
        assertEquals(token, prefs.getString("aurastreams.key.torbox"))
        val restored = assertNotNull(saved.first).sections.flatMap { it.fields }.single { it.id == "key.torbox" }
        assertTrue(restored.set)
        assertNull(restored.value)
        val removed = form.save(mapOf("key.torbox" to null))
        assertNotNull(removed.first)
        assertNull(prefs.getString("aurastreams.key.torbox"))
        assertEquals(1, checks)
    }

    @Test fun rejectsUltraMaxCodesAndPreservesExistingKeyOnFailure() = runBlocking {
        val prefs = Prefs().also { it.fields["aurastreams.key.torbox"] = "saved-token" }
        var checks = 0
        val form = AuraStreamsProfileSettings(prefs) {
            checks++
            HttpExchange(403, null)
        }
        assertNull(form.save(mapOf("key.torbox" to "EXAMPLE1")).first)
        assertEquals(0, checks)
        assertNull(form.save(mapOf("key.torbox" to "example-expired-token")).first)
        assertEquals(1, checks)
        assertEquals("saved-token", prefs.getString("aurastreams.key.torbox"))
        prefs.canSave = false
        assertNull(form.save(mapOf("key.torbox" to null)).first)
        assertEquals("saved-token", prefs.getString("aurastreams.key.torbox"))
    }
}
