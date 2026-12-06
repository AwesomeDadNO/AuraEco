package no.aura.corelink

import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class CorePairingQrTest {
    private val payload = """{"type":"auracore-pairing","version":1,"address":"https://192.168.10.90:8990","server_id":"core-1","pin":"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=","code":"123456","expires_at_ms":120000}"""
    @Test fun acceptsBoundedFreshPinnedQr() { assertNotNull(parsePairingQr(payload, 100000)) }
    @Test fun rejectsExpiredAndUnpinnedQr() {
        assertNull(parsePairingQr(payload, 120000))
        assertNull(parsePairingQr(payload.replace("https:", "http:"), 100000))
        assertNull(parsePairingQr(payload.replace("123456", "12345"), 100000))
        assertNull(parsePairingQr(payload.replace("core-1", ""), 100000))
    }
}
