package no.aura.box.jvm

import androidx.compose.runtime.Composable

/**
 * AuraBox's built-in Tailscale: a small helper (tsnet) that joins the tailnet as its own device and forwards
 * AuraCore's API, so AuraCore is reachable from anywhere without the Tailscale app. Desktop, Android TV and the
 * Android tablet have one; iPad does not (it cannot run the helper).
 */
interface TailnetLink {
    /** The helper is part of this build. */
    val available: Boolean
    /** AuraCore's tailnet address while connected, else null. */
    val connectedAddress: String?
    /** An address (and with it a device key) is saved, connected or not. */
    val configured: Boolean
    val requiresEnrollment: Boolean get() = !configured
    val savedAddress: String? get() = connectedAddress
    val connectionStatus: String get() = ""
    /** Where to send AuraCore calls for [base] while connected (AuraCore's tailnet or home address), else null. */
    fun route(base: String): String?
    fun guardRoute(base: String, port: Int): String? = null
    suspend fun setGuardPorts(ports: Set<Int>): Boolean = ports.isEmpty()
    suspend fun pause() {}
    suspend fun updateAddress(address: String): Boolean = false
    /** Refresh transport after an underlying network change, retaining device identity. */
    suspend fun networkChanged() {}
    suspend fun start()
    /**
     * Joins with AuraCore's tailnet [address] and a one-time device [authKey]; [homeBase] is AuraCore's home address.
     * [hostname] is the machine name AuraCore gave this device, so its dashboard can tell the devices apart.
     */
    suspend fun join(address: String, authKey: String, homeBase: String?, hostname: String? = null): Boolean
    /** Leaves the tailnet on this device and forgets its identity. */
    suspend fun forget()
    fun invite(): String?
    suspend fun acceptInvite(raw: String): Boolean
    /** Status and buttons under Settings → AuraCore. [viaCore] asks AuraCore for access and returns an error text or null. */
    @Composable fun Settings(paired: Boolean, viaCore: suspend () -> String?)
}
