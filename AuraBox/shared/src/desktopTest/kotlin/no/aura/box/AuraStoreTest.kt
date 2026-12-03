package no.aura.box.jvm

import no.aura.box.AuraIptvId
import no.aura.box.AuraIptvManifest
import no.aura.box.AuraIptvUrl
import no.aura.box.AuraHomeId
import no.aura.box.AuraHomeManifest
import no.aura.box.AuraHomeUrl
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import java.net.InetAddress

class AuraStoreTest {
    private class MemoryPrefs : JvmPrefs {
        private val values = mutableMapOf<String, String>()
        override fun getString(key: String) = values[key]
        override fun putString(key: String, value: String?): Boolean {
            if (value == null) values.remove(key) else values[key] = value
            return true
        }
    }

    private val manifest = """
        {"schemaVersion":1,"id":"org.example.films","version":"1.0.0","name":"Films",
        "publisher":"Example","description":"Open films","capabilities":{"streams":{
        "path":"/v1/streams","mediaTypes":["episode"],"idNamespaces":["tmdb"],
        "mediaOrigins":["https://media.example"]}}}
    """.trimIndent()
    private val manifestUrl = "https://plugin.example/manifest.json"

    @Test fun persistsApprovedPluginAndFiltersStreams() = runBlocking {
        val prefs = MemoryPrefs()
        val requests = mutableListOf<String>()
        val fetch: suspend (String) -> String? = {
            requests += it
            """
            {"streams":[
              {"id":"1","label":"HD","contentType":"video/mp4","url":"https://media.example/test.mp4"},
              {"id":"2","label":"Other host","contentType":"video/mp4","url":"https://other.example/test.mp4"},
              {"id":"3","label":"Other format","contentType":"application/x-mpegURL","url":"https://media.example/test.m3u8"}
            ]}
            """.trimIndent()
        }
        val store = AuraStore(prefs, fetch, relay = { "relay:$it" })
        val candidate = assertNotNull(store.preview(manifestUrl, manifest))
        assertFalse(store.available)
        assertTrue(store.install(candidate))
        val restored = AuraStore(prefs, fetch, relay = { "relay:$it" })
        assertTrue(restored.available)
        assertTrue(restored.supports("tmdb:tv:12"))
        assertFalse(restored.supports("tmdb:movie:12"))
        assertTrue(restored.sources("tmdb:movie:12", null, null, null).isEmpty())
        assertTrue(restored.sources("tmdb:tv:12", null, 1, null).isEmpty())
        val sources = restored.sources("tmdb:tv:12", "tt123", 1, 2)
        assertEquals(listOf("relay:https://media.example/test.mp4"), sources.map { it.url })
        assertEquals(listOf("https://plugin.example/v1/streams?type=episode&tmdbId=12&season=1&episode=2"), requests)
        assertTrue(restored.remove(candidate))
        assertFalse(AuraStore(prefs, fetch).available)
    }

    @Test fun resolvesStremioMovieAndEpisodeSourcesAfterImport() = runBlocking {
        val prefs = MemoryPrefs()
        val requests = mutableListOf<String>()
        val stremioManifest = """
            {"id":"test.stremio","name":"My add-on","version":"1.2.3",
             "resources":[{"name":"stream","types":["movie","series"],"idPrefixes":["tt"]}]}
        """.trimIndent()
        val fetch: suspend (String) -> String? = {
            requests += it
            """
                {"streams":[
                   {"title":"Demo","url":"https://media.example/video.mkv"},
                   {"url":"http://internal.example/video.mp4"},
                   {"url":"https://media.example/auth.mp4","behaviorHints":{"proxyHeaders":{"request":{}}}},
                   {"infoHash":"test-only"}
                ]}
            """.trimIndent()
        }
        val store = AuraStore(prefs, fetch, stremioRelay = { "stremio:$it" })
        val plugin = assertNotNull(store.preview("stremio://plugin.example/config/manifest.json", stremioManifest))
        assertTrue(plugin.usesStremio)
        assertTrue(store.install(plugin))
        assertTrue(store.sources("tmdb:movie:12", null, null, null).isEmpty())
        assertEquals("stremio:https://media.example/video.mkv", store.sources("tmdb:movie:12", "tt123", null, null).single().url)
        assertEquals("Demo", store.sources("tmdb:tv:34", "tt456", 1, 2).single().label)
        assertEquals(listOf(
            "https://plugin.example/config/stream/movie/tt123.json",
            "https://plugin.example/config/stream/series/tt456:1:2.json",
        ), requests)
    }

    @Test fun switchedOffPluginStaysInstalledButIsNotAsked() = runBlocking {
        val prefs = MemoryPrefs()
        val requests = mutableListOf<String>()
        val fetch: suspend (String) -> String? = {
            requests += it
            """{"streams":[{"id":"1","label":"HD","contentType":"video/mp4","url":"https://media.example/test.mp4"}]}"""
        }
        val store = AuraStore(prefs, fetch, relay = { it })
        val plugin = assertNotNull(store.preview(manifestUrl, manifest))
        assertTrue(store.install(plugin))
        assertTrue(store.setEnabled(plugin, false))
        // Off survives a restart; the plugin is still installed but neither offered nor asked.
        val restored = AuraStore(prefs, fetch, relay = { it })
        val again = restored.plugins.single()
        assertFalse(restored.isEnabled(again))
        assertFalse(restored.supports("tmdb:tv:12"))
        assertTrue(restored.sources("tmdb:tv:12", null, 1, 2).isEmpty())
        assertTrue(requests.isEmpty())
        assertTrue(restored.setEnabled(again, true))
        assertEquals(1, restored.sources("tmdb:tv:12", null, 1, 2).size)
        // Removing and installing again starts switched on.
        assertTrue(restored.setEnabled(again, false))
        assertTrue(restored.remove(again))
        assertTrue(restored.install(again))
        assertTrue(restored.isEnabled(again))
        // The demo has its own switch.
        assertTrue(restored.setDemo(true))
        assertTrue(restored.setDemoEnabled(false))
        assertTrue(restored.sources("tmdb:movie:10378", null, null, null).none { it.label == "Big Buck Bunny" })
    }

