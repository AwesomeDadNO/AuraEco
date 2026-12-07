package no.aura.corelink

import kotlinx.coroutines.runBlocking
import no.aura.connect.storage.InMemorySecureStorage
import no.aura.os.v2.mediaserver.*
import kotlin.test.*

class CoreCodePairingTest {
    private class Fixture(val valid: Boolean = true, val existing: Boolean = false) : CoreGuardTransport {
        val calls = mutableListOf<String>()
        val pin = "A".repeat(43) + "="
        override fun enabled(peer: CoreGuardTransport.Peer?) = existing && peer?.serverId == "old-core"
        override suspend fun confirmCode(address: String, code: String): CoreJson? {
            calls += "confirm:$address:$code"
            return if (valid) mapOf("address" to "https://core.example:8990", "pin" to pin, "server_id" to "core") else null
        }
        override suspend fun request(peer: CoreGuardTransport.Peer, token: String, method: String, path: String, headers: Map<String,String>, body: String?): MediaResponse = error("Unexpected guarded request")
        override suspend fun events(peer: CoreGuardTransport.Peer, token: String, path: String, onEvent: suspend (CoreJson)->Unit) = 0
        override fun signedMediaUrl(peer: CoreGuardTransport.Peer, token: String, path: String): String? = null
        fun client(onProfile: (no.aura.connect.pairing.SharedCoreProfile?) -> Unit = {}): AuraCoreClient {
            val http = object : MediaHttp {
                override suspend fun send(request: MediaRequest): MediaResponse {
                    calls += "${request.method}:${request.url}"
                    assertTrue(request.url.startsWith("https://core.example:8990/"), "Credentials must use verified HTTPS")
                    val body = when {
                        request.url.endsWith("/link/info") -> """{"server_id":"core","server_name":"Core","type":"CORE","api":1}"""
                        request.url.endsWith("/link/claim") -> """{"token":"ac_fixture_token_12345","server":{"server_id":"core","type":"CORE"}}"""
                        else -> """{"device":{"id":"phone"}}"""
                    }
                    return MediaResponse(200,body)
                }
            }
            val events = object : CoreEventStream {
                override suspend fun read(url: String, headers: Map<String,String>, onEvent: suspend (CoreJson)->Unit) = 0
            }
            val vault=InMemorySecureStorage()
            if(existing) vault.put("pairing", """{"address":"https://old.example","token":"ac_old_token_12345678","server_id":"old-core","pin":"$pin"}""")
            return AuraCoreClient(http,events,vault,{"phone"},"Phone","PHONE",
                trust={_, key -> calls += "trust:$key"},guardedTransport=this, publishProfile=onProfile)
        }
    }
    @Test fun sixDigitsAuthenticateThePinBeforeClaiming() = runBlocking {
        val fixture=Fixture()
        var profile: no.aura.connect.pairing.SharedCoreProfile? = null
        val client=fixture.client { profile = it }
        assertIs<CoreResult.Ok>(client.pair("http://192.168.1.9:8989","123456"))
        assertEquals("tag:mobile", client.expectedTailnetTag)
        assertEquals("tag:mobile", profile?.tailnetTag)
        assertTrue(fixture.calls[0].startsWith("confirm:"))
        assertEquals("trust:${fixture.pin}",fixture.calls[1])
        assertEquals(fixture.pin,client.serverFingerprint)
    }
    @Test fun failedCodeProofNeverFallsBackToAnAdvertisedKey() = runBlocking {
        val fixture=Fixture(false)
        assertIs<CoreResult.Error>(fixture.client().pair("http://192.168.1.9:8989","123456"))
        assertEquals(1,fixture.calls.size)
    }
    @Test fun qrPinDoesNotRequireManualCodeBootstrap() = runBlocking {
        val fixture=Fixture()
        assertIs<CoreResult.Ok>(fixture.client().pair("https://core.example:8990","123456",expectedFingerprint=fixture.pin))
        assertFalse(fixture.calls.any {it.startsWith("confirm:")})
    }
    @Test fun explicitServerChangeRequiresNewCodeProofAndKeepsBootstrapOnPinnedHttps() = runBlocking {
        val fixture=Fixture(existing=true);val client=fixture.client()
        assertIs<CoreResult.Error>(client.pair("http://192.168.1.9:8989","123456"))
        assertIs<CoreResult.Ok>(client.pair("http://192.168.1.9:8989","123456",replaceExisting=true))
        assertEquals("core",client.server?.id)
        assertTrue(fixture.calls.any {it.startsWith("confirm:")})
    }

}
