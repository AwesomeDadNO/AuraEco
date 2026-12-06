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
    private fun fakeHelper(dir: File, answer: String = base): File = File(dir, "fake-helper").apply {
        writeText("""
            #!/bin/sh
            read line
            echo "${'$'}line" > "${dir.absolutePath}/config.json"
            case "${'$'}line" in *badbadbad*) exit 1 ;; esac
            echo '$answer'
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
        assertEquals("tskey-auth-badbadbad",vault.get("auth-key"))
        assertFalse(TailnetHelper({ null }, File(dir, "x"), Vault(), "AuraBox").available)
    }
    @Test fun guardRoutesUseOnlyAdvertisedLoopbackPortsForThisCore() = runBlocking {
        val dir = createTempDirectory("tailnet-guard").toFile()
        val vault = Vault()
        val answer = """{"version":2,"base":"$base","tcp_routes":{"9443":"127.0.0.1:4567"}}"""
        val helper = TailnetHelper({ fakeHelper(dir, answer) }, File(dir,"state"),vault,"AuraBox")
        assertTrue(helper.setGuardPorts(setOf(9443)))
        assertTrue(helper.join("https://core.tail1234.ts.net","tskey-auth-testtesttest","https://192.168.10.90:8990"))
        assertEquals("127.0.0.1:4567",helper.guardRoute("https://192.168.10.90:8990",9443))
        assertNull(helper.guardRoute("https://192.168.10.91:8990",9443))
        assertNull(helper.guardRoute("https://192.168.10.90:8990",9444))
        assertFalse(helper.setGuardPorts(setOf(80)))
        helper.forget()
        assertNull(helper.guardRoute("https://192.168.10.90:8990",9443))
    }

    @Test fun failedJoinKeepsPendingKeyForResume()=runBlocking {
        val dir=createTempDirectory("tailnet-resume").toFile()
        val vault=Vault()
        val helper=TailnetHelper({fakeHelper(dir)},File(dir,"state"),vault,"AuraBox")
        assertFalse(helper.join("https://core.tail1234.ts.net","tskey-auth-badbadbad","http://192.168.10.67:8989"))
        assertEquals("tskey-auth-badbadbad",vault.get("auth-key"))
    }
    @Test fun guardCanUseLegacyHttpHomeMappingWithoutChangingTlsOrigin()=runBlocking {
        val dir=createTempDirectory("tailnet-migrate").toFile()
        val answer="""{"version":2,"base":"$base","tcp_routes":{"9443":"127.0.0.1:4567"}}"""
        val helper=TailnetHelper({fakeHelper(dir,answer)},File(dir,"state"),Vault(),"AuraBox")
        helper.setGuardPorts(setOf(9443))
        assertTrue(helper.join("https://core.tail1234.ts.net","tskey-auth-testtesttest","http://192.168.10.67:8989"))
        assertEquals("127.0.0.1:4567",helper.guardRoute("https://192.168.10.67:8990",9443))
        assertNull(helper.guardRoute("https://192.168.10.68:8990",9443))
        helper.forget()
    }

    @Test fun legacyRegistrationWithoutCredentialsCanRequestANewGrant()=runBlocking {
        val dir=createTempDirectory("tailnet-repair").toFile()
        val vault=Vault().apply {put("address","https://core.tail1234.ts.net")}
        val helper=TailnetHelper({fakeHelper(dir,"""{"version":2,"error":"needs_login"}""")},File(dir,"state"),vault,"AuraBox")
        helper.start()
        assertTrue(helper.requiresEnrollment)
        assertNull(helper.connectedAddress)
    }

    @Test fun networkChangeRestartsSavedIdentityWithoutEnrollment()=runBlocking {
        val dir=createTempDirectory("tailnet-handover").toFile()
        val vault=Vault()
        val helper=TailnetHelper({fakeHelper(dir)},File(dir,"state"),vault,"AuraBox")
        assertTrue(helper.join("https://core.tail1234.ts.net","tskey-auth-testtesttest",null))
        val identity=File(dir,"state/identity-marker").apply {writeText("existing-identity")}
        helper.networkChanged()
        assertEquals("https://core.tail1234.ts.net",helper.connectedAddress)
        assertFalse(helper.requiresEnrollment)
        assertNull(vault.get("auth-key"))
        assertTrue(File(dir,"config.json").readText().contains("\"AuthKey\":\"\""))
        assertEquals("existing-identity",identity.readText())
        helper.forget()
    }

    @Test fun httpsAddressChangesKeepIdentityAndRejectAnotherCore()=runBlocking {
        val dir=createTempDirectory("tailnet-https").toFile()
        val helper=TailnetHelper({fakeHelper(dir)},File(dir,"state"),Vault(),"AuraBox")
        assertTrue(helper.join("http://core.tail1234.ts.net","tskey-auth-testtesttest","https://192.168.10.90:8990"))
        assertTrue(helper.updateAddress("https://core.tail1234.ts.net"))
        assertEquals("https://core.tail1234.ts.net",helper.savedAddress)
        assertEquals(base,helper.route("https://core.tail1234.ts.net"))
        assertFalse(helper.requiresEnrollment)
        assertFalse(helper.updateAddress("https://different.tail1234.ts.net"))
        helper.forget()
    }

}
