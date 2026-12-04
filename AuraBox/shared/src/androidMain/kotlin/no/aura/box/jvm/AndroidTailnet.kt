package no.aura.box.jvm

import android.content.Context
import android.net.ConnectivityManager
import no.aura.box.storage.AndroidKeystoreStorage
import java.io.File

/**
 * The built-in Tailscale on Android TV and the tablet. The helper is packaged as a native library
 * (lib/<abi>/libauraboxtailscale.so) so Android installs it executable in the app's native library folder.
 * One per app process: the TV's own AuraCore client and the shared one both route through it.
 */
object AndroidTailnet {
    @Volatile private var instance: TailnetHelper? = null

    /** The running app's helper, if one was made (for routing only). */
    val existing: TailnetLink? get() = instance

    @Synchronized
    fun get(context: Context, deviceName: String): TailnetLink {
        instance?.let { return it }
        val app = context.applicationContext
        val helper = TailnetHelper(
            binary = { File(app.applicationInfo.nativeLibraryDir, "libauraboxtailscale.so").takeIf(File::isFile) },
            stateDir = File(app.filesDir, "tailscale"),
            vault = AndroidKeystoreStorage(app, "aura_tailnet"),
            hostname = deviceName,
            dns = { systemDns(app) },
        )
        instance = helper
        return helper
    }

    private fun systemDns(context: Context): List<String> = runCatching {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        cm.getLinkProperties(cm.activeNetwork)?.dnsServers.orEmpty().mapNotNull { it.hostAddress?.substringBefore('%') }
    }.getOrDefault(emptyList())
}