    @Test fun acceptsOnlyPublicNetworkAddresses() {
        listOf("127.0.0.1", "10.0.0.1", "100.64.0.1", "169.254.169.254", "::1", "::ffff:192.168.1.1", "2002:c0a8:101::").forEach {
            assertFalse(publicStoreAddress(InetAddress.getByName(it)), it)
        }
        assertTrue(publicStoreAddress(InetAddress.getByName("93.184.215.14")))
        assertTrue(publicStoreAddress(InetAddress.getByName("2606:4700::1111")))
    }

    @Test fun rejectsInvalidManifestAndPreventsOfficialImpersonation() = runBlocking {
        val store = AuraStore(MemoryPrefs(), { null })
        assertNull(store.preview("http://plugin.example/manifest.json", manifest))
        assertNull(store.preview("https://127.0.0.1/manifest.json", manifest))
        assertNull(store.preview(manifestUrl, manifest.replace("/v1/streams", "//other.example/api")))
        assertNull(store.preview(manifestUrl, manifest.replace("https://media.example", "https://media.example/files")))
        val claimed = assertNotNull(store.preview(manifestUrl, manifest.replace("org.example.films", StoreDemo.id)))
        assertFalse(store.install(claimed))
        assertTrue(store.setDemo(true))
        assertTrue(store.available)
        assertEquals(listOf("Big Buck Bunny"), store.sources("tmdb:movie:10378", null, null, null).map { it.label })
    }

    @Test fun installedIptvAddsLivePageWithoutClaimingMovies() = runBlocking {
        val prefs = MemoryPrefs()
        val store = AuraStore(prefs, { null })
        val plugin = assertNotNull(store.preview(AuraIptvUrl, AuraIptvManifest))
        assertFalse(store.supports("tmdb:movie:12"))
        assertTrue(store.pages.isEmpty())
        assertTrue(store.install(plugin))
        assertEquals(AuraIptvId, store.pages.single().key)
        assertFalse(store.supports("tmdb:movie:12"))
        val restored = AuraStore(prefs, { null })
        assertEquals("Live TV", restored.pages.single().title)
        assertTrue(restored.remove(plugin))
        assertTrue(restored.pages.isEmpty())
        assertNull(store.preview("https://example.org/manifest.json", AuraIptvManifest))
    }

    @Test fun auraHomeIsAnOfficialPluginWithItsOwnPage() = runBlocking {
        val prefs = MemoryPrefs()
        val store = AuraStore(prefs, { null })
        val plugin = assertNotNull(store.preview(AuraHomeUrl, AuraHomeManifest))
        assertTrue(store.install(plugin))
        assertTrue(store.active(AuraHomeId))
        val page = store.pages.single()
        assertEquals(AuraHomeId, page.key)
        assertEquals("Smart home", page.title)
        assertNull(page.endpoint, "AuraBox draws the smart home page itself")
        assertFalse(store.supports("tmdb:movie:12"))
        assertTrue(store.setEnabled(plugin, false))
        assertFalse(store.active(AuraHomeId))
        assertTrue(store.pages.isEmpty())
        // Only the official address may claim AuraHome's id.
        assertNull(store.preview("https://example.org/manifest.json", AuraHomeManifest))
        // Its doorbell setting is kept per profile.
        val settings = AuraHomeProfileSettings(prefs)
        assertTrue(settings.doorbell)
        assertNotNull(settings.save(mapOf("home.doorbell" to false)).first)
        assertFalse(AuraHomeProfileSettings(prefs).doorbell)
    }

    @Test fun pluginPageOnlyRendersValidatedSameOriginContent() = runBlocking {
        val store = AuraStore(MemoryPrefs(), { null })
        val doc = """{"id":"test.guide","name":"Guide","version":"1.0.0","aura":{"page":{
            "enabled":true,"route":"trailers","title":"Trailers","icon":"Movie","layout":"catalog_rows",
            "path":"/guide/trailers","order":50}}}"""
        val plugin = assertNotNull(store.preview(manifestUrl, doc))
        assertTrue(store.install(plugin))
        assertEquals("https://plugin.example/guide/trailers", store.pages.single().endpoint)
        assertNull(store.preview(manifestUrl, doc.replace("/guide/trailers", "//other.example/guide")))
        assertNull(store.preview(manifestUrl, doc.replace("/guide/trailers", "/guide/../secret")))
    }


    @Test fun customManifestUrlAndTmdbIdResolveFromThePluginDirectory() = runBlocking {
        val requests = mutableListOf<String>()
        val base = "https://plugin.example/setup/"
        val manifest = """{"id":"test.tmdb","name":"TMDB source","version":"1.0.0",
            "resources":[{"name":"stream","types":["movie"],"idPrefixes":["tmdb:"]}]}"""
        val store = AuraStore(MemoryPrefs(), {
            requests += it
            when (it) {
                base + "manifest.json" -> manifest
                base + "stream/movie/tmdb:12.json" -> """{"streams":[{"url":"https://media.example/video.mp4"}]}"""
                else -> null
            }
        })
        assertTrue(store.install(assertNotNull(store.preview(base))))
        assertEquals("https://media.example/video.mp4", store.sources("tmdb:movie:12", null, null, null).single().url)
        assertEquals(listOf(base, base + "manifest.json", base + "stream/movie/tmdb:12.json"), requests)
    }

}
