package no.aura.connect.identity

import kotlinx.serialization.Serializable
import no.aura.connect.model.Platform
import no.aura.connect.util.currentTimeMillis
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/**
 * Platform cryptographic identity & registered devices.
 * Uses Ed25519 / X25519 keypair and UserRootID without requiring any server or email.
 */
@Serializable
data class RegisteredDevice(
    val deviceId: String,
    val name: String,
    val platform: Platform,
    val publicKeyEd25519Hex: String,
    val registeredAtMs: Long = currentTimeMillis(),
    val isRevoked: Boolean = false,
    val revokedAtMs: Long? = null,
)

@Serializable
data class LocalUserIdentity(
    val userRootId: String,
    val primaryPublicKeyHex: String,
    val primaryPrivateKeyHex: String? = null, // Stored locally only
    val displayName: String = "Aura User",
    val devices: List<RegisteredDevice> = emptyList(),
    val createdAtMs: Long = currentTimeMillis(),
) {
    fun revokeDevice(deviceId: String): LocalUserIdentity {
        val now = currentTimeMillis()
        val updated = devices.map { dev ->
            if (dev.deviceId == deviceId) {
                dev.copy(isRevoked = true, revokedAtMs = now)
            } else dev
        }
        return copy(devices = updated)
    }

    fun activeDevices(): List<RegisteredDevice> = devices.filter { !it.isRevoked }
}
