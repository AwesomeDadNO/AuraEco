package no.aura.corelink

import kotlinx.coroutines.runBlocking
import no.aura.connect.storage.InMemorySecureStorage
import no.aura.os.v2.mediaserver.MediaHttp
import no.aura.os.v2.mediaserver.MediaRequest
import no.aura.os.v2.mediaserver.MediaResponse
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class CoreGuardRoutingTest {
    @Test
    fun ordinaryRequestsEventsAndSignedResourcesUseTheGuardedConnection() = runBlocking {
        val guard = GuardFixture()
        val client = client(guard)
        assertIs<CoreResult.Ok>(client.connectHello())
        assertIs<CoreResult.Ok>(client.profiles())
        assertIs<CoreResult.Ok>(client.homeAction("fixture", "off"))
        assertEquals(
            listOf("GET /api/auraconnect/hello", "GET /api/v1/profiles", "POST /api/v1/home/action"),
            guard.requests,
        )
        assertEquals(200, client.connectEvents {})
        assertEquals(200, client.remoteEvents {})
        assertEquals(200, client.homeEvents {})
        assertEquals(listOf("/api/auraconnect/stream?deviceId=fixture", "/api/v1/remote/stream", "/api/v1/home/events"), guard.streams)
        assertEquals("http://127.0.0.1:12345/guarded-photo", client.photoLink("/api/v1/photo-links/fixture/file?sig=test"))
        assertEquals(listOf("/api/v1/photo-links/fixture/file?sig=test"), guard.resources)
    }

    @Test
    fun failuresNeverSwitchToTheLegacyTransport() = runBlocking {
        val guard = GuardFixture(reject = true)
        val client = client(guard)
        assertEquals(0, assertIs<CoreResult.Error>(client.getSnapshot()).status)
        assertEquals(0, client.connectEvents {})
        assertEquals(426, assertIs<CoreResult.Error>(client.pair("https://core.example", "123456")).status)
        assertNull(client.photoLink("/api/v1/photo-links/fixture/file?sig=test"))
    }

    @Test
    fun aRememberedFingerprintIsRequiredForEveryRoute() = runBlocking {
        val guard = GuardFixture()
        val client = client(guard, pinned = false)
        assertEquals(403, assertIs<CoreResult.Error>(client.profiles()).status)
        assertEquals(403, client.remoteEvents {})
        assertNull(client.photoLink("/api/v1/photo-links/fixture/file?sig=test"))
        assertEquals(emptyList(), guard.requests)
    }

    @Test
    fun syncWritesKeepTheSelectedProfile() = runBlocking {
        val guard = GuardFixture()
        val client = client(guard)
        client.syncState("child")
        client.syncWatchlist("movie", "movie", true, "child")
        client.writeProfileArchive("child", "archive")
        client.readProfileArchive("child")
        assertEquals(listOf("child", "child", "child", "child"), guard.requestHeaders.map { it["X-Profile-ID"] })
    }

    private fun client(guard: GuardFixture, pinned: Boolean = true): AuraCoreClient {
        val vault = InMemorySecureStorage()
        val pinEntry = if (pinned) ""","pin":"$pin"""" else ""
        vault.put("pairing", """{"address":"https://core.example","token":"$token","server_id":"core"$pinEntry}""")
        val http = object : MediaHttp {
            override suspend fun send(request: MediaRequest): MediaResponse = error("Legacy HTTP was called.")
        }
        val events = object : CoreEventStream {
            override suspend fun read(url: String, headers: Map<String, String>, onEvent: suspend (CoreJson) -> Unit): Int =
                error("Legacy event transport was called.")
        }
        return AuraCoreClient(http, events, vault, { "fixture" }, "Fixture", "TV",
            trust = { _, _ -> }, guardedTransport = guard)
    }

    private class GuardFixture(private val reject: Boolean = false) : CoreGuardTransport {
        val requests = mutableListOf<String>()
        val requestHeaders = mutableListOf<Map<String, String>>()
        val streams = mutableListOf<String>()
        val resources = mutableListOf<String>()

        override suspend fun request(peer: CoreGuardTransport.Peer, token: String, method: String, path: String,
            headers: Map<String, String>, body: String?): MediaResponse {
            assertEquals(CoreGuardTransport.Peer("core", "https://core.example", pin), peer)
            assertEquals(CoreGuardRoutingTest.token, token)
            assertEquals(null, headers["Authorization"])
            requests += "$method $path"
            requestHeaders += headers
            if (reject) error("Guard transport unavailable.")
            return MediaResponse(200, """{"protocol":"AuraConnect/1.0","role":"core"}""")
        }

        override suspend fun events(peer: CoreGuardTransport.Peer, token: String, path: String,
            onEvent: suspend (CoreJson) -> Unit): Int {
            streams += path
            if (reject) error("Guard transport unavailable.")
            return 200
        }

        override fun signedMediaUrl(peer: CoreGuardTransport.Peer, token: String, path: String): String? {
            resources += path
            return if (reject) null else "http://127.0.0.1:12345/guarded-photo"
        }
    }

    private companion object {
        const val token = "ac_fixture_token_12345"
        val pin = "A".repeat(43) + "="
    }
}
