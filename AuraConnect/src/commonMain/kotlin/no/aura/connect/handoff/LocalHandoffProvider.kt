package no.aura.connect.handoff

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonNull
import no.aura.connect.model.AuraJson
import no.aura.connect.model.AuraProfile
import no.aura.connect.model.AuraSnapshot
import no.aura.connect.model.TrustedPeerDevice
import no.aura.connect.transport.AuraCrypto
import kotlin.io.encoding.Base64

@Serializable
data class InstalledAuraApp(
    val packageId: String,
    val displayName: String,
    val activeProfileName: String,
    val profileCount: Int,
    val hasPairedCore: Boolean,
    val lastUpdatedAt: Long,
)

/**
 * On-device app-to-app handoff contract enabling zero-friction onboarding & Settings import:
 *  - Android / Google TV: signature-protected `ContentProvider` (`no.aura.permission.HANDOFF_DATA`)
 *  - iOS / iPadOS: App Group shared container (`group.no.aura.shared`) / URL handoff
 *  - macOS / Desktop JVM: user-private `~/.aura/handoff/` (`0600`)
 */
interface LocalHandoffProvider {
    /** Discover other Aura apps installed on the same physical device that have published a snapshot. */
    suspend fun discoverLocalApps(): List<InstalledAuraApp>

    /** Read and decrypt the full [AuraSnapshot] exported by [packageId]. */
    suspend fun importFromApp(packageId: String): Result<AuraSnapshot>

    /** Encrypt and publish this app's [AuraSnapshot] so sister Aura apps on the device can import it. */
    suspend fun publishLocalSnapshot(snapshot: AuraSnapshot): Result<Unit>
}

/** Selective checkboxes presented during onboarding and in Settings → Profile & AuraConnect. */
data class HandoffImportOptions(
    val includeProfilesAndTokens: Boolean = true,
    val includeCorePairing: Boolean = true,
    val includeGlobalPreferences: Boolean = true,
    val moduleKeysToImport: Set<String> = emptySet(),
)

/** Encrypted envelope written to local handoff files / ContentProvider so tokens never sit in plaintext. */
@Serializable
data class EncryptedHandoffEnvelope(
    val format: String = FORMAT_V1,
    val displayName: String,
    val activeProfileName: String,
    val profileCount: Int,
    val hasPairedCore: Boolean,
    val lastUpdatedAt: Long,
    val saltBase64: String,
    val ciphertextBase64: String,
) {
    companion object {
        const val FORMAT_V1: String = "aurahandoff-v1"
    }
}

object HandoffCrypto {
    // Ecosystem-scoped local seal key material (combined with per-write random salt via HKDF-SHA256)
    private const val ECOSYSTEM_IKM = "no.aura.connect.handoff.seal.v1|signature-protected-local"

    suspend fun seal(snapshot: AuraSnapshot, displayName: String): EncryptedHandoffEnvelope {
        val salt = AuraCrypto.randomBytes(16)
        val key = deriveKey(salt)
        val plain = HandoffSnapshotMerger.serialize(snapshot).encodeToByteArray()
        val sealed = AuraCrypto.aesGcmEncrypt(
            keyBytes = key,
            plaintext = plain,
            associatedData = EncryptedHandoffEnvelope.FORMAT_V1.encodeToByteArray(),
        )
        val activeProfileName = snapshot.core.profiles
            .firstOrNull { it.id == snapshot.core.activeProfileId }?.name
            ?: snapshot.core.profiles.firstOrNull()?.name
            ?: "Hovedprofil"
        return EncryptedHandoffEnvelope(
            displayName = displayName,
            activeProfileName = activeProfileName,
            profileCount = snapshot.core.profiles.size,
            hasPairedCore = snapshot.core.pairedCore != null,
            lastUpdatedAt = snapshot.createdAt,
            saltBase64 = Base64.encode(salt),
            ciphertextBase64 = Base64.encode(sealed),
        )
    }

    suspend fun unseal(envelope: EncryptedHandoffEnvelope): AuraSnapshot {
        val salt = Base64.decode(envelope.saltBase64)
        val key = deriveKey(salt)
        val plain = AuraCrypto.aesGcmDecrypt(
            keyBytes = key,
            ciphertextWithIvAndTag = Base64.decode(envelope.ciphertextBase64),
            associatedData = envelope.format.encodeToByteArray(),
        )
        return HandoffSnapshotMerger.deserialize(plain.decodeToString())
    }

