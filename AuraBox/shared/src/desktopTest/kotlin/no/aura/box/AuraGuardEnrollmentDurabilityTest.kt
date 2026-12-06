package no.aura.box

import kotlinx.coroutines.runBlocking
import no.aura.connect.guard.AuraGuardEndpoint
import no.aura.connect.guard.AuraGuardProcess
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertEquals

class AuraGuardEnrollmentDurabilityTest {
    @Test fun issuedIdentityIsSavedBeforeAConnectionCheckCanFail() = runBlocking {
        val dir=createTempDirectory("guard-enroll").toFile()
        val helper=File(dir,"helper").apply {
            writeText("""
                #!/bin/sh
                read line
                case "${'$'}line" in
                  *'"Operation":"enroll"'*) echo '{"kind":"certificate","certificate":"Y2VydA=="}' ;;
                  *) echo '{"kind":"error","error":"offline"}' ;;
                esac
            """.trimIndent()+"\n")
            setExecutable(true)
        }
        val endpoint=AuraGuardEndpoint(AuraGuardProcess(helper),{ByteArray(64)},{_,_->ByteArray(64)})
        var issued:Map<String,Any?>?=null
        try {
            val result=endpoint.enroll("https://core.example","ac_fixture_token_12345",mapOf(
                "port" to "9444","device_port" to "9443","offer" to mapOf("ServerPin" to List(32){1}),
                "server_certificate" to "c2VydmVy","device_ca" to "aXNzdWVy",
            ), onIssued={ identity -> issued=identity;true })
            assertNull(result)
            assertEquals("Y2VydA==",assertNotNull(issued)["DeviceCertificate"])
        } finally {dir.deleteRecursively()}
    }
    @Test fun partialMediaIsNeverRetriedOnAnotherRoute() = runBlocking {
        val dir=createTempDirectory("guard-partial-media").toFile()
        val helper=File(dir,"helper").apply {
            writeText("#!/bin/sh\nread line\necho '{\"kind\":\"media\",\"status\":200}'\n")
            setExecutable(true)
        }
        val endpoint=AuraGuardEndpoint(AuraGuardProcess(helper),{ByteArray(64)},{_,_->ByteArray(64)},{_,_->"127.0.0.1:32123"})
        var deliveries=0
        try {
            val result=endpoint.exchange("https://core.example",9443,mapOf("Pin" to "a".repeat(64)),onMedia={_,_->
                deliveries++
                throw java.io.IOException("stream interrupted")
            })
            assertNull(result)
            assertEquals(1,deliveries)
        } finally {dir.deleteRecursively()}
    }

    @Test fun routeStatusRecordsTheSuccessfulTransportAfterFallback()=runBlocking {
        val dir=createTempDirectory("guard-route-status").toFile()
        val helper=File(dir,"helper").apply {
            writeText("""
                #!/bin/sh
                read line
                case "${'$'}line" in
                  *DialAddress*) echo '{"kind":"error","error":"offline"}' ;;
                  *) echo '{"kind":"response","status":200,"body":"{}"}' ;;
                esac
            """.trimIndent()+"\n")
            setExecutable(true)
        }
        val routes=mutableListOf<Boolean>()
        val endpoint=AuraGuardEndpoint(AuraGuardProcess(helper),{ByteArray(64)},{_,_->ByteArray(64)},{_,_->"127.0.0.1:32123"},{_,remote->routes+=remote})
        try {
            assertNotNull(endpoint.exchange("https://core.example",9443,mapOf("Pin" to "a".repeat(64))))
            assertEquals(listOf(false),routes)
        } finally {dir.deleteRecursively()}
    }

}
