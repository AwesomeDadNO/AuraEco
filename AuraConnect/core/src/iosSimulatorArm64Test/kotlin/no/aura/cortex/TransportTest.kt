package no.aura.cortex

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class TransportTest {
    @Test fun requestAndAnswerOverTcp() = runBlocking {
        val t = KtorTransport(47391) { 1_000_000 }
        t.setIncomingHandler { _, message, reply -> reply("echo:$message") }
        t.open()
        val (host, port) = assertNotNull(t.localEndpoint(), "no LAN address to listen on")
        val answer = CompletableDeferred<String?>()
        t.send(AuraGuard.withPort(host, port), "hei ✓") { answer.complete(it) }
        assertEquals("echo:hei ✓", withTimeout(10_000) { answer.await() })
        val big = "x".repeat(200_000)
        val second = CompletableDeferred<String?>()
        t.send(AuraGuard.withPort(host, port), big) { second.complete(it) }
        assertEquals("echo:$big", withTimeout(10_000) { second.await() })
        t.close()
    }
}
