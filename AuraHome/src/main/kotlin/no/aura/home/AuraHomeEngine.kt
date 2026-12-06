package no.aura.home

import java.io.Closeable
import java.security.SecureRandom
import java.sql.Connection
import java.sql.DriverManager
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

enum class DeviceKind { LIGHT, SMART_PLUG, DOOR_LOCK, THERMOSTAT, CAMERA }
enum class LocalAdapter { MATTER_LOCAL, LAN_BRIDGE, GOOGLE_HOME_LOCAL }

data class HomeDevice(
    val id: String,
    val room: String,
    val name: String,
    val kind: DeviceKind,
    val adapter: LocalAdapter,
    val isOn: Boolean = false,
    val level: Int = 100,
    val locked: Boolean = true
)

data class SealedHomeCommand(
    val deviceId: String,
    val qosTag: String,
    val ciphertext: ByteArray
)

fun interface LocalHomeAdapter {
    fun dispatch(command: SealedHomeCommand): Boolean
}

class AuraHomeEngine(
    dbPath: String = "aurahome_state.db",
    private val masterKey: SecretKey = SecretKeySpec(ByteArray(32).also { SecureRandom().nextBytes(it) }, "AES"),
    private val adapterDispatcher: LocalHomeAdapter = LocalHomeAdapter { true }
) : Closeable {
    private val rng = SecureRandom()
    private val conn: Connection = DriverManager.getConnection("jdbc:sqlite:$dbPath")

    init {
        conn.createStatement().use { st ->
            st.execute("PRAGMA journal_mode=WAL;")
            st.execute("PRAGMA synchronous=NORMAL;")
            st.execute(
                """
                CREATE TABLE IF NOT EXISTS home_devices (
                    id TEXT PRIMARY KEY,
                    room TEXT NOT NULL,
                    sealed_state BLOB NOT NULL,
                    updated_at INTEGER NOT NULL
                );
                """.trimIndent()
            )
            st.execute(
                """
                CREATE TABLE IF NOT EXISTS home_scenes (
                    name TEXT PRIMARY KEY,
                    sealed_actions BLOB NOT NULL,
                    updated_at INTEGER NOT NULL
                );
                """.trimIndent()
            )
        }
    }

    @Synchronized
    fun upsertDevice(device: HomeDevice) {
        val plain = "${device.name}|${device.kind}|${device.adapter}|${device.isOn}|${device.level}|${device.locked}".toByteArray()
        val sealed = seal(plain)
        conn.prepareStatement(
            """
            INSERT INTO home_devices(id, room, sealed_state, updated_at) VALUES(?,?,?,?)
            ON CONFLICT(id) DO UPDATE SET room=excluded.room, sealed_state=excluded.sealed_state, updated_at=excluded.updated_at;
            """.trimIndent()
        ).use { ps ->
            ps.setString(1, device.id)
            ps.setString(2, device.room)
            ps.setBytes(3, sealed)
            ps.setLong(4, System.currentTimeMillis())
            ps.executeUpdate()
        }
    }

    @Synchronized
    fun listDevices(): List<HomeDevice> {
        val out = mutableListOf<HomeDevice>()
        conn.createStatement().use { st ->
            st.executeQuery("SELECT id, room, sealed_state FROM home_devices ORDER BY room, id").use { rs ->
                while (rs.next()) {
                    val parts = String(open(rs.getBytes(3))).split("|")
                    out += HomeDevice(
                        id = rs.getString(1),
                        room = rs.getString(2),
                        name = parts[0],
                        kind = DeviceKind.valueOf(parts[1]),
                        adapter = LocalAdapter.valueOf(parts[2]),
                        isOn = parts[3].toBoolean(),
                        level = parts[4].toInt(),
                        locked = parts[5].toBoolean()
                    )
                }
            }
        }
        return out
    }

    fun sendDeviceCommand(deviceId: String, action: String): Boolean {
        val dev = listDevices().firstOrNull { it.id == deviceId } ?: return false
        val qos = if (dev.kind == DeviceKind.DOOR_LOCK || dev.kind == DeviceKind.CAMERA) "REALTIME_CONTROL" else "LOCAL_HOME"
        val sealed = seal("$deviceId|$action|${dev.adapter}".toByteArray())
        return adapterDispatcher.dispatch(SealedHomeCommand(deviceId, qos, sealed))
    }

    @Synchronized
    fun triggerCinemaMode(livingRoomLightId: String, frontDoorLockId: String): Boolean {
        val devices = listDevices().associateBy { it.id }
        val light = devices[livingRoomLightId] ?: return false
        val lock = devices[frontDoorLockId] ?: return false

        upsertDevice(light.copy(isOn = true, level = 15))
        upsertDevice(lock.copy(locked = true))

        val lightOk = sendDeviceCommand(light.id, "DIM:15")
        val lockOk = sendDeviceCommand(lock.id, "LOCK:VERIFY")

        val sceneSealed = seal("cinema_mode:$livingRoomLightId=15,$frontDoorLockId=LOCKED".toByteArray())
        conn.prepareStatement(
            "INSERT INTO home_scenes(name, sealed_actions, updated_at) VALUES(?,?,?) ON CONFLICT(name) DO UPDATE SET sealed_actions=excluded.sealed_actions, updated_at=excluded.updated_at;"
        ).use { ps ->
            ps.setString(1, "cinema_mode")
            ps.setBytes(2, sceneSealed)
            ps.setLong(3, System.currentTimeMillis())
            ps.executeUpdate()
        }
        return lightOk && lockOk
    }

    fun decryptCommand(cmd: SealedHomeCommand): String = String(open(cmd.ciphertext))

    private fun seal(plaintext: ByteArray): ByteArray {
        val iv = ByteArray(12).also { rng.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, masterKey, GCMParameterSpec(128, iv))
        return iv + cipher.doFinal(plaintext)
    }

    private fun open(sealed: ByteArray): ByteArray {
        val iv = sealed.copyOfRange(0, 12)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, masterKey, GCMParameterSpec(128, iv))
        return cipher.doFinal(sealed.copyOfRange(12, sealed.size))
    }

    override fun close() {
        conn.close()
    }
}
