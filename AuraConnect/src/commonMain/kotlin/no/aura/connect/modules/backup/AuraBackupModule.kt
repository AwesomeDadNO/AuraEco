package no.aura.connect.modules.backup

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.encodeToJsonElement
import no.aura.connect.model.AuraJson
import no.aura.connect.model.Envelope
import no.aura.connect.modules.sync.ProfileBundle
import no.aura.connect.registry.AuraModule
import no.aura.connect.registry.AuraModuleContext
import no.aura.connect.transport.AuraCrypto
import no.aura.connect.util.currentTimeMillis
import kotlin.io.encoding.Base64

@Serializable
data class BackupSnapshot(
    val format: String = FORMAT_V1,
    val createdAtMs: Long = currentTimeMillis(),
    val originDeviceId: String,
    val bundles: List<ProfileBundle>,
    val metadata: Map<String, String> = emptyMap(),
    val checksumSha256: String = "",
) {
    companion object {
        const val FORMAT_V1: String = "aurabackup-v1"
    }
}

@Serializable
data class EncryptedBackupBlob(
    val format: String = BackupSnapshot.FORMAT_V1,
    val saltBase64: String,
    val ciphertextBase64: String,
    val createdAtMs: Long = currentTimeMillis(),
)

@Serializable
data class BackupRestoreResult(
    val ok: Boolean,
    val restoredProfiles: Int = 0,
    val error: String? = null,
)

/**
 * AuraBackup module (`backup.*`):
 * Export and restore full profile/settings snapshots over AuraConnect or as passphrase-encrypted blobs.
 */
