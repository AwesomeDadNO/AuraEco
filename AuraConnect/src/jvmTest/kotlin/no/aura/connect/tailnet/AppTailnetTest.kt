package no.aura.connect.tailnet

import kotlinx.serialization.json.Json
import kotlinx.coroutines.runBlocking
import java.net.URL
import java.nio.file.Files
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AppTailnetTest {
    @Test
    fun acceptsOnlyTailnetTargets() {
        assertEquals("https://core.test.ts.net", AppTailnet.address("https://core.test.ts.net/"))
        assertEquals("http://100.64.1.2:8989", AppTailnet.address("http://100.64.1.2:8989"))
        assertNull(AppTailnet.address("https://evil.example"))
        assertNull(AppTailnet.address("https://user@core.test.ts.net"))
        assertNull(AppTailnet.address("https://core.test.ts.net/api"))
    }

    @Test
    fun validatesCapabilityAndExactlyTheRequestedTcpPorts() {
        val capability = "http://127.0.0.1:5678/" + "a".repeat(48)
        val doc = Json.parseToJsonElement("""{"version":2,"base":"$capability","tcp_routes":{"9443":"127.0.0.1:9876"}}""").jsonObject
        assertEquals(capability to mapOf(9443 to "127.0.0.1:9876"), AppTailnet.parseRoute(doc, setOf(9443)))
        assertNull(AppTailnet.parseRoute(doc, emptySet()))
        assertNull(AppTailnet.parseRoute(doc, setOf(9444)))
    }

    @Test
    fun manualRetryRepeatsRejectedEnrollmentAndShowsTagError() = runBlocking {
        val node = AppTailnet({ java.io.File("unused") }, java.io.File("unused"), { null }, { _, _ -> })
        val info = Json.parseToJsonElement("""{"tailscale_available":true,"tailscale_url":"https://core.test.ts.net"}""").jsonObject
        var calls = 0
        val reject: suspend () -> AppTailnet.Reply = {
            calls++
            AppTailnet.Reply(502, """{"error":"requested tags [tag:auraamp] are invalid or not permitted"}""")
        }
        node.refresh("core", "https://core.home", { info }, reject)
        node.refresh("core", "https://core.home", { info }, reject)
        assertEquals(1, calls)
        node.refresh("core", "https://core.home", { info }, reject, manual = true)
        assertEquals(2, calls)
        assertEquals("Tailscale rejected tag:auraamp. Allow this tag for AuraCore's OAuth client.", node.status.value)
    }

    @Test
    fun startsOwnNodeAndScopesItsRoutesToThePairedOrigin() = runBlocking {
        if (System.getProperty("os.name").startsWith("Windows")) return@runBlocking
        val root = Files.createTempDirectory("amp-tailnet-test").toFile()
        val helper = root.resolve("helper")
        val capability = "http://127.0.0.1:5678/" + "a".repeat(48)
        helper.writeText("""#!/bin/sh
            |IFS= read -r config
            |echo '{"version":2,"base":"$capability","tcp_routes":{"9443":"127.0.0.1:9876"}}'
            |while IFS= read -r update; do :; done
            |""".trimMargin())
        check(helper.setExecutable(true))
        val settings = mutableMapOf<String, String>()
        val node = AppTailnet({ helper }, root.resolve("state"), settings::get, { key, value ->
            if (value == null) settings.remove(key) else settings[key] = value
        })
        val origin = "https://core.home:8990"
        val security = """{"tailscale_available":true,"tailscale_url":"https://core.test.ts.net","guard_device_port":9443}"""
        val offer = """{"address":"https://core.test.ts.net","tag":"tag:auraamp","hostname":"amp-test","auth_key":"tskey-auth-test_only_fixture"}"""
        try {
            node.refresh("core-1", origin,
                { Json.parseToJsonElement(security).jsonObject },
                { AppTailnet.Reply(200, offer) })
            assertEquals("Connected", node.status.value)
            assertEquals("127.0.0.1:9876", node.dial(origin, 9443))
            assertEquals("$capability/api/library", node.api(URL("$origin/api/library"))?.toString())
            assertNull(node.api(URL("https://elsewhere.test:8990/api/library")))
            assertNull(node.api(URL("$origin/admin")))
            assertNull(settings.values.firstOrNull { it.startsWith("tskey-") })
            node.refresh("core-1", origin, { Json.parseToJsonElement("""{"tailscale_blocked":true}""").jsonObject }, { error("No join expected") })
            assertEquals("Blocked by AuraCore", node.status.value)
            assertNull(node.dial(origin, 9443))
        } finally {
            node.pause()
            root.deleteRecursively()
        }
        Unit
    }
}
