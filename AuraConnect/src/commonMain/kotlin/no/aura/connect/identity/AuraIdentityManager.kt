package no.aura.connect.identity

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import no.aura.connect.model.Platform
import no.aura.connect.util.currentTimeMillis

/**
 * Universal User & Connection state for Aura apps.
 * Exposes clean status to UI: Local (LAN), Direct (AuraCore), or Offline.
 */
enum class AuraConnectionStatus {
    LOCAL_LAN,
    DIRECT_AURACORE,
    OFFLINE,
}

object AuraIdentityManager {
    private val _currentIdentity = MutableStateFlow<LocalUserIdentity?>(null)
    val currentIdentity: StateFlow<LocalUserIdentity?> = _currentIdentity.asStateFlow()

    private val _connectionStatus = MutableStateFlow(AuraConnectionStatus.OFFLINE)
    val connectionStatus: StateFlow<AuraConnectionStatus> = _connectionStatus.asStateFlow()

    private val _endpointProfile = MutableStateFlow<UniversalEndpointProfile?>(null)
    val endpointProfile: StateFlow<UniversalEndpointProfile?> = _endpointProfile.asStateFlow()

    fun initializeOrCreateIdentity(displayName: String = "Aura User"): LocalUserIdentity {
        val existing = _currentIdentity.value
        if (existing != null) return existing

        val rootId = "user_root_" + currentTimeMillis().toString(16)
        val newIdentity = LocalUserIdentity(
            userRootId = rootId,
            primaryPublicKeyHex = "ed25519_" + rootId.takeLast(12),
            primaryPrivateKeyHex = "priv_" + rootId.takeLast(12),
            displayName = displayName,
            devices = listOf(
                RegisteredDevice(
                    deviceId = "dev_" + currentTimeMillis().toString(16),
                    name = "This Device",
                    platform = Platform.ANDROID,
                    publicKeyEd25519Hex = "ed25519_" + rootId.takeLast(12),
                )
            )
        )
        _currentIdentity.value = newIdentity
        return newIdentity
    }

    fun setIdentity(identity: LocalUserIdentity) {
        _currentIdentity.value = identity
    }

    fun updateStatus(status: AuraConnectionStatus) {
        _connectionStatus.value = status
    }

    fun setEndpointProfile(profile: UniversalEndpointProfile) {
        _endpointProfile.value = profile
    }

    fun revokeDevice(deviceId: String) {
        val current = _currentIdentity.value ?: return
        _currentIdentity.value = current.revokeDevice(deviceId)
    }
}
