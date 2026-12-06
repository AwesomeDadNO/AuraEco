package no.aura.corelink

import kotlinx.coroutines.runBlocking
import no.aura.connect.storage.InMemorySecureStorage
import no.aura.os.v2.mediaserver.MediaHttp
import no.aura.os.v2.mediaserver.MediaRequest
import no.aura.os.v2.mediaserver.MediaResponse
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class CoreGuardAutomationTest {
    private class Fixture(private val enrollmentSucceeds: Boolean = true) : CoreGuardTransport {
        var enrolled = false
        var rejectRequests = false
        val httpCalls = mutableListOf<String>()
        val guardCalls = mutableListOf<String>()
        val vault = InMemorySecureStorage().apply {
            put("pairing", """{"address":"https://core.example","token":"ac_fixture_token_12345","server_id":"core","pin":"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="}""")
        }
        val client = AuraCoreClient(object : MediaHttp {
            override suspend fun send(request: MediaRequest): MediaResponse {
                val path = request.url.substringAfter("https://core.example")
                httpCalls += "${request.method} $path"
                return when (path) {
                    "/api/v1/link/auraguard" -> MediaResponse(200,"""{"guard_available":true,"guard_enabled":true,"tailscale_available":false,"tailscale_url":"http://core.tail1234.ts.net"}""")
                    "/api/v1/link/auraguard/enroll" -> MediaResponse(200,"{}")
                    "/api/v1/tailnet/join" -> MediaResponse(200,"""{"address":"https://core.tail1234.ts.net","auth_key":"tskey-auth-fixture12345"}""")
                    "/api/v1/profiles" -> MediaResponse(200,"{}")
                    else -> error("Unexpected bootstrap path: $path")
                }
            }
        }, object : CoreEventStream {
            override suspend fun read(url:String,headers:Map<String,String>,onEvent:suspend(CoreJson)->Unit) = error("Legacy events must not run")
        },vault,{"phone"},"Phone","PHONE",trust={_,_->},guardedTransport=this)
        override fun enabled(peer:CoreGuardTransport.Peer?) = enrolled
        override suspend fun enroll(peer:CoreGuardTransport.Peer,token:String,offer:CoreJson):Boolean {enrolled=enrollmentSucceeds;return enrolled}
        override suspend fun request(peer:CoreGuardTransport.Peer,token:String,method:String,path:String,headers:Map<String,String>,body:String?):MediaResponse {
            guardCalls += "$method $path"
            return MediaResponse(if(rejectRequests) 403 else 200,"{}")
        }
        override suspend fun events(peer:CoreGuardTransport.Peer,token:String,path:String,onEvent:suspend(CoreJson)->Unit)=403
        override fun signedMediaUrl(peer:CoreGuardTransport.Peer,token:String,path:String):String?=null
    }
    @Test fun firstDataRequestActivatesGuardAutomatically()= runBlocking {
        val f=Fixture();assertIs<CoreResult.Ok>(f.client.profiles())
        assertTrue(f.client.auraGuardActive)
        assertEquals(listOf("GET /api/v1/link/auraguard","POST /api/v1/link/auraguard/enroll"),f.httpCalls)
        assertEquals(listOf("PUT /api/v1/link/auraguard","GET /api/v1/profiles"),f.guardCalls)
    }
    @Test fun failedSetupDoesNotFallBackToLegacyDataRequests()=runBlocking {
        val f=Fixture(false)
        assertIs<CoreResult.Error>(f.client.profiles());assertFalse(f.client.auraGuardActive)
        assertFalse(f.httpCalls.any {it.endsWith("/profiles")})
    }
    @Test fun explicitOffAndOnUsesProtectedPolicyAndRetainsIdentity()=runBlocking {
        val f=Fixture();assertIs<CoreResult.Ok>(f.client.profiles())
        assertIs<CoreResult.Ok>(f.client.setAuraGuardEnabled(false))
        assertFalse(f.client.auraGuardActive);assertTrue(f.enrolled)
        assertIs<CoreResult.Ok>(f.client.profiles());assertTrue(f.httpCalls.last().endsWith("/profiles"))
        assertIs<CoreResult.Ok>(f.client.setAuraGuardEnabled(true));assertTrue(f.client.auraGuardActive)
    }
    @Test fun guardAuthorizationFailureNeverUsesLegacyTransport()=runBlocking {
        val f=Fixture();assertIs<CoreResult.Ok>(f.client.profiles());val before=f.httpCalls.size
        f.rejectRequests=true
        assertEquals(403,assertIs<CoreResult.Error>(f.client.profiles()).status)
        assertEquals(before,f.httpCalls.size)
    }
    @Test fun repeatedTailnetRequestsShareOneGrant()=runBlocking {
        val f=Fixture()
        val first=f.client.tailnetJoin()
        val again=f.client.tailnetJoin()
        assertEquals(first,again)
        assertEquals(1,f.guardCalls.count {it=="POST /api/v1/tailnet/join"})
    }

    @Test fun trustedTailnetUrlIsDisplayedWithoutWeakeningOrdinaryHttpPolicy()=runBlocking {
        val f=Fixture()
        assertIs<CoreResult.Ok>(f.client.profiles())
        assertEquals("http://core.tail1234.ts.net",f.client.tailnetAddress)
        assertTrue(f.httpCalls.none {it.contains("http://core.tail1234.ts.net")})
    }

}
