package ui.sentinel

import core.security.sentinel.DeviceTrustState
import core.security.sentinel.PatchRecord

enum class SentinelMode { DRY_RUN, LIVE }

enum class SentinelNavBadge { GREEN, AMBER, OFF }

data class AuraCoreNavItem(
    val id: String = "sentinel-jarvis",
    val label: String = "Sentinel Jarvis",
    val badge: SentinelNavBadge = SentinelNavBadge.OFF
)

data class DeviceUiEntry(
    val deviceId: String,
    val appType: String,
    val ipAddress: String,
    val trustState: DeviceTrustState,
    val keyEpoch: Long,
    val bandwidthBps: Long
)

data class SecurityReport(
    val windowHours: Int,
    val blockedThreats: Int,
    val dnsBlockedCount: Int,
    val quarantinedDevices: Int,
    val totalKeyRotations: Long,
    val generatedAtMs: Long = System.currentTimeMillis()
) {
    fun toMarkdown(): String = """
        |# Sentinel Jarvis Security Report (${windowHours}h)
        |- Blocked Threats: $blockedThreats
        |- AdGuard DNS Blocked: $dnsBlockedCount
        |- Quarantined Devices: $quarantinedDevices
        |- Total Key Rotations: $totalKeyRotations
    """.trimMargin()

    fun toJson(): String =
        """{"windowHours":$windowHours,"blockedThreats":$blockedThreats,"dnsBlockedCount":$dnsBlockedCount,"quarantinedDevices":$quarantinedDevices,"totalKeyRotations":$totalKeyRotations,"generatedAtMs":$generatedAtMs}"""
}

data class SentinelDashboardState(
    val serviceRunning: Boolean = false,
    val mode: SentinelMode = SentinelMode.DRY_RUN,
    val protectedDevices: Int = 0,
    val quarantinedDevices: Int = 0,
    val blockedThreats: Int = 0,
    val dnsBlocked24h: Int = 0,
    val avgLatencyMs: Double = 0.0,
    val packetLossPct: Double = 0.0,
    val backupThrottled: Boolean = false,
    val devices: List<DeviceUiEntry> = emptyList(),
    val recentPatches: List<PatchRecord> = emptyList(),
    val latestReport: SecurityReport? = null
) {
    fun navItem(): AuraCoreNavItem {
        val badge = when {
            !serviceRunning -> SentinelNavBadge.OFF
            quarantinedDevices > 0 || blockedThreats > 0 -> SentinelNavBadge.AMBER
            else -> SentinelNavBadge.GREEN
        }
        return AuraCoreNavItem(badge = badge)
    }
}
