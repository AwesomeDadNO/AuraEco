package com.aura.amp.repository

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Base64

class CorePairingQrTest {

    @Test
    fun parseValidPairingQr() {
        val now = 1000000L
        val pin = Base64.getEncoder().encodeToString(ByteArray(32) { 1 })
        val json = """{
            "type": "auracore-pairing",
            "version": 1,
            "address": "https://192.168.10.50:8989",
            "server_id": "srv_12345",
            "pin": "$pin",
            "code": "123456",
            "expires_at_ms": ${now + 60000}
        }"""

        val qr = parsePairingQr(json, now)
        assertNotNull(qr)
        assertEquals("https://192.168.10.50:8989", qr!!.address)
        assertEquals("srv_12345", qr.serverId)
        assertEquals(pin, qr.pin)
        assertEquals("123456", qr.code)
    }

    @Test
    fun parseExpiredQrReturnsNull() {
        val now = 1000000L
        val pin = Base64.getEncoder().encodeToString(ByteArray(32) { 1 })
        val json = """{
            "type": "auracore-pairing",
            "version": 1,
            "address": "https://192.168.10.50:8989",
            "server_id": "srv_12345",
            "pin": "$pin",
            "code": "123456",
            "expires_at_ms": ${now - 1000}
        }"""

        assertNull(parsePairingQr(json, now))
    }
}
