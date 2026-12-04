package no.aura.corelink

import kotlinx.coroutines.runBlocking
import no.aura.connect.storage.InMemorySecureStorage
import no.aura.os.v2.mediaserver.MediaHttp
import no.aura.os.v2.mediaserver.MediaRequest
import no.aura.os.v2.mediaserver.MediaResponse
import kotlin.test.*

class CoreMediaTest {
    @Test fun signedStreamsUseThePairedRouteAndMatchByTmdbId() = runBlocking {
        val calls = mutableListOf<MediaRequest>()
        val client = client(calls) { request ->
            when (request.url.substringAfter("/api/v1")) {
                "/media/search?q=Heat%20%26%20Ice" -> """{"movies":[{"id":"movie1","title":"Heat & Ice","tmdb_id":12,"poster_url":"https://untrusted.invalid/poster"},{"id":"movie2","title":"Heat & Ice","tmdb_id":17}]}"""
                "/media/movies/movie1" -> """{"files":[{"title":"Heat & Ice","quality":"1080p","height":1080,"stream_url":"/api/v1/media/stream/file1?sig=test"},{"title":"Unsafe","stream_url":"/api/v1/media/stream/%2e%2e"}],"extras":[{"title":"Extra","stream_url":"/api/v1/media/stream/extra1?sig=test"}]}"""
                else -> null
            }
        }
        val media = CoreMedia(client)
        val item = assertNotNull(media.match("Heat & Ice", 12, false))
        assertNull(item.artwork)
        assertEquals("https://routed.example/api/v1/media/stream/file1?sig=test", media.files(item)?.single()?.url)
        assertEquals(2, media.files(item, includeExtras = true)?.size)
        assertTrue(calls.all { it.headers["Authorization"] == "Bearer ac_fixture_token_12345" })
    }

    @Test fun homeModeSendsTheApiOptionField() = runBlocking {
        val calls = mutableListOf<MediaRequest>()
        val client = client(calls) { """{"ok":true}""" }
        assertIs<CoreResult.Ok>(client.homeAction("gree:unit", "mode", option = "heat"))
        val request = calls.single()
        assertTrue(request.url.endsWith("/api/v1/home/action"))
        assertEquals(mapOf("entity_id" to "gree:unit", "action" to "mode", "option" to "heat"), parseCoreJson(request.jsonBody))
    }

    private fun client(calls: MutableList<MediaRequest>, respond: (MediaRequest) -> String?): AuraCoreClient {
        val vault = InMemorySecureStorage()
        vault.put("pairing", """{"address":"https://core.example","token":"ac_fixture_token_12345","server_id":"fixture","server_name":"Fixture"}""")
        val http = object : MediaHttp {
            override suspend fun send(request: MediaRequest): MediaResponse {
                calls += request
                val body = respond(request)
                return MediaResponse(if (body == null) 404 else 200, body)
            }
        }
        val events = object : CoreEventStream {
            override suspend fun read(url: String, headers: Map<String, String>, onEvent: suspend (CoreJson) -> Unit) = 200
        }
        return AuraCoreClient(http, events, vault, { "device" }, "Test", "TV", route = { "https://routed.example" })
    }
}

