package core.security.sentinel

import ui.sentinel.SentinelDashboardState
import ui.sentinel.SentinelMode
import java.io.Closeable
import java.security.PublicKey

class SentinelJarvisService(
    dbPath: String = "sentinel_memory.db",
    val guardBridge: AuraGuardBridge = AuraGuardBridge(),
    val baselineStore: BehavioralBaselineStore = BehavioralBaselineStore(dbPath),
    val networkShield: NetworkOptimizerAndShield = NetworkOptimizerAndShield(guardBridge),
    val selfPatching: SelfPatchingPipeline = SelfPatchingPipeline(guardBridge)
) : Closeable {

    @Volatile var running: Boolean = false
        private set

    @Volatile var mode: SentinelMode = SentinelMode.DRY_RUN
        private set

    @Synchronized fun configureMode(newMode: SentinelMode) { mode = newMode }

    @Synchronized fun quarantineDevice(deviceId: String, reason: String) {
        if (running && mode == SentinelMode.LIVE) networkShield.quarantineOnNetwork(deviceId, reason)
    }

    @Synchronized fun start() {
        running = true
    }

    @Synchronized fun stop() {
        running = false
    }

    fun onboardDevice(deviceId: String, appType: String, publicKey: PublicKey): AuraDeviceCert {
        val cert = guardBridge.registerDevice(deviceId, appType, publicKey)
        if (running && mode == SentinelMode.LIVE) networkShield.assignQoS(deviceId, appType)
        return cert
    }

    @Synchronized fun processTraffic(sample: TrafficSample): AnomalyReport {
        if (!running) return AnomalyReport(sample.deviceId, 0.0, listOf("service_stopped"), false)
        val portOk = if (mode == SentinelMode.LIVE) networkShield.inspectPortAccess(sample.deviceId, sample.destPort) else true
        val report = baselineStore.recordAndScore(sample)
        if (mode == SentinelMode.LIVE && (!portOk || report.isThreat)) {
            guardBridge.revokeAndIsolate(
                sample.deviceId,
                report.reasons.ifEmpty { listOf("network_shield_block") }.joinToString(",")
            )
        }
        return report
    }

    fun dashboardState(): SentinelDashboardState {
        val net = networkShield.healthSnapshot()
        return SentinelDashboardState(
            serviceRunning = running,
            mode = mode,
            protectedDevices = guardBridge.trustedDeviceIds().size,
            quarantinedDevices = guardBridge.quarantinedDevices().size,
            blockedThreats = net.blockedThreats + baselineStore.recentAnomalyCount(),
            avgLatencyMs = net.avgLatencyMs,
            packetLossPct = net.packetLossPct,
            backupThrottled = net.backupThrottled,
            recentPatches = selfPatching.patchLog()
        )
    }

    override fun close() {
        stop()
        baselineStore.close()
    }
}
