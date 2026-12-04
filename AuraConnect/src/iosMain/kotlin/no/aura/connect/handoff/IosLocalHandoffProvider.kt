package no.aura.connect.handoff

import kotlinx.serialization.encodeToString
import no.aura.connect.model.AuraJson
import no.aura.connect.model.AuraSnapshot
import platform.Foundation.NSUserDefaults

/**
 * iOS / iPadOS local app-to-app handoff provider backed by the shared App Group container
 * (`group.no.aura.shared`). All snapshots are sealed with AES-256-GCM before being persisted.
 */
class IosLocalHandoffProvider(
    private val currentPackageId: String,
    private val currentDisplayName: String,
    appGroupSuite: String = APP_GROUP_SUITE,
) : LocalHandoffProvider {

    private val defaults: NSUserDefaults = NSUserDefaults(suiteName = appGroupSuite)

    override suspend fun discoverLocalApps(): List<InstalledAuraApp> {
        val dict = defaults.dictionaryRepresentation()
        return dict.keys
            .mapNotNull { it as? String }
            .filter { it.startsWith(KEY_PREFIX) }
            .map { it.removePrefix(KEY_PREFIX) }
            .filter { it != currentPackageId }
            .mapNotNull { pkg ->
                val raw = defaults.stringForKey(KEY_PREFIX + pkg) ?: return@mapNotNull null
                val sealed = runCatching { AuraJson.decodeFromString<EncryptedHandoffEnvelope>(raw) }.getOrNull()
                    ?: return@mapNotNull null
                InstalledAuraApp(
                    packageId = pkg,
                    displayName = sealed.displayName.ifBlank { pkg },
                    activeProfileName = sealed.activeProfileName,
                    profileCount = sealed.profileCount,
                    hasPairedCore = sealed.hasPairedCore,
                    lastUpdatedAt = sealed.lastUpdatedAt,
                )
            }
            .sortedByDescending { it.lastUpdatedAt }
    }

    override suspend fun importFromApp(packageId: String): Result<AuraSnapshot> = runCatching {
        val raw = defaults.stringForKey(KEY_PREFIX + packageId)
            ?: error("No local handoff snapshot found for $packageId")
        HandoffCrypto.unsealOrPlaintext(raw)
    }

    override suspend fun publishLocalSnapshot(snapshot: AuraSnapshot): Result<Unit> = runCatching {
        val sealed = HandoffCrypto.seal(snapshot, currentDisplayName)
        defaults.setObject(AuraJson.encodeToString(sealed), forKey = KEY_PREFIX + currentPackageId)
        defaults.synchronize()
    }

    companion object {
        const val APP_GROUP_SUITE: String = "group.no.aura.shared"
        private const val KEY_PREFIX: String = "aurahandoff.app."
    }
}

actual fun createDefaultLocalHandoffProvider(
    packageId: String,
    displayName: String,
): LocalHandoffProvider = IosLocalHandoffProvider(packageId, displayName)
