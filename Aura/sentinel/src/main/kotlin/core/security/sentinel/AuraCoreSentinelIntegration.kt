package core.security.sentinel

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import ui.sentinel.DeviceUiEntry
import ui.sentinel.SecurityReport
import ui.sentinel.SentinelDashboardState
import ui.sentinel.SentinelMode
import java.security.PublicKey
import java.util.concurrent.ConcurrentHashMap

class AuraCoreSentinelIntegration(
    val sentinel: SentinelJarvisService
) {
    private val _dashboardState = MutableStateFlow(sentinel.dashboardState())
    val dashboardState: StateFlow<SentinelDashboardState> = _dashboardState.asStateFlow()

    @Volatile
    var mode: SentinelMode = SentinelMode.DRY_RUN
        private set

    private val pairedMeta = ConcurrentHashMap<String, Triple<String, String, Long>>() // id -> (appType, ip, bps)

    fun toggleService(enabled: Boolean) {
        if (enabled) sentinel.start() else sentinel.stop()
        refreshDashboard()
    }

    fun setMode(newMode: SentinelMode) {
        mode = newMode
        sentinel.configureMode(newMode)
        refreshDashboard()
    }

    fun onAuraConnectPaired(
        deviceId: String,
        appType: String,
        ipAddress: String,
        devicePublicKey: PublicKey,
        bandwidthBps: Long = 0L
    ): AuraDeviceCert {
        val cert = sentinel.guardBridge.attestDevice(deviceId, appType, devicePublicKey)
        sentinel.networkShield.registerDeviceIp(deviceId, ipAddress)
        if (sentinel.running && mode == SentinelMode.LIVE) sentinel.networkShield.assignQoS(deviceId, appType)
        pairedMeta[deviceId] = Triple(appType, ipAddress, bandwidthBps)
        refreshDashboard()
        return cert
    }

    fun manualQuarantineDevice(deviceId: String, reason: String = "manual_operator_quarantine") {
        sentinel.quarantineDevice(deviceId, reason)
        refreshDashboard()
    }

    fun generateSecurityReport(windowHours: Int = 24): SecurityReport {
        val base = sentinel.dashboardState()
        val totalRotations = pairedMeta.keys.sumOf { sentinel.guardBridge.currentEpoch(it) }
        val report = SecurityReport(
            windowHours = windowHours,
            blockedThreats = base.blockedThreats,
            dnsBlockedCount = sentinel.networkShield.healthSnapshot().blockedThreats,
            quarantinedDevices = base.quarantinedDevices,
            totalKeyRotations = totalRotations
        )
        _dashboardState.value = _dashboardState.value.copy(latestReport = report)
        return report
    }

    fun refreshDashboard() {
        val base = sentinel.dashboardState()
        val deviceEntries = pairedMeta.map { (id, meta) ->
            DeviceUiEntry(
                deviceId = id,
                appType = meta.first,
                ipAddress = meta.second,
                trustState = sentinel.guardBridge.trustState(id),
                keyEpoch = sentinel.guardBridge.currentEpoch(id),
                bandwidthBps = meta.third
            )
        }
        _dashboardState.value = base.copy(
            mode = mode,
            dnsBlocked24h = sentinel.networkShield.healthSnapshot().blockedThrottledOrBlockedCount(),
            devices = deviceEntries,
            latestReport = _dashboardState.value.latestReport
        )
    }

    private fun NetworkHealthSnapshot.blockedThrottledOrBlockedCount(): Int = blockedThreats
}
