package no.aura.box.jvm

import kotlinx.coroutines.runBlocking
import no.aura.connect.storage.SecureStorage
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The built-in Tailscale's process handling, with a stand-in helper that speaks the same one-line protocol. */
class TailnetHelperTest {
    private class Vault : SecureStorage {
        val map = mutableMapOf<String, String>()
        override fun get(key: String) = map[key]
        override fun put(key: String, value: String) { map[key] = value }
        override fun remove(key: String) { map.remove(key) }
        override fun keys(): Set<String> = map.keys.toSet()
    }

    private val base = "http://127.0.0.1:4321/" + "ab".repeat(24)

    /** Saves the config line it was given and answers like aurabox-tailscale; fails when the key is "tskey-auth-badbadbad". */
    private fun fakeHelper(dir: File): File = File(dir, "fake-helper").apply {
        writeText("""
            #!/bin/sh
            read line
            echo "${'$'}line" > "${dir.absolutePath}/config.json"
            case "${'$'}line" in *badbadbad*) exit 1 ;; esac
            echo "$base"
            cat > /dev/null
        """.trimIndent() + "\n")
        setExecutable(true)
    }

    @Test fun joinsRoutesAndForgets() = runBlocking {
        val dir = createTempDirectory("tailnet").toFile()
        val vault = Vault()
        val helper = TailnetHelper({ fakeHelper(dir) }, File(dir, "state"), vault, "AuraBox TV", dns = { listOf("192.168.10.1") })
        assertTrue(helper.available)
        assertFalse(helper.configured)

        // Only tailnet addresses and real auth keys are accepted.
        assertFalse(helper.join("https://example.com", "tskey-auth-abcdefgh", null))
        assertFalse(helper.join("https://core.tail1234.ts.net", "not-a-key", null))

        assertTrue(helper.join("https://core.tail1234.ts.net/", "tskey-auth-kTEST1234", "http://192.168.10.67:8989", "aurabox-tv-abc123"))
        assertEquals("https://core.tail1234.ts.net", helper.connectedAddress)
        val sent = File(dir, "config.json").readText()
        // The machine name AuraCore assigned is used, so AuraCore's dashboard can match the device.
        assertTrue("\"AuthKey\":\"tskey-auth-kTEST1234\"" in sent && "\"Hostname\":\"aurabox-tv-abc123\"" in sent && "192.168.10.1" in sent, sent)
        // The one-time key is not kept once the device has joined.
        assertNull(vault.get("auth-key"))

        // AuraCore calls to its tailnet or home address go through the helper; other hosts do not.
        assertEquals(base, helper.route("https://core.tail1234.ts.net"))
        assertEquals(base, helper.route("http://192.168.10.67:8989/"))
        assertNull(helper.route("http://192.168.10.99:8989"))

        helper.forget()
        assertNull(helper.connectedAddress)
        assertFalse(helper.configured)
        assertNull(helper.route("https://core.tail1234.ts.net"))
    }

    @Test fun reportsAFailedJoin() = runBlocking {
        val dir = createTempDirectory("tailnet").toFile()
        val vault = Vault()
        val helper = TailnetHelper({ fakeHelper(dir) }, File(dir, "state"), vault, "AuraBox")
        assertFalse(helper.join("https://core.tail1234.ts.net", "tskey-auth-badbadbad", null))
        assertNull(helper.connectedAddress)
        assertNull(vault.get("auth-key"))
        assertFalse(TailnetHelper({ null }, File(dir, "x"), Vault(), "AuraBox").available)
    }
}
