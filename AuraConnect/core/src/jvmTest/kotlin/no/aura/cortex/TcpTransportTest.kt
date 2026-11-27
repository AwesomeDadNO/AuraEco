package no.aura.cortex

import java.net.InetAddress
import java.net.ServerSocket
import kotlin.test.Test
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class TcpTransportTest {
    @Test
    fun announcesReachablePortWhenPreferredPortIsOccupied() {
        val loopback = InetAddress.getByName("127.0.0.1")
        ServerSocket(0, 1, loopback).use { occupied ->
            val transport = TcpTransport(occupied.localPort, loopback) { 8_192 }
            try {
                transport.open()
                val endpoint = assertNotNull(transport.localEndpoint())
                assertNotEquals(occupied.localPort, endpoint.second)
                java.net.Socket(endpoint.first, endpoint.second).use { assertTrue(it.isConnected) }
            } finally {
                transport.close()
            }
        }
    }
}
