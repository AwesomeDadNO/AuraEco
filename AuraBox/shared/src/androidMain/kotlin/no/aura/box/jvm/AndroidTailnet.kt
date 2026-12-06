package no.aura.box.jvm

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import no.aura.box.storage.AndroidKeystoreStorage
import java.io.File

/**
 * The built-in Tailscale on Android TV and the tablet. The helper is packaged as a native library
 * (lib/<abi>/libauraboxtailscale.so) so Android installs it executable in the app's native library folder.
 * One per app process: the TV's own AuraCore client and the shared one both route through it.
 */
object AndroidTailnet {
    private val networkScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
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
        observeNetworks(app, helper)
        return helper
    }

    // Watch physical networks: a VPN can remain the default while Wi-Fi changes to cellular.
    private fun observeNetworks(context: Context, helper: TailnetHelper) {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        fun physical(n: Network) = cm.getNetworkCapabilities(n)?.let {
            it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                it.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        } == true
        val networks = cm.allNetworks.filter(::physical).toMutableSet()
        var refresh: Job? = null
        val callback = object : ConnectivityManager.NetworkCallback() {
            private fun changed(network: Network, available: Boolean) = synchronized(networks) {
                val changed = if (available) networks.add(network) else networks.remove(network)
                if (!changed) return@synchronized
                refresh?.cancel()
                if (networks.isNotEmpty()) refresh = networkScope.launch {
                    delay(1500)
                    helper.networkChanged()
                }
            }
            override fun onAvailable(network: Network) { changed(network, true) }
            override fun onLost(network: Network) { changed(network, false) }
        }
        cm.registerNetworkCallback(NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build(), callback)
    }

    private fun systemDns(context: Context): List<String> = runCatching {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        cm.getLinkProperties(cm.activeNetwork)?.dnsServers.orEmpty().mapNotNull { it.hostAddress?.substringBefore('%') }
    }.getOrDefault(emptyList())
}
