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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

object AndroidCoreProfiles {
    private const val method = "core-profile-v1"
    private const val key = "profile"
    private const val registrationMethod = "core-register-v1"
    private const val routeMethod = "core-route-v1"

    private data class Broker(
        val register: suspend (AuraApp, String) -> SiblingRegistration?,
        val route: (String, Int) -> String?,
    )
    @Volatile private var broker: Broker? = null

    fun offerBroker(register: suspend (AuraApp, String) -> SiblingRegistration?, route: (String, Int) -> String?) {
        broker = Broker(register, route)
    }

    suspend fun registerFromPeer(context: Context, app: AuraApp, id: String): SiblingRegistration? = withContext(Dispatchers.IO) {
        val response = callPeer(context, app, registrationMethod, id) ?: return@withContext null
        val raw = response.getString(key) ?: return@withContext null
        runCatching { Json.decodeFromString<SiblingRegistration>(raw) }.getOrNull()?.takeIf {
            it.profile.isValid() && it.token.matches(Regex("ac_[A-Za-z0-9_-]{13,253}"))
        }
    }

    fun peerGuardRoute(context: Context, app: AuraApp, base: String, port: Int): String? =
        callPeer(context, app, routeMethod, base, Bundle().apply { putInt("port", port) })?.getString(key)
            ?.takeIf { it.matches(Regex("127[.]0[.]0[.]1:[0-9]{1,5}")) && it.substringAfter(':').toIntOrNull() in 1..65535 }
    private const val authoritySuffix = ".aura.coreprofile"

    fun publish(context: Context, profile: SharedCoreProfile?) {
        val safe = profile?.takeIf(SharedCoreProfile::isValid)
        context.getSharedPreferences("aura-shared-core-profile", Context.MODE_PRIVATE)
            .edit().putString(key, safe?.let { Json.encodeToString(it) }).apply()
    }

    fun readPeer(context: Context, app: AuraApp): SharedCoreProfile? =
        callPeer(context, app, method)?.getString(key)?.let(::decode)

    private fun callPeer(context: Context, app: AuraApp, operation: String, arg: String? = null, extras: Bundle? = null): Bundle? =
        app.peer.packageNames.firstNotNullOfOrNull { packageName ->
            runCatching {
                val authority = packageName + authoritySuffix
                val manager = context.packageManager
                val provider = manager.resolveContentProvider(authority, 0) ?: return@runCatching null
                if (provider.packageName != packageName || !app.trustsCaller(packageName, signatures(manager, packageName))) {
                    return@runCatching null
                }
                val uri = Uri.Builder().scheme("content").authority(authority).build()
                context.contentResolver.call(uri, operation, arg, extras)?.takeIf { it.containsKey(key) }
            }.getOrNull()
        }

    internal fun queryProfile(context: Context, caller: String, requested: String, arg: String?, extras: Bundle?): Bundle {
        val app = AuraApp.entries.singleOrNull { context.packageName in it.packageNames }
        if (app?.trustsCaller(caller, signatures(context.packageManager, caller)) != true) {
            throw SecurityException("Untrusted Aura application")
        }
        val raw = context.getSharedPreferences("aura-shared-core-profile", Context.MODE_PRIVATE).getString(key, null)
        val profile = raw?.let(::decode) ?: return Bundle()
        val value = when (requested) {
            method -> raw
            registrationMethod -> {
                val id = arg?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{1,128}")) } ?: return Bundle()
                runBlocking(Dispatchers.IO) { broker?.register?.invoke(app.peer, id) }?.let { Json.encodeToString(it) }
            }
            routeMethod -> {
                val port = extras?.getInt("port")?.takeIf { it in 1..65535 } ?: return Bundle()
                if (arg != profile.address) return Bundle()
                broker?.route?.invoke(profile.address, port)
            }
            else -> throw SecurityException("Unknown profile operation")
        }
        return Bundle().apply { if (value != null) putString(key, value) }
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
        AndroidCoreProfiles.queryProfile(requireNotNull(context), callingPackage ?: throw SecurityException("Missing caller package"), method, arg, extras)

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException()
}