    suspend fun unsealOrPlaintext(raw: String): AuraSnapshot {
        val trimmed = raw.trim()
        val encrypted = runCatching { AuraJson.decodeFromString<EncryptedHandoffEnvelope>(trimmed) }.getOrNull()
        if (encrypted != null && encrypted.ciphertextBase64.isNotEmpty()) {
            return unseal(encrypted)
        }
        return HandoffSnapshotMerger.deserialize(trimmed)
    }

    private suspend fun deriveKey(salt: ByteArray): ByteArray =
        AuraCrypto.hkdfSha256(
            ikm = ECOSYSTEM_IKM.encodeToByteArray(),
            salt = salt,
            info = EncryptedHandoffEnvelope.FORMAT_V1.encodeToByteArray(),
            outputSizeBytes = 32,
        )
}

object HandoffSnapshotMerger {
    fun serialize(snapshot: AuraSnapshot): String = AuraJson.encodeToString(snapshot)
    fun deserialize(raw: String): AuraSnapshot = AuraJson.decodeFromString(raw)

    /**
     * Selective import merge used during onboarding and Settings import.
     */
    fun mergeIntoLocal(
        local: AuraSnapshot,
        imported: AuraSnapshot,
        options: HandoffImportOptions = HandoffImportOptions(),
    ): AuraSnapshot {
        val mergedCore = local.core.copy(
            activeProfileId = if (options.includeProfilesAndTokens && imported.core.activeProfileId.isNotBlank()) {
                imported.core.activeProfileId
            } else {
                local.core.activeProfileId
            },
            profiles = if (options.includeProfilesAndTokens) {
                mergeProfilesLww(local.core.profiles, imported.core.profiles)
            } else {
                local.core.profiles
            },
            pairedCore = if (options.includeCorePairing && imported.core.pairedCore != null) {
                imported.core.pairedCore
            } else {
                local.core.pairedCore
            },
            trustedPeers = mergeTrustedPeers(local.core.trustedPeers, imported.core.trustedPeers),
            globalPreferences = if (options.includeGlobalPreferences &&
                imported.core.globalPreferences.updatedAt >= local.core.globalPreferences.updatedAt
            ) {
                imported.core.globalPreferences
            } else {
                local.core.globalPreferences
            },
        )

        val mergedModules = LinkedHashMap(local.modules)
        for (key in options.moduleKeysToImport) {
            val value = imported.modules[key]
            if (value != null && value != JsonNull) {
                mergedModules[key] = value
            }
        }

        return local.copy(
            snapshotId = "local_import_${imported.snapshotId}",
            createdAt = maxOf(local.createdAt, imported.createdAt),
            core = mergedCore,
            modules = mergedModules,
        )
    }

    /**
     * Authoritative Smart Merge (1-to-1 with AuraCore Go `Store.MergeAndSave`):
     *  - `core.globalPreferences` merged via Last-Write-Wins (`updatedAt`)
     *  - `core.profiles` merged per `profileId` with independent LWW for `credentials.updatedAt`
     *  - `core.trustedPeers` deduplicated by `deviceId`
     *  - `modules` merged per isolated namespace key (`"amp"`, `"box"`, `"home"`, `"sports"`) so
     *    updating one module never deletes another app's module pocket.
     */
    fun smartMerge(current: AuraSnapshot, incoming: AuraSnapshot): AuraSnapshot {
        val mergedPrefs = if (incoming.core.globalPreferences.updatedAt >= current.core.globalPreferences.updatedAt) {
            incoming.core.globalPreferences
        } else {
            current.core.globalPreferences
        }
        val mergedCore = current.core.copy(
            activeProfileId = incoming.core.activeProfileId.ifBlank { current.core.activeProfileId },
            profiles = mergeProfilesLww(current.core.profiles, incoming.core.profiles),
            pairedCore = incoming.core.pairedCore ?: current.core.pairedCore,
            trustedPeers = mergeTrustedPeers(current.core.trustedPeers, incoming.core.trustedPeers),
            globalPreferences = mergedPrefs,
        )

        val mergedModules = LinkedHashMap(current.modules)
        for ((key, value) in incoming.modules) {
            if (value != JsonNull) {
                mergedModules[key] = value
            }
        }

        return current.copy(
            snapshotId = incoming.snapshotId.ifBlank { current.snapshotId },
            createdAt = maxOf(current.createdAt, incoming.createdAt),
            sourceApp = incoming.sourceApp.ifBlank { current.sourceApp },
            sourceDeviceId = incoming.sourceDeviceId.ifBlank { current.sourceDeviceId },
            core = mergedCore,
            modules = mergedModules,
        )
    }

