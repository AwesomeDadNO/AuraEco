package no.aura.box.desktop

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assume.assumeTrue
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class DesktopAuraGuardHelloTest {
    @Test
    fun checksTheOrdinaryCoreWithItsPinnedKey() = runBlocking {
        val tokenFile = System.getenv("AURA_GUARD_PILOT_TEST_TOKEN_FILE")
        assumeTrue("requires an isolated AuraCore pilot", tokenFile != null)
        val pin = assertNotNull(System.getenv("AURA_GUARD_PILOT_TEST_PIN"))
        val token = File(assertNotNull(tokenFile)).readText()
        val hello = assertNotNull(DesktopAuraGuardHello.configured())
        val response = assertNotNull(hello(token, pin))
        val data = Json.parseToJsonElement(response).jsonObject
        assertEquals("AuraConnect/1.0", data["protocol"]?.jsonPrimitive?.content)
        assertEquals("core", data["role"]?.jsonPrimitive?.content)
        assertNull(hello(token, "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="))
        assertNull(hello("invalid-token", pin))
    }
}
