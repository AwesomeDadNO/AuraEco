package no.aura.box.jvm

import kotlinx.coroutines.runBlocking
import no.aura.compat.Http
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class StreamProxyTest {
    @Test fun servesOnlyRegisteredTargetsOnLoopback() = runBlocking {
        val proxy = StreamProxy()
        val url = proxy.serve("http://127.0.0.1:9/never", emptyMap())
        assertTrue(url.startsWith("http://127.0.0.1:"))
        val unknown = url.substringBeforeLast('/') + "/not-registered"
        assertEquals(404, Http.send("GET", unknown).code)
    }
}