    private fun mergeProfilesLww(
        existingList: List<AuraProfile>,
        incomingList: List<AuraProfile>,
    ): List<AuraProfile> {
        val byId = LinkedHashMap<String, AuraProfile>()
        existingList.forEach { byId[it.id] = it }
        for (inc in incomingList) {
            val prev = byId[inc.id]
            if (prev == null) {
                byId[inc.id] = inc
                continue
            }
            val base = if (inc.updatedAt >= prev.updatedAt) {
                prev.copy(
                    name = inc.name,
                    role = inc.role,
                    avatarKey = inc.avatarKey ?: prev.avatarKey,
                    customAvatarBase64 = inc.customAvatarBase64 ?: prev.customAvatarBase64,
                    updatedAt = inc.updatedAt,
                )
            } else {
                prev
            }
            val creds = if (inc.credentials.updatedAt >= prev.credentials.updatedAt) {
                inc.credentials
            } else {
                prev.credentials
            }
            byId[inc.id] = base.copy(credentials = creds)
        }
        return byId.values.toList()
    }

    private fun mergeTrustedPeers(
        existing: List<TrustedPeerDevice>,
        incoming: List<TrustedPeerDevice>,
    ): List<TrustedPeerDevice> {
        val byId = LinkedHashMap<String, TrustedPeerDevice>()
        existing.forEach { byId[it.deviceId] = it }
        incoming.forEach { byId[it.deviceId] = it }
        return byId.values.toList()
    }
}

/** Shared in-memory device registry for testing app-to-app handoff in `commonTest`. */
class InMemoryHandoffDeviceBus {
    private val envelopes = LinkedHashMap<String, EncryptedHandoffEnvelope>()

    internal fun put(packageId: String, env: EncryptedHandoffEnvelope) {
        envelopes[packageId] = env
    }

    internal fun get(packageId: String): EncryptedHandoffEnvelope? = envelopes[packageId]

    internal fun allExcept(selfPackageId: String): List<Pair<String, EncryptedHandoffEnvelope>> =
        envelopes.entries.filter { it.key != selfPackageId }.map { it.key to it.value }
}

class InMemoryLocalHandoffProvider(
    private val currentPackageId: String,
    private val currentDisplayName: String,
    private val bus: InMemoryHandoffDeviceBus = InMemoryHandoffDeviceBus(),
) : LocalHandoffProvider {
    override suspend fun discoverLocalApps(): List<InstalledAuraApp> =
        bus.allExcept(currentPackageId).map { (pkg, env) ->
            InstalledAuraApp(
                packageId = pkg,
                displayName = env.displayName,
                activeProfileName = env.activeProfileName,
                profileCount = env.profileCount,
                hasPairedCore = env.hasPairedCore,
                lastUpdatedAt = env.lastUpdatedAt,
            )
        }.sortedByDescending { it.lastUpdatedAt }

    override suspend fun importFromApp(packageId: String): Result<AuraSnapshot> = runCatching {
        val env = bus.get(packageId) ?: error("No local snapshot published by $packageId")
        HandoffCrypto.unseal(env)
    }

    override suspend fun publishLocalSnapshot(snapshot: AuraSnapshot): Result<Unit> = runCatching {
        val sealed = HandoffCrypto.seal(snapshot, currentDisplayName)
        bus.put(currentPackageId, sealed)
    }
}

/** Platform default [LocalHandoffProvider]. */
expect fun createDefaultLocalHandoffProvider(
    packageId: String = "no.aura.app",
    displayName: String = "Aura",
): LocalHandoffProvider
