package no.aura.launcher

import kotlinx.coroutines.runBlocking
import no.aura.corelink.*
import no.aura.cortex.AuraGuard
import no.aura.os.v2.mediaserver.MediaHttp
import no.aura.os.v2.mediaserver.MediaRequest
import no.aura.os.v2.mediaserver.MediaResponse
import kotlin.test.*

class AuraCoreLinkTest {
    @Test
    fun pairingConfirmsServerAndPersistsCredentialsForDeviceRoutes() = runBlocking {
        val vault = AuraGuard.InMemoryStorage()
        val requests = mutableListOf<MediaRequest>()
        val token = "ac_test_token_for_aura_core"
        val client = AuraCoreClient(object : MediaHttp {
            override suspend fun send(request: MediaRequest): MediaResponse {
                requests += request
                val path = request.url.substringAfter("/api/v1")
                return when (path) {
                    "/link/info" -> MediaResponse(200, """{"server_id":"core-one","server_name":"Home","type":"CORE","api":1}""")
                    "/link/claim" -> MediaResponse(200, """{"token":"$token","server":{"server_id":"core-one","type":"CORE"}}""")
                    "/link/me" -> MediaResponse(200, """{"device":{"id":"tv-one"}}""")
                    "/profiles/retired" -> MediaResponse(409, """{"error":"Profilen er fjernet. Oppdater AuraSync-profiler."}""")
                    "/sync/state" -> MediaResponse(409, """{"error":"retired_profile","canonical_profile_id":"kept"}""")
                    else -> MediaResponse(200, "{}")
                }
            }
        }, object : CoreEventStream {
            override suspend fun read(url: String, headers: Map<String, String>, onEvent: suspend (CoreJson) -> Unit): Int {
                assertEquals("http://192.168.1.20:8989/api/v1/remote/stream", url)
                assertEquals("Bearer $token", headers["Authorization"])
                return 200
            }
        }, vault, { "tv-one" }, "AuraBox TV", "TV")
        assertIs<CoreResult.Ok>(client.pair("http://192.168.1.20:8989", "000123"))
        assertEquals("core-one", client.server?.id)
        assertEquals(listOf("GET", "POST", "GET"), requests.map { it.method })
        assertTrue(requests.take(2).all { "Authorization" !in it.headers })
        assertEquals("000123", parseCoreJson(requests[1].jsonBody)?.get("code"))
        assertEquals("Bearer $token", requests.last().headers["Authorization"])
        assertIs<CoreResult.Ok>(client.syncProgress("tmdb:tv:123:s2e4", "tv", "Example", 2, 4, 5_000, 20_000, "PAUSED"))
        assertTrue(requests.last().url.endsWith("/sync/progress"))
        assertEquals("tmdb:tv:123:s2e4", parseCoreJson(requests.last().jsonBody)?.get("media_id"))
        val profileConflict = assertIs<CoreResult.Error>(client.saveProfile("retired", mapOf("name" to "Former profile")))
        assertEquals(409, profileConflict.status)
        assertEquals("AuraCore har slått sammen eller slettet denne profilen. Oppdater AuraSync-profiler på enheten.",
            profileConflict.description)
        assertEquals(profileConflict, client.syncState("retired"))
        assertEquals(200, client.remoteEvents {})
        assertTrue(client.forget())
        assertNull(vault.get("pairing"))
        assertNull(client.server)
        assertIs<CoreResult.Error>(client.identity())
        Unit
    }

    @Test
    fun discoveryDistinguishesCoreFromAmc() {
        assertNotNull(coreDiscovery("AURA-HERE|1|core|Living room|CORE|8989", "192.168.1.20"))
        assertNull(coreDiscovery("AURA-HERE|1|amc|Living room|SERVER|8484", "192.168.1.20"))
    }
}
