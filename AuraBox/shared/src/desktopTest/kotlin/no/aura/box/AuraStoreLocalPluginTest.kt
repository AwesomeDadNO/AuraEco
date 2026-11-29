package no.aura.box.jvm

import kotlinx.coroutines.runBlocking
import no.aura.box.AuraStoreDeveloper
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The developer switch for local plugins, and the plugin settings extension. */
class AuraStoreLocalPluginTest {
    private class MemoryPrefs : JvmPrefs {
        val values = mutableMapOf<String, String>()
        override fun getString(key: String) = values[key]
        override fun putString(key: String, value: String?): Boolean {
            if (value == null) values.remove(key) else values[key] = value
            return true
        }
    }

    private val manifestUrl = "http://192.168.1.20:7010/token/manifest.json"
    private val manifest = """
        {"id":"no.aura.local.aiostreams","name":"AIOStreams (local)","version":"1.0.0","resources":["stream"],
         "types":["movie","series"],"idPrefixes":["tt"],"aura":{"settings":{"path":"/token/aura/settings"}}}
    """.trimIndent()
    private val settings = """
        {"schemaVersion":1,"notice":"Add a service","sections":[
          {"id":"debrid","title":"Debrid","fields":[{"id":"key.torbox","type":"secret","label":"TorBox","set":false}]},
          {"id":"sources","title":"Sources","fields":[{"id":"source.comet","type":"toggle","label":"Comet","value":true},
            {"id":"bad id!","type":"toggle","label":"Dropped"},{"id":"x","type":"script","label":"Dropped"}]},
          {"id":"results","title":"Results","fields":[{"id":"maxResolution","type":"select","label":"Max","value":"1080p",
            "options":[{"value":"2160p","label":"4K"},{"value":"1080p","label":"1080p"}]}]}]}
    """.trimIndent()

    @AfterTest fun reset() {
        AuraStoreDeveloper.available = false
        AuraStoreDeveloper.localPlugins = false
    }

    @Test fun localAddressesNeedTheDeveloperSwitch() {
        assertNull(storeUrl(manifestUrl, local = false))
        assertNull(storeUrl("https://127.0.0.1/manifest.json", local = false))
        assertNotNull(storeUrl(manifestUrl, local = true))
        assertNotNull(storeUrl("http://localhost:7010/m.json", local = true))
        assertNotNull(storeUrl("http://mac-mini.local/m.json", local = true))
        // The switch opens the home network only, never plain http to the internet.
        assertNull(storeUrl("http://plugin.example/manifest.json", local = true))
        assertNull(storeUrl("http://93.184.215.14/manifest.json", local = true))
        assertNotNull(storeUrl("https://plugin.example/manifest.json", local = true))
        // Without `available` (release builds) the switch has no effect.
        AuraStoreDeveloper.localPlugins = true
        assertFalse(AuraStoreDeveloper.localPlugins)
    }

    @Test fun localPluginWorksOnlyWhileSwitchIsOn() = runBlocking {
        AuraStoreDeveloper.available = true
        val prefs = MemoryPrefs()
        val requests = mutableListOf<String>()
        val fetch: suspend (String) -> String? = {
            requests += it
            """{"streams":[{"name":"TorBox 1080p","url":"http://192.168.1.20:7010/api/v1/debrid/playback/abc"},{"infoHash":"p2p"}]}"""
        }
        val store = AuraStore(prefs, fetch, stremioRelay = { "relay:$it" })
        assertNull(store.preview(manifestUrl, manifest))
        assertTrue(store.setLocal(true))
        val plugin = assertNotNull(store.preview(manifestUrl, manifest))
        assertTrue(plugin.local)
        assertEquals("http://192.168.1.20:7010/token/aura/settings", plugin.settingsUrl)
        assertTrue(store.install(plugin))
        assertEquals(listOf("relay:http://192.168.1.20:7010/api/v1/debrid/playback/abc"),
            store.sources("tmdb:movie:1", "tt1254207", null, null).map { it.url })
        assertEquals(listOf("http://192.168.1.20:7010/token/stream/movie/tt1254207.json"), requests)

        // Turned off: the plugin stays installed but is not asked.
        assertTrue(store.setLocal(false))
        val restored = AuraStore(prefs, fetch)
        assertEquals(1, restored.plugins.size)
        assertFalse(restored.supports("tmdb:movie:1"))
        assertTrue(restored.sources("tmdb:movie:1", "tt1254207", null, null).isEmpty())
        assertEquals(1, requests.size)
    }

    @Test fun readsAndSavesPluginSettings() = runBlocking {
        AuraStoreDeveloper.available = true
        val calls = mutableListOf<Triple<String, String, String?>>()
        val store = AuraStore(MemoryPrefs(), { null }, settingsCall = { method, url, body ->
            calls += Triple(method, url, body)
            if (method == "GET") settings
            else if (body!!.contains("bad")) """{"ok":false,"error":"Invalid key"}"""
            else """{"ok":true,"settings":${settings.replace("\"set\":false", "\"set\":true")}}"""
        })
        store.setLocal(true)
        val plugin = assertNotNull(store.preview(manifestUrl, manifest))
        val loaded = assertNotNull(store.loadSettings(plugin))
        assertEquals("Add a service", loaded.notice)
        assertEquals(listOf("key.torbox", "source.comet", "maxResolution"), loaded.sections.flatMap { s -> s.fields.map { it.id } })
        assertEquals(listOf("2160p" to "4K", "1080p" to "1080p"), loaded.sections[2].fields.single().options)

        val (saved, error) = store.saveSettings(plugin, mapOf("key.torbox" to "secret-key"))
        assertNull(error)
        assertTrue(assertNotNull(saved).sections[0].fields.single().set)
        assertEquals(Triple("PUT", "http://192.168.1.20:7010/token/aura/settings", """{"values":{"key.torbox":"secret-key"}}"""), calls.last())
        assertEquals(null to "Invalid key", store.saveSettings(plugin, mapOf("key.torbox" to "bad")))
    }
}
