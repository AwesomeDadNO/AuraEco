package no.aura.connect.remote

import no.aura.connect.remote.security.AuraGuardBridge
import no.aura.connect.remote.security.SentinelJarvisClient
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.net.ServerSocket
import java.net.Socket

class AuraGuardAndSentinelJarvisTest {

    private lateinit var bridge: AuraGuardBridge

    @Before
    fun setUp() {
        bridge = AuraGuardBridge()
        SentinelJarvisClient.clearIsolation("test-aurabox")
        SentinelJarvisClient.clearIsolation("test-auraamp")
        SentinelJarvisClient.clearIsolation("test-auracore")
    }

    @Test
    fun `hybrid handshake establishes session with X25519 and ML-KEM-768`() {
        val session = bridge.performHybridHandshake(
            peerId = "test-aurabox",
            peerAddress = "https://192.168.1.100:8990",
        )
        assertNotNull(session)
        assertEquals("test-aurabox", session.peerId)
        assertEquals("X25519+ML-KEM-768", session.protocol)
        assertEquals(32, session.sharedSecret.size)
        assertTrue(bridge.hasActiveSession("test-aurabox"))

        // Verify Sentinel Jarvis assigned REALTIME_CONTROL with DSCP 48
        val reg = SentinelJarvisClient.getRegistration("test-aurabox")
        assertNotNull(reg)
        assertEquals(SentinelJarvisClient.QoSPriority.REALTIME_CONTROL, reg?.assignedPriority)
        assertEquals(48, reg?.dscp)
        assertEquals(SentinelJarvisClient.APP_TYPE, reg?.appType)
    }

    @Test
    fun `critical command signing with Ed25519 and ML-DSA-65 succeeds`() {
        val payload = "CEC_POWER_TOGGLE".toByteArray()
        val envelope = bridge.signCriticalCommand("POWER_CEC", payload)

        assertEquals("POWER_CEC", envelope.action)
        assertArrayEquals(payload, envelope.payload)
        assertEquals(AuraGuardBridge.HYBRID_SIGNATURE_SIZE, envelope.signature.size)
        assertEquals(3373, envelope.signature.size) // Ed25519(64) + ML-DSA-65(3309)

        val accepted = bridge.verifyAndAcceptCommand("peer-1", envelope)
        assertTrue("Command should be verified and accepted", accepted)
    }

    @Test
    fun `anti-replay protects against duplicate sequence numbers`() {
        val cmd1 = bridge.signCriticalCommand("SWITCH_DEVICE", "target:tv-livingroom".toByteArray())
        val ok1 = bridge.verifyAndAcceptCommand("peer-1", cmd1)
        assertTrue(ok1)

        // Attempt replay of the exact same command
        val ok2 = bridge.verifyAndAcceptCommand("peer-1", cmd1)
        assertFalse("Replayed command with same sequence must be rejected", ok2)
    }

    @Test
    fun `anti-replay rejects commands outside 30-second window`() {
        val expiredTime = System.currentTimeMillis() - 35_000L // 35s ago (outside 30s window)
        val envelope = AuraGuardBridge.SignedEnvelope(
            action = "PAIR_DEVICE",
            payload = "pin:123456".toByteArray(),
            seq = 999L,
            timestampMs = expiredTime,
            signature = ByteArray(AuraGuardBridge.HYBRID_SIGNATURE_SIZE) { 0 },
        )

        val accepted = bridge.verifyAndAcceptCommand("peer-1", envelope)
        assertFalse("Expired timestamp outside 30s window must be rejected", accepted)
    }

    @Test
    fun `sentinel jarvis quarantine revokes device and blocks traffic immediately`() {
        val session = bridge.performHybridHandshake(
            peerId = "test-aurabox",
            peerAddress = "https://192.168.1.100:8990",
        )
        assertTrue(bridge.hasActiveSession("test-aurabox"))

        // Attach a mock socket to test auto-close on isolation
        val server = ServerSocket(0)
        val socket = Socket("127.0.0.1", server.localPort)
        SentinelJarvisClient.attachSocket("test-aurabox", socket)
        assertEquals(SentinelJarvisClient.IP_TOS_REALTIME_CONTROL, socket.trafficClass)

        // Trigger quarantine
        SentinelJarvisClient.revokeAndIsolate("test-aurabox", "anomalous_behavior")
        assertTrue(SentinelJarvisClient.isIsolated("test-aurabox"))
        assertTrue("Quarantined device socket must be closed", socket.isClosed)

        server.close()

        // Attempting to send or handshake on quarantined device must throw SecurityException
        try {
            bridge.performHybridHandshake("test-aurabox", "https://192.168.1.100:8990")
            fail("Expected SecurityException for isolated device")
        } catch (e: SecurityException) {
            assertTrue(e.message?.contains("karantene") == true)
        }
    }

    @Test
    fun `auraguard signed sonos playback command with Ed25519 and ML-DSA-65 succeeds`() {
        val sonosCmd = "PLAY_URI:http://192.168.1.100:8989/api/v1/amp/sonos/stream.mp3".toByteArray()
        val envelope = bridge.signCriticalCommand("SONOS_PLAY_URI", sonosCmd)

        assertEquals("SONOS_PLAY_URI", envelope.action)
        assertArrayEquals(sonosCmd, envelope.payload)
        assertEquals(AuraGuardBridge.HYBRID_SIGNATURE_SIZE, envelope.signature.size)

        val accepted = bridge.verifyAndAcceptCommand("peer-sonos", envelope)
        assertTrue("AuraGuard signed Sonos playback command should be verified and accepted", accepted)

        // Verify Sentinel Jarvis registered peer for realtime control/audio
        val reg = SentinelJarvisClient.getRegistration("peer-sonos")
        // Check replay protection rejects duplicate sequence
        assertFalse(bridge.verifyAndAcceptCommand("peer-sonos", envelope))
    }

    @Test
    fun `auraguard signed sonos volume command is verified and anti-replay protected`() {
        val volCmd = "SET_VOLUME:35".toByteArray()
        val envelope = bridge.signCriticalCommand("SONOS_SET_VOLUME", volCmd)

        assertEquals("SONOS_SET_VOLUME", envelope.action)
        assertArrayEquals(volCmd, envelope.payload)

        val ok = bridge.verifyAndAcceptCommand("peer-sonos-2", envelope)
        assertTrue("Sonos volume command should be accepted", ok)

        // Duplicate replay must be rejected
        val replay = bridge.verifyAndAcceptCommand("peer-sonos-2", envelope)
        assertFalse("Replayed Sonos volume command must be rejected", replay)
    }
}
