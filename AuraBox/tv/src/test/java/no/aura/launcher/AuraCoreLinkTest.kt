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
    fun fallsBackFromTunnelAndFollowsANewAddress() = runBlocking {
        val vault = AuraGuard.InMemoryStorage()
        val token = "ac_test_token_for_aura_core"
        val relay = "http://127.0.0.1:4000/relay"
        val reachable = mutableSetOf("http://192.168.1.20:8989")
        var tunnel = false // Tailscale connected (route given)
        var tunnelWorks = true
        val hits = mutableListOf<String>()
        val client = AuraCoreClient(object : MediaHttp {
            override suspend fun send(request: MediaRequest): MediaResponse {
                val base = request.url.substringBefore("/api/v1")
                hits += base
                val up = if (base == relay) tunnelWorks else base in reachable
                if (!up) return MediaResponse(0, null)
                return when (request.url.substringAfter("/api/v1")) {
                    "/link/info" -> MediaResponse(200, """{"server_id":"core-one","server_name":"Home","type":"CORE","api":1}""")
                    "/link/claim" -> MediaResponse(200, """{"token":"$token","server":{"server_id":"core-one","type":"CORE"}}""")
                    else -> MediaResponse(200, """{"device":{"id":"tv-one"}}""")
                }
            }
        }, object : CoreEventStream {
            override suspend fun read(url: String, headers: Map<String, String>, onEvent: suspend (CoreJson) -> Unit) = 200
        }, vault, { "tv-one" }, "AuraBox TV", "TV",
            route = { base -> if (tunnel && base == "http://192.168.1.20:8989") relay else null },
            discover = { listOf(CoreDiscovery("Home", "http://192.168.1.77:8989")) })
        assertIs<CoreResult.Ok>(client.pair("http://192.168.1.20:8989", "000123"))
        // Tailscale counts as connected, but the tunnel does not answer: the home network is used.
        tunnel = true; tunnelWorks = false
        hits.clear()
        assertIs<CoreResult.Ok>(client.identity())
        assertEquals(listOf(relay, "http://192.168.1.20:8989"), hits)
        // Music and film stream addresses skip the dead tunnel too.
        assertEquals("http://192.168.1.20:8989", client.routedBase("http://192.168.1.20:8989"))
        // The machine got a new IP address: the same AuraCore is found again and the pairing follows it.
        tunnel = false
        reachable.clear(); reachable += "http://192.168.1.77:8989"
        assertIs<CoreResult.Ok>(client.identity())
        assertEquals("http://192.168.1.77:8989", client.server?.address)
        assertTrue(vault.get("pairing")!!.contains("192.168.1.77"))
        Unit
    }

    @Test
    fun followsOnlyTheSameServer() = runBlocking {
        val vault = AuraGuard.InMemoryStorage()
        val token = "ac_test_token_for_aura_core"
        var moved = false
        val client = AuraCoreClient(object : MediaHttp {
            override suspend fun send(request: MediaRequest): MediaResponse {
                val base = request.url.substringBefore("/api/v1")
                if (base == "http://192.168.1.20:8989" && moved) return MediaResponse(0, null)
                if (base == "http://192.168.1.50:8989") // another household's AuraCore
                    return MediaResponse(200, """{"server_id":"core-other","server_name":"Neighbour","type":"CORE","api":1}""")
                return when (request.url.substringAfter("/api/v1")) {
                    "/link/info" -> MediaResponse(200, """{"server_id":"core-one","server_name":"Home","type":"CORE","api":1}""")
                    "/link/claim" -> MediaResponse(200, """{"token":"$token","server":{"server_id":"core-one","type":"CORE"}}""")
                    else -> MediaResponse(200, """{"device":{"id":"tv-one"}}""")
                }
            }
        }, object : CoreEventStream {
            override suspend fun read(url: String, headers: Map<String, String>, onEvent: suspend (CoreJson) -> Unit) = 200
        }, vault, { "tv-one" }, "AuraBox TV", "TV",
            discover = { listOf(CoreDiscovery("Neighbour", "http://192.168.1.50:8989")) })
        assertIs<CoreResult.Ok>(client.pair("http://192.168.1.20:8989", "000123"))
        moved = true
        assertIs<CoreResult.Error>(client.identity())
        assertEquals("http://192.168.1.20:8989", client.server?.address)
        Unit
    }

    @Test
    fun pairsOverHttpsWithTheServersKeyAndKeepsIt() = runBlocking {
        val vault = AuraGuard.InMemoryStorage()
        val token = "ac_test_token_for_aura_core"
        val pin = "b4rQETbD7RVGbVCo+UZuRoYkjiorUoWLXJ+pKT10zSM="
        val otherPin = "47DEQpj8HBSa+/TImW+5JCeuQeRkm5NMpJWZG3hSuFU="
        val trusted = mutableListOf<String>()
        val reachable = mutableSetOf("http://192.168.1.20:8989", "https://192.168.1.20:8990")
        val pinAt = mutableMapOf<String, String>() // the key each address's AuraCore advertises
        var tunnel = false
        val requests = mutableListOf<MediaRequest>()
        fun make() = AuraCoreClient(object : MediaHttp {
            override suspend fun send(request: MediaRequest): MediaResponse {
                requests += request
                val base = request.url.substringBefore("/api/v1")
                if (base != "http://127.0.0.1:4000/relay" && base !in reachable) return MediaResponse(0, null)
                val key = pinAt[base] ?: pin
                return when (request.url.substringAfter("/api/v1")) {
                    "/link/info" -> MediaResponse(200, """{"server_id":"core-one","server_name":"Home","type":"CORE","api":1,"tls":{"port":8990,"pin":"$key"}}""")
                    "/link/claim" -> MediaResponse(200, """{"token":"$token","server":{"server_id":"core-one","type":"CORE"}}""")
                    else -> MediaResponse(200, """{"device":{"id":"tv-one"}}""")
                }
            }
        }, object : CoreEventStream {
            override suspend fun read(url: String, headers: Map<String, String>, onEvent: suspend (CoreJson) -> Unit) = 200
        }, vault, { "tv-one" }, "AuraBox TV", "TV",
            route = { base -> if (tunnel && base == "http://192.168.1.20:8989") "http://127.0.0.1:4000/relay" else null },
            discover = { listOf(CoreDiscovery("Home", "http://192.168.1.77:8989")) },
            trust = { trusted += it })
        val client = make()
        assertIs<CoreResult.Ok>(client.pair("http://192.168.1.20:8989", "000123"))
        // Only the first question goes in the clear; the code and the token travel encrypted, to the key it gave.
        assertEquals(listOf("http://192.168.1.20:8989", "https://192.168.1.20:8990", "https://192.168.1.20:8990", "https://192.168.1.20:8990"),
            requests.map { it.url.substringBefore("/api/v1") })
        assertEquals(listOf(pin), trusted)
        assertEquals("https://192.168.1.20:8990", client.server?.address)
        assertEquals("https://192.168.1.20:8990/api/v1/media/video/x1?sig=a", client.mediaUrl("/api/v1/media/video/x1?sig=a", "video"))
        // After a restart the key is trusted again from the saved pairing.
        trusted.clear(); client.reloadPairing()
        assertEquals(listOf(pin), trusted)
        // Away from home, Tailscale still knows the server by its plain address.
        tunnel = true; requests.clear()
        assertIs<CoreResult.Ok>(client.identity())
        assertEquals("http://127.0.0.1:4000/relay", requests.single().url.substringBefore("/api/v1"))
        tunnel = false
        // New IP address, but the server there holds another key: not followed.
        reachable.clear(); reachable += "http://192.168.1.77:8989"; reachable += "https://192.168.1.77:8990"
        pinAt["http://192.168.1.77:8989"] = otherPin
        assertIs<CoreResult.Error>(client.identity())
        assertEquals("https://192.168.1.20:8990", client.server?.address)
        // The same key at the new address (next start): followed, still encrypted.
        pinAt.clear()
        val moved = make()
        assertIs<CoreResult.Ok>(moved.identity())
        assertEquals("https://192.168.1.77:8990", moved.server?.address)
        assertTrue(vault.get("pairing")!!.contains("http://192.168.1.77:8989"))
        Unit
    }

    @Test
    fun movesAnOldPairingToHttps() = runBlocking {
        val vault = AuraGuard.InMemoryStorage()
        val token = "ac_test_token_for_aura_core"
        val pin = "b4rQETbD7RVGbVCo+UZuRoYkjiorUoWLXJ+pKT10zSM="
        var hasTls = false
        val trusted = mutableListOf<String>()
        fun client(trust: ((String) -> Unit)?) = AuraCoreClient(object : MediaHttp {
            override suspend fun send(request: MediaRequest): MediaResponse = when (request.url.substringAfter("/api/v1")) {
                "/link/info" -> MediaResponse(200, """{"server_id":"core-one","server_name":"Home","type":"CORE","api":1""" +
                    (if (hasTls) ""","tls":{"port":8990,"pin":"$pin"}}""" else "}"))
                "/link/claim" -> MediaResponse(200, """{"token":"$token","server":{"server_id":"core-one","type":"CORE"}}""")
                else -> MediaResponse(200, """{"device":{"id":"tv-one"}}""")
            }
        }, object : CoreEventStream {
            override suspend fun read(url: String, headers: Map<String, String>, onEvent: suspend (CoreJson) -> Unit) = 200
        }, vault, { "tv-one" }, "AuraBox TV", "TV", trust = trust)
        assertIs<CoreResult.Ok>(client { trusted += it }.pair("http://192.168.1.20:8989", "000123"))
        assertEquals("http://192.168.1.20:8989", vault.get("pairing")?.let(::parseCoreJson)?.get("address"))
        // AuraCore updated: the next start moves the pairing to the encrypted port.
        hasTls = true
        val next = client { trusted += it }
        assertIs<CoreResult.Ok>(next.identity())
        assertEquals("https://192.168.1.20:8990", next.server?.address)
        assertEquals(listOf(pin), trusted)
        // A platform that cannot check the key stays on plain HTTP.
        assertTrue(next.forget())
        assertIs<CoreResult.Ok>(client(null).pair("http://192.168.1.20:8989", "000123"))
        assertEquals("http://192.168.1.20:8989", vault.get("pairing")?.let(::parseCoreJson)?.get("address"))
        Unit
    }

    @Test
    fun discoveryDistinguishesCoreFromAmc() {
        assertNotNull(coreDiscovery("AURA-HERE|1|core|Living room|CORE|8989", "192.168.1.20"))
        assertNull(coreDiscovery("AURA-HERE|1|amc|Living room|SERVER|8484", "192.168.1.20"))
    }
}
