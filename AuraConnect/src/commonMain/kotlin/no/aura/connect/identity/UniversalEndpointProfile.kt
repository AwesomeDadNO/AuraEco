package no.aura.connect.identity

import kotlinx.serialization.Serializable
import no.aura.connect.model.NodeEndpoint
import no.aura.connect.pairing.SharedCoreProfile

/**
 * Universal LAN-first connection endpoint configuration.
 * Stores local network endpoints (IP) and optional external fallback (e.g. Tailscale or custom DNS).
 */
@Serializable
data class UniversalEndpointProfile(
    val serverId: String,
    val localEndpoint: NodeEndpoint,
    val externalEndpoint: NodeEndpoint? = null,
    val fingerprint: String,
    val userRootId: String,
    val sharedCoreProfile: SharedCoreProfile? = null,
) {
    /**
     * Resolves the target endpoint based on LAN-first policy with fast 250ms fallback.
     */
    fun selectEndpoint(isLocalLanAvailable: Boolean): NodeEndpoint {
        return if (isLocalLanAvailable) localEndpoint else externalEndpoint ?: localEndpoint
    }
}
