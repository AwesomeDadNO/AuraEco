package no.aura.connect.handoff

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Binder
import android.os.Process
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import no.aura.connect.model.AuraJson
import no.aura.connect.model.AuraSnapshot
import java.io.File

internal val KNOWN_AURA_PACKAGES = setOf(
    "com.aura.amp",
    "com.aura.amp.tv",
    "no.aura.amp",
    "no.aura.amp.tv",
    "no.aura.box",
    "no.aura.box.preview",
    "no.aura.box.tablet",
    "no.aura.box.tablet.preview",
    "no.aura.box.tv",
    "no.aura.entertainment.preview",
    "no.aura.os.tv",
    "no.aura.os.tv.v2demo",
    "no.aura.connect.remote",
    "no.aura.home",
    "no.aura.studio",
)

/**
 * Signature-protected ContentProvider inherited automatically by every Android / Google TV Aura app.
 * Serves the app's AES-256-GCM sealed [EncryptedHandoffEnvelope] to sister Aura apps signed with
 * the same certificate.
 */
class AuraHandoffContentProvider : ContentProvider() {
    override fun onCreate(): Boolean {
        context?.applicationContext?.let { AndroidHandoffRegistry.appContext = it }
        return true
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? {
        val ctx = context ?: return null
        if (!isAuthorizedCaller(ctx)) return null
        val file = File(ctx.filesDir, HANDOFF_FILE_NAME)
        if (!file.exists()) {
            val built = runCatching {
                runBlocking { AndroidHandoffRegistry.liveSnapshotSupplier?.invoke() }
            }.getOrNull()
            if (built != null) {
                runCatching {
                    val label = AndroidHandoffRegistry.displayNameOverride
                        ?: runCatching { ctx.applicationInfo.loadLabel(ctx.packageManager).toString() }.getOrDefault(ctx.packageName)
                    val sealed = runBlocking { HandoffCrypto.seal(built, label) }
                    file.writeText(AuraJson.encodeToString(sealed), Charsets.UTF_8)
                }
            }
        }
        if (!file.exists()) return null

        val rawText = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return null
        val env = runCatching { AuraJson.decodeFromString<EncryptedHandoffEnvelope>(rawText) }.getOrNull()
            ?: return null

        val appLabel = env.displayName.ifBlank {
            runCatching { ctx.applicationInfo.loadLabel(ctx.packageManager).toString() }.getOrDefault(ctx.packageName)
        }

        val cursor = MatrixCursor(
            arrayOf("displayName", "activeProfileName", "profileCount", "hasPairedCore", "lastUpdatedAt", "envelopeJson")
        )
        cursor.addRow(
            arrayOf<Any>(
                appLabel,
                env.activeProfileName,
                env.profileCount,
                if (env.hasPairedCore) 1 else 0,
                env.lastUpdatedAt,
                rawText,
            )
        )
        return cursor
    }

    private fun isAuthorizedCaller(ctx: Context): Boolean {
        val callingUid = Binder.getCallingUid()
        val myUid = Process.myUid()
        if (callingUid == myUid) return true
        if (ctx.packageManager.checkSignatures(myUid, callingUid) == PackageManager.SIGNATURE_MATCH) return true
        val callerPackages = runCatching { ctx.packageManager.getPackagesForUid(callingUid) }.getOrNull().orEmpty()
        return callerPackages.any { it in KNOWN_AURA_PACKAGES }
    }

    override fun getType(uri: Uri): String = "vnd.android.cursor.item/vnd.no.aura.handoff"
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    companion object {
        internal const val HANDOFF_FILE_NAME: String = "aura_handoff_snapshot.sealed.json"
    }
}

object AndroidHandoffRegistry {
    @Volatile
    var appContext: Context? = null

    @Volatile
    var displayNameOverride: String? = null

    @Volatile
    var liveSnapshotSupplier: (suspend () -> AuraSnapshot?)? = null
}

class AndroidLocalHandoffProvider(
    private val context: Context,
    private val displayNameOverride: String? = null,
) : LocalHandoffProvider {

    init {
        AndroidHandoffRegistry.appContext = context.applicationContext
        if (!displayNameOverride.isNullOrBlank()) {
            AndroidHandoffRegistry.displayNameOverride = displayNameOverride
        }
    }

    private val knownAuraPackages = KNOWN_AURA_PACKAGES.toList()

    override suspend fun discoverLocalApps(): List<InstalledAuraApp> = withContext(Dispatchers.IO) {
        val selfPackage = context.packageName
        val results = mutableListOf<InstalledAuraApp>()

        for (pkg in knownAuraPackages) {
            if (pkg == selfPackage) continue
            if (!isPackageInstalled(pkg)) continue

            val uri = Uri.parse("content://$pkg.aurahandoff/snapshot")
            runCatching {
                context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        results.add(
                            InstalledAuraApp(
                                packageId = pkg,
                                displayName = cursor.getString(0),
                                activeProfileName = cursor.getString(1),
                                profileCount = cursor.getInt(2),
                                hasPairedCore = cursor.getInt(3) == 1,
                                lastUpdatedAt = cursor.getLong(4),
                            )
                        )
                    }
                }
            }
        }
        results.sortedByDescending { it.lastUpdatedAt }
    }

    override suspend fun importFromApp(packageId: String): Result<AuraSnapshot> = withContext(Dispatchers.IO) {
        runCatching {
            val uri = Uri.parse("content://$packageId.aurahandoff/snapshot")
            val rawPayload = context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(5) else null
            } ?: error("Fant ingen eksportert snapshot fra $packageId")

            HandoffCrypto.unsealOrPlaintext(rawPayload)
        }
    }

    override suspend fun publishLocalSnapshot(snapshot: AuraSnapshot): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val label = displayNameOverride
                ?: runCatching { context.applicationInfo.loadLabel(context.packageManager).toString() }
                    .getOrDefault(context.packageName)
            val sealed = HandoffCrypto.seal(snapshot, label)
            val file = File(context.filesDir, AuraHandoffContentProvider.HANDOFF_FILE_NAME)
            file.writeText(AuraJson.encodeToString(sealed), Charsets.UTF_8)
        }
    }

    private fun isPackageInstalled(packageName: String): Boolean {
        return try {
            context.packageManager.getPackageInfo(packageName, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
    }
}

actual fun createDefaultLocalHandoffProvider(
    packageId: String,
    displayName: String,
): LocalHandoffProvider {
    val ctx = AndroidHandoffRegistry.appContext
    return if (ctx != null) {
        AndroidLocalHandoffProvider(ctx, displayNameOverride = displayName)
    } else {
        InMemoryLocalHandoffProvider(packageId, displayName)
    }
}
