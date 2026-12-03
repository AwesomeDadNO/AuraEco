package no.aura.box.jvm

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class AuraStoreAddressTest {
    @Test fun acceptsPublicHttpsManifestUrls() {
        assertEquals("https://plugins.example.com/manifest.json",
            publicPluginUrl("stremio://plugins.example.com/manifest.json", acceptStremio = true).toString())
        assertNull(publicPluginUrl("stremio://plugins.example.com/manifest.json"))
        assertNull(publicPluginUrl("http://plugins.example.com/manifest.json"))
        assertNull(publicPluginUrl("https://plugins.local/manifest.json"))
    }

    @Test fun followsOnlySameOriginRedirects() {
        val manifest = assertNotNull(publicPluginUrl("https://plugins.example.com/addon/manifest.json"))
        assertEquals("https://plugins.example.com/addon/latest.json",
            publicPluginRedirect(manifest, "latest.json").toString())
        assertEquals("https://plugins.example.com/v2/manifest.json",
            publicPluginRedirect(manifest, "/v2/manifest.json").toString())
        assertNull(publicPluginRedirect(manifest, "https://other.example.com/manifest.json"))
        assertNull(publicPluginRedirect(manifest, "https://plugins.example.com:8443/manifest.json"))
        assertNull(publicPluginRedirect(manifest, "http://plugins.example.com/manifest.json"))
    }
}
