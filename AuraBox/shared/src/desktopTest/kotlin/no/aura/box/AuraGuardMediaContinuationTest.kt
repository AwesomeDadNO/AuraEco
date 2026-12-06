package no.aura.box

import no.aura.connect.guard.relayAuraGuardMedia
import java.io.ByteArrayOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertContentEquals
import kotlin.test.assertTrue

class AuraGuardMediaContinuationTest {
    @Test fun longStreamsContinueAcrossNewAuthenticatedRequests() {
        val data = ByteArray(8 * 1024 * 1024 + 4096) { (it % 251).toByte() }
        val output = ByteArrayOutputStream()
        var calls = 0
        assertTrue(relayAuraGuardMedia("GET", null, output) { headers, receive ->
            val start = if (calls++ == 0) 0 else {
                assertEquals("continuation", headers["X-Aura-Media-Lease"])
                assertEquals("bytes=8388608-${data.lastIndex}", headers["Range"])
                8388608
            }
            receive(mapOf("status" to if (start == 0) 200 else 206, "headers" to buildMap {
                put("Content-Type", "video/mp4")
                put("Content-Length", "${data.size - start}")
                put("X-Aura-Media-Lease", "continuation")
                if (start > 0) put("Content-Range", "bytes $start-${data.lastIndex}/${data.size}")
            }), data.inputStream(start, data.size - start))
            true
        })
        val bytes = output.toByteArray()
        val headerEnd = bytes.take(1024).toByteArray().toString(Charsets.ISO_8859_1).indexOf("\r\n\r\n") + 4
        assertEquals(2,calls)
        assertContentEquals(data,bytes.copyOfRange(headerEnd,bytes.size))
    }

    @Test fun interruptedConnectionsResumeAtTheExactByte() {
        val data=ByteArray(16000){(it%251).toByte()}
        val output=ByteArrayOutputStream()
        var calls=0
        relayAuraGuardMedia("GET",null,output) {headers,receive ->
            val first=calls++==0
            if (!first) assertEquals("bytes=8192-15999",headers["Range"])
            receive(mapOf("status" to if(first)200 else 206,"headers" to buildMap {
                put("Content-Length",if(first)"16000" else "7808")
                if(!first)put("Content-Range","bytes 8192-15999/16000")
            }), data.inputStream(if(first)0 else 8192,if(first)8192 else 7808))
            true
        }
        val bytes=output.toByteArray()
        val headerEnd=bytes.take(1024).toByteArray().toString(Charsets.ISO_8859_1).indexOf("\r\n\r\n")+4
        assertEquals(2,calls)
        assertContentEquals(data,bytes.copyOfRange(headerEnd,bytes.size))
    }
    @Test fun mismatchedContinuationCannotAppendDifferentBytes() {
        val output=ByteArrayOutputStream()
        var calls=0
        relayAuraGuardMedia("GET",null,output) {_,receive ->
            val first=calls++==0
            receive(mapOf("status" to if(first)200 else 206,"headers" to buildMap {
                put("Content-Length",if(first)"6" else "3")
                if(!first) put("Content-Range","bytes 0-2/6")
            }), (if(first)"abc" else "XYZ").byteInputStream())
            true
        }
        val bytes=output.toByteArray()
        val end=bytes.toString(Charsets.ISO_8859_1).indexOf("\r\n\r\n")+4
        assertEquals(2,calls)
        assertContentEquals("abc".toByteArray(),bytes.copyOfRange(end,bytes.size))
    }

}
