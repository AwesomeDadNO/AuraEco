package no.aura.connect.handoff

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import no.aura.connect.model.AuraJson
import no.aura.connect.model.AuraSnapshot
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions

/**
 * macOS / Windows / Linux Desktop local app-to-app handoff provider.
 * Stores AES-256-GCM sealed snapshots per app in `~/.aura/handoff/<packageId>.json` with `0600` POSIX permissions.
 */
class JvmLocalHandoffProvider(
    private val currentPackageId: String,
    private val currentDisplayName: String,
    private val baseDirOverride: File? = null,
) : LocalHandoffProvider {

    private val handoffDir: File by lazy {
        val dir = baseDirOverride ?: File(System.getProperty("user.home"), ".aura/handoff")
        if (!dir.exists()) dir.mkdirs()
        dir
    }

    override suspend fun discoverLocalApps(): List<InstalledAuraApp> = withContext(Dispatchers.IO) {
        val files = handoffDir.listFiles { file ->
            file.isFile && file.extension == "json" && file.nameWithoutExtension != currentPackageId
        } ?: return@withContext emptyList()

        files.mapNotNull { file ->
            runCatching {
                val raw = file.readText(Charsets.UTF_8)
                val sealed = runCatching { AuraJson.decodeFromString<EncryptedHandoffEnvelope>(raw) }.getOrNull()
                if (sealed != null && sealed.ciphertextBase64.isNotEmpty()) {
                    InstalledAuraApp(
                        packageId = file.nameWithoutExtension,
                        displayName = sealed.displayName.ifBlank { friendlyNameFor(file.nameWithoutExtension) },
                        activeProfileName = sealed.activeProfileName,
                        profileCount = sealed.profileCount,
                        hasPairedCore = sealed.hasPairedCore,
                        lastUpdatedAt = sealed.lastUpdatedAt,
                    )
                } else {
                    val snap = HandoffSnapshotMerger.deserialize(raw)
                    val activeProfile = snap.core.profiles
                        .find { it.id == snap.core.activeProfileId }?.name
                        ?: "Hovedprofil"
                    InstalledAuraApp(
                        packageId = file.nameWithoutExtension,
                        displayName = friendlyNameFor(file.nameWithoutExtension),
                        activeProfileName = activeProfile,
                        profileCount = snap.core.profiles.size,
                        hasPairedCore = snap.core.pairedCore != null,
                        lastUpdatedAt = snap.createdAt,
                    )
                }
            }.getOrNull()
        }.sortedByDescending { it.lastUpdatedAt }
    }

    override suspend fun importFromApp(packageId: String): Result<AuraSnapshot> = withContext(Dispatchers.IO) {
        runCatching {
            val targetFile = File(handoffDir, "$packageId.json")
            require(targetFile.exists()) { "Fant ingen handoff-fil for $packageId" }
            HandoffCrypto.unsealOrPlaintext(targetFile.readText(Charsets.UTF_8))
        }
    }

    override suspend fun publishLocalSnapshot(snapshot: AuraSnapshot): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val outFile = File(handoffDir, "$currentPackageId.json")
            val sealed = HandoffCrypto.seal(snapshot, currentDisplayName)
            outFile.writeText(AuraJson.encodeToString(sealed), Charsets.UTF_8)

            // Enforce owner-only 0600 permissions on macOS / Linux
            runCatching {
                Files.setPosixFilePermissions(
                    outFile.toPath(),
                    PosixFilePermissions.fromString("rw-------"),
                )
            }
            Unit
        }
    }

    private fun friendlyNameFor(packageId: String): String = when (packageId) {
        "no.aura.amp", "no.aura.amp.tv" -> "AuraAmp"
        "no.aura.box" -> "AuraBox"
        "no.aura.home" -> "AuraHome"
        "no.aura.studio" -> "AuraStudio"
        else -> packageId
    }
}

actual fun createDefaultLocalHandoffProvider(
    packageId: String,
    displayName: String,
): LocalHandoffProvider = JvmLocalHandoffProvider(packageId, displayName)
