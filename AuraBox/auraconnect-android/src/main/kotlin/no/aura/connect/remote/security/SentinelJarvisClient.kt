package no.aura.connect.remote.security

import android.content.Context
import java.io.File
import java.net.Socket
import java.security.PublicKey
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Sentinel Jarvis client-side agent for `no.aura.connect.remote` (v1.0.3).
 *
 * Responsibilities:
 * - Registers client connection with Sentinel Jarvis so Sentinel assigns
 *   [QoSPriority.REALTIME_CONTROL] (DSCP 48 / 50mbit).
 * - Enforces client-side traffic cut-off if Sentinel reports device isolation / quarantine ([revokeAndIsolate]).
 * - Applies DSCP 48 (IP_TOS 0xC0) on outgoing control sockets.
 */
object SentinelJarvisClient {

    const val APP_ID = "no.aura.connect.remote"
    const val APP_TYPE = "AuraRemote"
    const val DSCP_REALTIME_CONTROL = 48
    const val IP_TOS_REALTIME_CONTROL = DSCP_REALTIME_CONTROL shl 2 // 192 (0xC0)

    enum class QoSPriority {
        REALTIME_CONTROL,
        REALTIME_AUDIO,
        VIDEO_STREAM,
        BACKGROUND_BACKUP,
    }

    data class Registration(
        val deviceId: String,
        val appType: String = APP_TYPE,
        val assignedPriority: QoSPriority = QoSPriority.REALTIME_CONTROL,
        val dscp: Int = DSCP_REALTIME_CONTROL,
        val registeredAtMs: Long = System.currentTimeMillis(),
    )

    private val registrations = ConcurrentHashMap<String, Registration>()
    private val isolatedDevices = ConcurrentHashMap<String, String>()
    private val activeSockets = ConcurrentHashMap<String, MutableSet<Socket>>()
    private val sentPackets = AtomicLong(0L)

    /**
     * Registers the remote device upon connecting to AuraBox / AuraAmp / AuraCore.
     * Sentinel Jarvis assigns [QoSPriority.REALTIME_CONTROL] (DSCP 48).
     */
    fun registerConnection(
        deviceId: String,
        targetHost: String,
        devicePublicKey: PublicKey? = null,
    ): Registration {
        check(!isIsolated(deviceId)) {
            "Tilkobling nektet: Enheten $deviceId er satt i karantene av Sentinel Jarvis (${isolatedDevices[deviceId]})."
        }
        val reg = Registration(
            deviceId = deviceId,
            appType = APP_TYPE,
            assignedPriority = QoSPriority.REALTIME_CONTROL,
            dscp = DSCP_REALTIME_CONTROL,
        )
        registrations[deviceId] = reg
        return reg
    }

    /**
     * Applies DSCP 48 (IP_TOS 192) to outgoing control socket and tracks it for isolation management.
     */
    fun attachSocket(deviceId: String, socket: Socket) {
        check(!isIsolated(deviceId)) {
            "Kan ikke koble til: Enheten $deviceId er isolert av Sentinel Jarvis."
        }
        runCatching {
            socket.trafficClass = IP_TOS_REALTIME_CONTROL
        }
        activeSockets.computeIfAbsent(deviceId) { ConcurrentHashMap.newKeySet() }.add(socket)
    }

    /**
     * Sentinel Jarvis action: revoke keys and isolate device, terminating any live transports.
     */
    fun revokeAndIsolate(deviceId: String, reason: String = "sentinel_quarantine_policy") {
        isolatedDevices[deviceId] = reason
        registrations.remove(deviceId)
        activeSockets.remove(deviceId)?.forEach { socket ->
            runCatching { if (!socket.isClosed) socket.close() }
        }
    }

    /**
     * Unblocks / unquarantines device if policy resets.
     */
    fun clearIsolation(deviceId: String) {
        isolatedDevices.remove(deviceId)
    }

    fun isIsolated(deviceId: String): Boolean = isolatedDevices.containsKey(deviceId)

    fun getRegistration(deviceId: String): Registration? = registrations[deviceId]

    fun checkTrafficAllowed(deviceId: String) {
        if (isIsolated(deviceId)) {
            throw SecurityException("Trafikk sperret: Enheten $deviceId er satt i karantene av Sentinel Jarvis.")
        }
        sentPackets.incrementAndGet()
    }
}
