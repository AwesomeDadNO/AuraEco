package no.aura.connect.pairing

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import java.security.MessageDigest
import kotlinx.serialization.json.Json

object AndroidCoreProfiles {
    private const val method = "core-profile-v1"
    private const val key = "profile"
    private const val authoritySuffix = ".aura.coreprofile"

    fun publish(context: Context, profile: SharedCoreProfile?) {
        val safe = profile?.takeIf(SharedCoreProfile::isValid)
        context.getSharedPreferences("aura-shared-core-profile", Context.MODE_PRIVATE)
            .edit().putString(key, safe?.let { Json.encodeToString(it) }).apply()
    }

    fun readPeer(context: Context, app: AuraApp): SharedCoreProfile? = app.peer.packageNames.firstNotNullOfOrNull { packageName ->
        runCatching {
            val authority = packageName + authoritySuffix
            val manager = context.packageManager
            val provider = manager.resolveContentProvider(authority, 0) ?: return@runCatching null
            if (provider.packageName != packageName || !app.trustsCaller(packageName, signatures(manager, packageName))) {
                return@runCatching null
            }
            val uri = Uri.Builder().scheme("content").authority(authority).build()
            context.contentResolver.call(uri, method, null, null)?.getString(key)?.let(::decode)
        }.getOrNull()
    }

    internal fun queryProfile(context: Context, caller: String, requested: String): Bundle {
        val app = AuraApp.entries.singleOrNull { context.packageName in it.packageNames }
        if (requested != method || app?.trustsCaller(caller, signatures(context.packageManager, caller)) != true) {
            throw SecurityException("Untrusted Aura application")
        }
        val raw = context.getSharedPreferences("aura-shared-core-profile", Context.MODE_PRIVATE).getString(key, null)
        return Bundle().apply { if (raw != null && decode(raw) != null) putString(key, raw) }
    }

    private fun decode(raw: String): SharedCoreProfile? = runCatching {
        raw.takeIf { it.length <= 4096 }?.let { Json.decodeFromString<SharedCoreProfile>(it) }?.takeIf(SharedCoreProfile::isValid)
    }.getOrNull()

    @Suppress("DEPRECATION")
    private fun signatures(manager: PackageManager, packageName: String): List<String> = runCatching {
        val signatures = if (Build.VERSION.SDK_INT >= 28) {
            manager.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo?.apkContentsSigners
        } else manager.getPackageInfo(packageName, PackageManager.GET_SIGNATURES).signatures
        signatures.orEmpty().map {
            MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).joinToString("") { byte ->
                (byte.toInt() and 255).toString(16).padStart(2, '0')
            }
        }
    }.getOrDefault(emptyList())
}

class AuraCoreProfileProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle =
        AndroidCoreProfiles.queryProfile(requireNotNull(context), callingPackage ?: throw SecurityException("Missing caller package"), method)

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException()
}