class AuraBackupModule(
    private val snapshotSupplier: () -> List<ProfileBundle> = { emptyList() },
    private val onRestoreBundles: (List<ProfileBundle>) -> Int = { 0 },
) : AuraModule {

    override val id: String = MODULE_ID
    override val capabilities: Set<String> = setOf("backup.snapshot")

    private var ctx: AuraModuleContext? = null

    override fun onAttach(context: AuraModuleContext) {
        ctx = context
    }

    override fun onDetach() {
        ctx = null
    }

    /** Create a checksummed [BackupSnapshot] from local state. */
    suspend fun createSnapshot(metadata: Map<String, String> = emptyMap()): BackupSnapshot {
        val bundles = snapshotSupplier()
        val raw = AuraJson.encodeToString(bundles).encodeToByteArray()
        return BackupSnapshot(
            originDeviceId = ctx?.localDevice?.id ?: "local",
            bundles = bundles,
            metadata = metadata,
            checksumSha256 = AuraCrypto.sha256Hex(raw),
        )
    }

    /** Encrypt a [BackupSnapshot] with AES-256-GCM derived from [passphrase] via HKDF-SHA256. */
    suspend fun encryptSnapshot(snapshot: BackupSnapshot, passphrase: String): EncryptedBackupBlob {
        val salt = AuraCrypto.randomBytes(16)
        val key = AuraCrypto.hkdfSha256(
            ikm = passphrase.encodeToByteArray(),
            salt = salt,
            info = "aurabackup-v1-key".encodeToByteArray(),
            outputSizeBytes = 32,
        )
        val plain = AuraJson.encodeToString(snapshot).encodeToByteArray()
        val sealed = AuraCrypto.aesGcmEncrypt(
            keyBytes = key,
            plaintext = plain,
            associatedData = BackupSnapshot.FORMAT_V1.encodeToByteArray(),
        )
        return EncryptedBackupBlob(
            saltBase64 = Base64.encode(salt),
            ciphertextBase64 = Base64.encode(sealed),
            createdAtMs = snapshot.createdAtMs,
        )
    }

    /** Decrypt and integrity-verify an [EncryptedBackupBlob] using [passphrase]. */
    suspend fun decryptSnapshot(blob: EncryptedBackupBlob, passphrase: String): Result<BackupSnapshot> = runCatching {
        val salt = Base64.decode(blob.saltBase64)
        val key = AuraCrypto.hkdfSha256(
            ikm = passphrase.encodeToByteArray(),
            salt = salt,
            info = "aurabackup-v1-key".encodeToByteArray(),
            outputSizeBytes = 32,
        )
        val plain = AuraCrypto.aesGcmDecrypt(
            keyBytes = key,
            ciphertextWithIvAndTag = Base64.decode(blob.ciphertextBase64),
            associatedData = blob.format.encodeToByteArray(),
        )
        val snapshot = AuraJson.decodeFromString<BackupSnapshot>(plain.decodeToString())
        val expectedHash = AuraCrypto.sha256Hex(AuraJson.encodeToString(snapshot.bundles).encodeToByteArray())
        if (snapshot.checksumSha256.isNotEmpty() && snapshot.checksumSha256 != expectedHash) {
            error("Backup checksum mismatch")
        }
        snapshot
    }

    /** Request a live [BackupSnapshot] from [targetId] (typically `"core"`). */
    suspend fun requestBackup(targetId: String = Envelope.TARGET_CORE): BackupSnapshot? {
        val context = ctx ?: return null
        val reply = context.request(
            Envelope(
                senderId = context.localDevice.id,
                targetId = targetId,
                module = MODULE_ID,
                action = ACTION_EXPORT,
            )
        ) ?: return null
        return runCatching { reply.decodePayload<BackupSnapshot>() }.getOrNull()
    }

    /** Push a [BackupSnapshot] to [targetId] for restoration. */
    suspend fun restoreOnPeer(targetId: String, snapshot: BackupSnapshot): BackupRestoreResult? {
        val context = ctx ?: return null
        val reply = context.request(
            Envelope.create(
                senderId = context.localDevice.id,
                targetId = targetId,
                module = MODULE_ID,
                action = ACTION_RESTORE,
                payload = snapshot,
            )
        ) ?: return null
        return runCatching { reply.decodePayload<BackupRestoreResult>() }.getOrNull()
    }

    override suspend fun handle(envelope: Envelope): Envelope? {
        val context = ctx ?: return null
        return when (envelope.action) {
            ACTION_EXPORT -> {
                val snapshot = createSnapshot()
                envelope.reply(
                    fromDeviceId = context.localDevice.id,
                    action = "$ACTION_EXPORT.reply",
                    payload = AuraJson.encodeToJsonElement(snapshot),
                )
            }

            ACTION_RESTORE -> {
                val snapshot = runCatching { envelope.decodePayload<BackupSnapshot>() }.getOrNull()
                if (snapshot == null) {
                    return envelope.reply(
                        fromDeviceId = context.localDevice.id,
                        action = "$ACTION_RESTORE.reply",
                        payload = AuraJson.encodeToJsonElement(
                            BackupRestoreResult(ok = false, error = "Invalid snapshot payload")
                        ),
                    )
                }
                val expectedHash = AuraCrypto.sha256Hex(AuraJson.encodeToString(snapshot.bundles).encodeToByteArray())
                if (snapshot.checksumSha256.isNotEmpty() && snapshot.checksumSha256 != expectedHash) {
                    return envelope.reply(
                        fromDeviceId = context.localDevice.id,
                        action = "$ACTION_RESTORE.reply",
                        payload = AuraJson.encodeToJsonElement(
                            BackupRestoreResult(ok = false, error = "Checksum mismatch")
                        ),
                    )
                }
                val count = onRestoreBundles(snapshot.bundles)
                envelope.reply(
                    fromDeviceId = context.localDevice.id,
                    action = "$ACTION_RESTORE.reply",
                    payload = AuraJson.encodeToJsonElement(
                        BackupRestoreResult(ok = true, restoredProfiles = count)
                    ),
                )
            }

            else -> null
        }
    }

    companion object {
        const val MODULE_ID: String = "backup"
        const val ACTION_EXPORT: String = "export"
        const val ACTION_RESTORE: String = "restore"
    }
}
