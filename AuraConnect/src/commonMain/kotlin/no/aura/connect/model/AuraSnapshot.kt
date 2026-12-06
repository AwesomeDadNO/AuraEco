package no.aura.connect.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement

/**
 * Extensible ecosystem-wide snapshot for AuraConnect (1-to-1 JSON contract with AuraCore Go).
 *
 * Divided into:
 *  - [core]: Shared profiles, profile-bound service credentials, AuraCore pairing keys,
 *    trusted peers, and global preferences.
 *  - [modules]: Isolated per-app / per-module JSON pockets (`"amp"`, `"box"`, `"home"`, `"sports"`)
 *    so apps never overwrite or destroy each other's settings on import or sync.
 */
@Serializable
data class AuraSnapshot(
    val schemaVersion: Int = 1,
    val snapshotId: String,
    val createdAt: Long,
    val sourceApp: String,
    val sourceDeviceId: String,
    val core: CoreBundle,
    val modules: Map<String, JsonElement> = emptyMap(),
) {
    /** Decode a typed module bundle stored under [moduleKey] (e.g. `"amp"`, `"box"`, `"home"`). */
    inline fun <reified T> decodeModule(moduleKey: String): T? {
        val raw = modules[moduleKey] ?: return null
        return runCatching { AuraJson.decodeFromJsonElement<T>(raw) }.getOrNull()
    }

    /** Return a copy with [bundle] encoded into [modules]`[moduleKey]` without touching other modules. */
    inline fun <reified T> withModule(moduleKey: String, bundle: T): AuraSnapshot =
        copy(modules = modules + (moduleKey to AuraJson.encodeToJsonElement(bundle)))
}

@Serializable
data class CoreBundle(
    val activeProfileId: String,
    val profiles: List<AuraProfile>,
    val pairedCore: PairedCoreCredentials? = null,
    val trustedPeers: List<TrustedPeerDevice> = emptyList(),
    val globalPreferences: GlobalPreferences = GlobalPreferences(),
)

@Serializable
data class AuraProfile(
    val id: String,
    val name: String,
    val role: ProfileRole = ProfileRole.MEMBER,
    val avatarKey: String? = null,
    val customAvatarBase64: String? = null,
    val updatedAt: Long,
    val credentials: ProfileCredentials = ProfileCredentials(),
)

@Serializable
enum class ProfileRole {
    ADMIN,
    MEMBER,
    GUEST,
}

@Serializable
data class ProfileCredentials(
    val deezerArl: String? = null,
    val spotifyRefreshToken: String? = null,
    val torboxApiKey: String? = null,
    val simklToken: String? = null,
    val updatedAt: Long = 0L,
)

@Serializable
data class PairedCoreCredentials(
    val coreDeviceId: String,
    val coreName: String,
    val lanUrl: String,
    val tailscaleUrl: String? = null,
    val clientPrivateKeyBase64: String,
    val corePublicKeyBase64: String,
    val tlsCertFingerprint: String? = null,
)

@Serializable
data class TrustedPeerDevice(
    val deviceId: String,
    val name: String,
    val platform: String,
    val sharedSecretBase64: String,
    val host: String = "",
    val port: Int = 0,
)

@Serializable
data class GlobalPreferences(
    val themeId: String = "nordic_pine_orange",
    val language: String = "en",
    val screensaverIdleSeconds: Int = 300,
    val updatedAt: Long = 0L,
)
