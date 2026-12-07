package core.security.sentinel

import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.SecretKey

data class DnsResolutionResult(
    val domain: String,
    val blocked: Boolean,
    val resolvedIp: String?,
    val reason: String? = null
)

class LocalAdGuardDnsEngine(
    private val guardBridge: AuraGuardBridge,
    private val baselineStore: BehavioralBaselineStore? = null,
    private val upstreamDoTServer: String = "1.1.1.1:853"
) {
    private val blockedDomains = ConcurrentHashMap.newKeySet<String>().apply {
        addAll(listOf("malware.c2.local", "tracker.telemetry.bad", "phishing.evil.net", "ads.doubleclick.net"))
    }

    fun saveEncryptedBlocklist(file: File, key: SecretKey) {
        val plain = blockedDomains.joinToString("\n").toByteArray()
        file.writeBytes(guardBridge.sealLocalData(key, plain))
    }

    fun loadEncryptedBlocklist(file: File, key: SecretKey) {
        if (!file.exists()) return
        val plain = String(guardBridge.openLocalData(key, file.readBytes()))
        plain.lines().map { it.trim().lowercase() }.filter { it.isNotEmpty() }.forEach {
            blockedDomains.add(it)
        }
    }

    fun addBlockedDomain(domain: String) {
        blockedDomains.add(domain.lowercase().trim())
    }

    fun resolveLocal(deviceId: String, domain: String): DnsResolutionResult {
        val normalized = domain.lowercase().trim()
        val isBlocked = blockedDomains.any { normalized == it || normalized.endsWith(".$it") }
        if (isBlocked) {
            baselineStore?.recordAndScore(
                TrafficSample(
                    deviceId = deviceId,
                    appType = "AdGuardDNS",
                    bytesPerSec = 0L,
                    destPort = 53,
                    failedHandshakes = 3
                )
            )
            return DnsResolutionResult(normalized, blocked = true, resolvedIp = "0.0.0.0", reason = "adguard_blocklist")
        }
        return DnsResolutionResult(normalized, blocked = false, resolvedIp = "127.0.0.1", reason = "local_dot($upstreamDoTServer)")
    }
}
