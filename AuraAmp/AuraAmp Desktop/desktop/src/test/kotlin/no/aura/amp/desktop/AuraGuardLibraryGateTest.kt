package no.aura.amp.desktop

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import no.aura.amp.desktop.core.DesktopAuraCoreRepository
import no.aura.connect.storage.InMemorySecureStorage
import org.junit.Assume.assumeTrue
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AuraGuardLibraryGateTest {
    @Test
    fun guardPreferenceDefaultsToOnAndSurvivesRestart() = runBlocking {
        val storage = InMemorySecureStorage()
        val first = DesktopAuraCoreRepository(storage)
        assertTrue(first.connectionInfo.value.guardWanted)
        assertTrue(!first.connectionInfo.value.guardActive)
        assertTrue(first.setAuraGuardWanted(false))
        val restarted = DesktopAuraCoreRepository(storage)
        assertTrue(!restarted.connectionInfo.value.guardWanted)
        assertTrue(restarted.setAuraGuardWanted(true))
        assertTrue(DesktopAuraCoreRepository(storage).connectionInfo.value.guardWanted)
    }

    @Test
    fun rejectedPilotDoesNotContactLegacyLibraryEndpoints() = runBlocking {
        val requests = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            requests.incrementAndGet()
            exchange.sendResponseHeaders(404, -1)
            exchange.close()
        }
        server.start()
        try {
            val storage = InMemorySecureStorage().apply {
                put("auracore.serverUrl", "http://127.0.0.1:${server.address.port}")
                put("auracore.token", "test-only-token")
                put("auracore.tlsPin", "BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB=")
            }
            val repository = DesktopAuraCoreRepository(storage, guardedHello = { token, pin ->
                assertEquals("test-only-token", token)
                assertTrue(pin.startsWith("B"))
                null
            })
            assertTrue(repository.loadLibrary().isFailure)
            assertEquals(0, requests.get())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun bridgeChecksRealAuraCoreAndRejectsAnInvalidToken() = runBlocking {
        val tokenFile = System.getenv("AURA_GUARD_PILOT_TEST_TOKEN_FILE")
        assumeTrue("requires an isolated AuraCore pilot", tokenFile != null)
        val helper = assertNotNull(DesktopAuraGuardHello.configured())
        val pin = assertNotNull(System.getenv("AURA_GUARD_PILOT_TEST_PIN"))
        val token = File(assertNotNull(tokenFile)).readText()
        assertNotNull(helper(token, pin))
        assertNull(helper("invalid-token", pin))
    }
}
