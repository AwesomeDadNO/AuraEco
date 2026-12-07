package core.security.sentinel

import kotlinx.coroutines.delay
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList

data class SecurityFinding(
    val id: String,
    val description: String,
    val targetKey: String,
    val proposedValue: String
)

data class PatchRecord(
    val patchId: String,
    val findingId: String,
    val applied: Boolean,
    val rolledBack: Boolean,
    val signatureHex: String,
    val snapshotSha256: String = "",
    val timestampMs: Long = System.currentTimeMillis()
)

class SelfPatchingPipeline(
    private val guardBridge: AuraGuardBridge,
    private val configFile: File = File.createTempFile("auracore-cfg-", ".properties").apply {
        deleteOnExit()
        writeText("tls.min=1.3\npqc.enabled=true\n")
    },
    private val sandboxVerifier: (Map<String, String>) -> Boolean = { cfg -> cfg["pqc.enabled"] == "true" },
    private val healthCheck: () -> Boolean = { true }
) {
    private val history = CopyOnWriteArrayList<PatchRecord>()

    suspend fun runAuditAndPatchAsync(
        findings: List<SecurityFinding>,
        watchdogWindowMs: Long = 30_000L
    ): List<PatchRecord> {
        return findings.map { finding ->
            val currentMap = readConfigMap()
            val candidate = currentMap.toMutableMap().apply { put(finding.targetKey, finding.proposedValue) }

            if (!sandboxVerifier(candidate)) {
                val rec = PatchRecord("patch-${finding.id}", finding.id, applied = false, rolledBack = false, signatureHex = "")
                history.add(rec)
                return@map rec
            }

            val snapshotFile = File(configFile.parentFile, "${configFile.name}.snapshot.${finding.id}")
            configFile.copyTo(snapshotFile, overwrite = true)
            val snapshotHash = sha256Hex(snapshotFile.readBytes())

            val payload = "${finding.id}:${finding.targetKey}=${finding.proposedValue}:$snapshotHash".toByteArray()
            val signature = guardBridge.signLocalPayload(payload)
            check(guardBridge.verifyLocalPayload(payload, signature)) { "Hybrid Ed25519+ML-DSA-65 signature verification failed" }

            writeConfigMap(candidate)

            delay(watchdogWindowMs)
            val healthy = runCatching { healthCheck() }.getOrDefault(false)
            if (!healthy) {
                snapshotFile.copyTo(configFile, overwrite = true)
                check(sha256Hex(configFile.readBytes()) == snapshotHash) { "Snapshot integrity check failed during rollback" }
                val rec = PatchRecord(
                    patchId = "patch-${finding.id}",
                    findingId = finding.id,
                    applied = false,
                    rolledBack = true,
                    signatureHex = signature.joinToString("") { "%02x".format(it) },
                    snapshotSha256 = snapshotHash
                )
                history.add(rec)
                rec
            } else {
                val rec = PatchRecord(
                    patchId = "patch-${finding.id}",
                    findingId = finding.id,
                    applied = true,
                    rolledBack = false,
                    signatureHex = signature.joinToString("") { "%02x".format(it) },
                    snapshotSha256 = snapshotHash
                )
                history.add(rec)
                rec
            }
        }
    }

    fun currentConfig(): Map<String, String> = readConfigMap()
    fun patchLog(): List<PatchRecord> = history.toList()

    private fun readConfigMap(): Map<String, String> {
        if (!configFile.exists()) return emptyMap()
        return configFile.readLines()
            .filter { it.contains("=") && !it.startsWith("#") }
            .associate {
                val idx = it.indexOf('=')
                it.substring(0, idx).trim() to it.substring(idx + 1).trim()
            }
    }

    private fun writeConfigMap(map: Map<String, String>) {
        configFile.writeText(map.entries.joinToString("\n") { "${it.key}=${it.value}" } + "\n")
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
