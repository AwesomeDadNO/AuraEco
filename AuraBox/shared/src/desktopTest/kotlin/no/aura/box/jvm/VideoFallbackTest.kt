package no.aura.box.jvm

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VideoFallbackTest {
    @Test
    fun loadsUltraMaxOnlyWhenThePrimarySourcesAreExhausted() = runBlocking {
        var requests = 0
        val core = VideoSource("Primary", "AuraCore", "") { "primary" }
        val ultra = VideoSource("Reserve", "UltraMax", "") { "reserve" }
        val session = VideoSession("Film", listOf(core), fallback = { requests++; listOf(ultra) })

        assertEquals(core, session.sourceAt(0))
        assertEquals(0, requests)
        assertTrue(session.canTry(1))
        assertEquals(ultra, session.sourceAt(1))
        assertEquals(ultra, session.sourceAt(1))
        assertEquals(1, requests)
        assertFalse(session.canTry(2))
    }

    @Test
    fun asksAuraStoreOnlyAfterUltraMaxIsExhausted() = runBlocking {
        val ultra = VideoSource("Reserve", "UltraMax", "") { "reserve" }
        val plugin = VideoSource("Demo", "AuraStore", "") { "demo" }
        var pluginCalls = 0
        val session = VideoSession("Film", emptyList(), fallback = { listOf(ultra) },
            additionalFallback = { pluginCalls++; listOf(plugin) })
        assertEquals(ultra, session.sourceAt(0))
        assertEquals(0, pluginCalls)
        assertEquals(plugin, session.sourceAt(1))
        assertEquals(1, pluginCalls)
        assertFalse(session.canTry(2))
    }

    @Test
    fun triesUltraMaxImmediatelyIfThePrimaryProviderHasNoSources() = runBlocking {
        var requests = 0
        val session = VideoSession("Film", emptyList(), fallback = { requests++; emptyList() })
        assertTrue(session.canTry(0))
        assertNull(session.sourceAt(0))
        assertFalse(session.canTry(0))
        assertEquals(1, requests)
    }
}
