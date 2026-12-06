package core.security.sentinel

import java.io.Closeable
import java.security.SecureRandom
import java.sql.Connection
import java.sql.DriverManager
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec
import kotlin.math.abs

data class TrafficSample(
    val deviceId: String,
    val appType: String,
    val bytesPerSec: Long,
    val destPort: Int,
    val failedHandshakes: Int = 0,
    val timestampMs: Long = System.currentTimeMillis()
)

data class AnomalyReport(
    val deviceId: String,
    val score: Double,
    val reasons: List<String>,
    val isThreat: Boolean
)

class BehavioralBaselineStore(
    dbPath: String = "sentinel_memory.db",
    private val guardBridge: AuraGuardBridge = AuraGuardBridge(),
    private val masterKey: SecretKey = SecretKeySpec(ByteArray(32).also { SecureRandom().nextBytes(it) }, "AES")
) : Closeable {
    private val conn: Connection = DriverManager.getConnection("jdbc:sqlite:$dbPath")

    init {
        conn.createStatement().use { st ->
            st.execute("PRAGMA journal_mode=WAL;")
            st.execute("PRAGMA synchronous=NORMAL;")
            st.execute(
                """
                CREATE TABLE IF NOT EXISTS device_baselines (
                    device_id TEXT PRIMARY KEY,
                    app_type TEXT NOT NULL,
                    sealed_profile BLOB NOT NULL,
                    updated_at INTEGER NOT NULL
                );
                """.trimIndent()
            )
            st.execute(
                """
                CREATE TABLE IF NOT EXISTS anomaly_events (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    device_id TEXT NOT NULL,
                    score REAL NOT NULL,
                    sealed_reasons BLOB NOT NULL,
                    created_at INTEGER NOT NULL
                );
                """.trimIndent()
            )
        }
    }

    @Synchronized
    fun recordAndScore(sample: TrafficSample): AnomalyReport {
        val existing = loadBaseline(sample.deviceId)
        val reasons = mutableListOf<String>()
        var score = 0.0

        if (existing == null) {
            saveBaseline(sample.deviceId, sample.appType, sample.bytesPerSec.toDouble(), 1, setOf(sample.destPort), sample.timestampMs)
            if (sample.failedHandshakes >= 3) {
                score += 0.85
                reasons += "repeated_failed_handshakes(${sample.failedHandshakes})"
                val sealedReasons = guardBridge.sealLocalData(masterKey, reasons.joinToString(",").toByteArray())
                conn.prepareStatement("INSERT INTO anomaly_events(device_id, score, sealed_reasons, created_at) VALUES(?,?,?,?)").use { ps ->
                    ps.setString(1, sample.deviceId)
                    ps.setDouble(2, score.coerceIn(0.0, 1.0))
                    ps.setBytes(3, sealedReasons)
                    ps.setLong(4, sample.timestampMs)
                    ps.executeUpdate()
                }
            }
            return AnomalyReport(sample.deviceId, score.coerceIn(0.0, 1.0), reasons, score >= 0.7)
        }

        val (avgBps, count, knownPorts) = existing
        if (avgBps > 0 && abs(sample.bytesPerSec - avgBps) > avgBps * 4.0) {
            score += 0.35
            reasons += "bandwidth_spike(${sample.bytesPerSec} vs avg ${avgBps.toLong()})"
        }
        if (sample.destPort !in knownPorts && count >= 3) {
            score += 0.45
            reasons += "unexpected_port(${sample.destPort})"
        }
        if (sample.failedHandshakes >= 3) {
            score += 0.65
            reasons += "mitm_or_bruteforce_handshakes(${sample.failedHandshakes})"
        }

        val boundedScore = score.coerceIn(0.0, 1.0)
        val isThreat = boundedScore >= 0.7

        if (isThreat) {
            val sealedReasons = guardBridge.sealLocalData(masterKey, reasons.joinToString(",").toByteArray())
            conn.prepareStatement("INSERT INTO anomaly_events(device_id, score, sealed_reasons, created_at) VALUES(?,?,?,?)").use { ps ->
                ps.setString(1, sample.deviceId)
                ps.setDouble(2, boundedScore)
                ps.setBytes(3, sealedReasons)
                ps.setLong(4, sample.timestampMs)
                ps.executeUpdate()
            }
        } else {
            val newCount = count + 1
            val newAvg = ((avgBps * count) + sample.bytesPerSec) / newCount
            saveBaseline(sample.deviceId, sample.appType, newAvg, newCount, knownPorts + sample.destPort, sample.timestampMs)
        }

        return AnomalyReport(sample.deviceId, boundedScore, reasons, isThreat)
    }

    @Synchronized
    fun recentAnomalyCount(): Int {
        conn.createStatement().use { st ->
            st.executeQuery("SELECT COUNT(*) FROM anomaly_events").use { rs ->
                return if (rs.next()) rs.getInt(1) else 0
            }
        }
    }

    private fun loadBaseline(deviceId: String): Triple<Double, Int, Set<Int>>? {
        conn.prepareStatement("SELECT sealed_profile FROM device_baselines WHERE device_id = ?").use { ps ->
            ps.setString(1, deviceId)
            ps.executeQuery().use { rs ->
                if (!rs.next()) return null
                val plain = String(guardBridge.openLocalData(masterKey, rs.getBytes(1)))
                val parts = plain.split("|")
                val avgBps = parts[0].toDouble()
                val count = parts[1].toInt()
                val ports = parts[2].split(",").mapNotNull { it.toIntOrNull() }.toSet()
                return Triple(avgBps, count, ports)
            }
        }
    }

    private fun saveBaseline(deviceId: String, appType: String, avgBps: Double, count: Int, ports: Set<Int>, ts: Long) {
        val plain = "$avgBps|$count|${ports.joinToString(",")}".toByteArray()
        val sealed = guardBridge.sealLocalData(masterKey, plain)
        conn.prepareStatement(
            """
            INSERT INTO device_baselines(device_id, app_type, sealed_profile, updated_at)
            VALUES(?,?,?,?)
            ON CONFLICT(device_id) DO UPDATE SET
                sealed_profile=excluded.sealed_profile,
                updated_at=excluded.updated_at;
            """.trimIndent()
        ).use { ps ->
            ps.setString(1, deviceId)
            ps.setString(2, appType)
            ps.setBytes(3, sealed)
            ps.setLong(4, ts)
            ps.executeUpdate()
        }
    }

    override fun close() {
        conn.close()
    }
}
