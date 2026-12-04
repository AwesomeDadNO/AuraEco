package no.aura.connect.model

/** High-level lifecycle state of an [no.aura.connect.AuraConnectNode]. */
sealed interface SessionState {
    /** Node is stopped or not yet started. */
    data object Disconnected : SessionState

    /** Node is running and discovering peers via mDNS (`_auraconnect._tcp`) or manual/Tailscale endpoints. */
    data object Discovering : SessionState

    /** Node is actively performing a 6-digit PIN + P-256 ECDH pairing handshake. */
    data class Pairing(
        val pin: String? = null,
        val peerName: String? = null,
    ) : SessionState

    /** Node has at least one encrypted, authenticated peer connection active. */
    data class Connected(
        val corePeer: ConnectedPeer? = null,
        val connectedPeerCount: Int = 1,
    ) : SessionState
}
