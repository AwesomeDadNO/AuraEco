package core.security.sentinel

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

enum class QoSPriority { REALTIME_CONTROL, REALTIME_AUDIO, VIDEO_STREAM, BACKGROUND_BACKUP }

data class NetworkHealthSnapshot(
    val avgLatencyMs: Double,
    val packetLossPct: Double,
    val blockedThreats: Int,
    val activeQosFlows: Int,
    val backupThrottled: Boolean = false
)

data class DeviceTelemetry(
    val latencyMs: Double,
    val packetLossPct: Double,
    val bandwidthBps: Long
)

class NetworkOptimizerAndShield(
    private val guardBridge: AuraGuardBridge,
    private val platformBackend: PlatformNetworkBackend = PlatformNetworkBackend.detect(),
    val dnsEngine: LocalAdGuardDnsEngine = LocalAdGuardDnsEngine(guardBridge)
) {
    private val portScanTracker = ConcurrentHashMap<String, MutableSet<Int>>()
    private val qosFlows = ConcurrentHashMap<String, QoSPriority>()
    private val deviceTelemetry = ConcurrentHashMap<String, DeviceTelemetry>()
    private val deviceIps = ConcurrentHashMap<String, String>()
    private val blockedCount = AtomicInteger(0)
    @Volatile var backupThrottled: Boolean = false
        private set

    fun registerDeviceIp(deviceId: String, ipAddress: String) {
        deviceIps[deviceId] = ipAddress
    }

    fun inspectDnsQuery(deviceId: String, domain: String): Boolean {
        val res = dnsEngine.resolveLocal(deviceId, domain)
        if (res.blocked) {
            blockedCount.incrementAndGet()
            return false
        }
        return !guardBridge.isQuarantined(deviceId)
    }

    fun inspectPortAccess(deviceId: String, port: Int): Boolean {
        val ports = portScanTracker.computeIfAbsent(deviceId) { ConcurrentHashMap.newKeySet() }
        ports.add(port)
        if (ports.size >= 5) {
            blockedCount.incrementAndGet()
            quarantineOnNetwork(deviceId, "port_scan_detected(${ports.size}_ports)", port)
            return false
        }
        return !guardBridge.isQuarantined(deviceId)
    }

    fun quarantineOnNetwork(deviceId: String, reason: String, port: Int? = null) {
        guardBridge.revokeAndIsolate(deviceId, reason)
        val ip = deviceIps[deviceId] ?: "0.0.0.0"
        platformBackend.blockDevice(deviceId, ip, port)
    }

    fun assignQoS(deviceId: String, appType: String): QoSPriority {
        val priority = when (appType.lowercase()) {
            "auraremote" -> QoSPriority.REALTIME_CONTROL
            "auraamp", "auraspeaker" -> QoSPriority.REALTIME_AUDIO
            "aurabox" -> QoSPriority.VIDEO_STREAM
            else -> QoSPriority.BACKGROUND_BACKUP
        }
        qosFlows[deviceId] = priority
        val activeMedia = qosFlows.values.any {
            it == QoSPriority.REALTIME_CONTROL || it == QoSPriority.REALTIME_AUDIO || it == QoSPriority.VIDEO_STREAM
        }
        backupThrottled = activeMedia
        platformBackend.applyQoS(deviceId, priority, throttleBackup = activeMedia)
        if (activeMedia) {
            qosFlows.filterValues { it == QoSPriority.BACKGROUND_BACKUP }.keys.forEach { backupId ->
                platformBackend.applyQoS(backupId, QoSPriority.BACKGROUND_BACKUP, throttleBackup = true)
            }
        }
        return priority
    }

    fun updateDeviceTelemetry(deviceId: String, latencyMs: Double, packetLossPct: Double, bandwidthBps: Long) {
        deviceTelemetry[deviceId] = DeviceTelemetry(latencyMs, packetLossPct, bandwidthBps)
    }

    fun updateLinkMetrics(latencyMs: Double, packetLossPct: Double) {
        deviceTelemetry["_default"] = DeviceTelemetry(latencyMs, packetLossPct, 0L)
    }

    fun addBlockedDomain(domain: String) {
        dnsEngine.addBlockedDomain(domain)
    }

    fun healthSnapshot(): NetworkHealthSnapshot {
        val values = deviceTelemetry.values
        val avgLat = if (values.isEmpty()) 0.0 else values.map { it.latencyMs }.average()
        val avgLoss = if (values.isEmpty()) 0.0 else values.map { it.packetLossPct }.average()
        return NetworkHealthSnapshot(
            avgLatencyMs = avgLat,
            packetLossPct = avgLoss,
            blockedThreats = blockedCount.get(),
            activeQosFlows = qosFlows.size,
            backupThrottled = backupThrottled
        )
    }
}
