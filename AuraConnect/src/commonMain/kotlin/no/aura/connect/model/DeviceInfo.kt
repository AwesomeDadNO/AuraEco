package no.aura.connect.model

import kotlinx.serialization.Serializable

/** Supported Aura ecosystem platforms. */
@Serializable
enum class Platform {
    DESKTOP_MACOS,
    DESKTOP_LINUX,
    DESKTOP_WINDOWS,
    ANDROID,
    ANDROID_TV,
    IOS,
    TVOS,
    SERVER,
    LINUX_SPEAKER,
}

/** Role of a node on the AuraConnect mesh. */
@Serializable
enum class NodeRole {
    /** Companion hub server (AuraCore) with persistent storage & relay routing. */
    CORE,

    /** Client application (AuraAmp, AuraBox, AuraHome, etc.). */
    CLIENT,

    /** Dedicated headless audio/speaker node (e.g. Raspberry Pi / Linux with Jack, Optical/SPDIF, USB DAC). */
    SPEAKER,
}

/** Identity and capabilities of a node in the AuraConnect network. */
@Serializable
data class DeviceInfo(
    val id: String,
    val name: String,
    val platform: Platform,
    val role: NodeRole,
    val protocolVersion: Int = PROTOCOL_VERSION,
    val capabilities: Set<String> = emptySet(),
) {
    companion object {
        const val PROTOCOL_VERSION: Int = 1
    }
}

/** Network address of an AuraConnect node (LAN IP, hostname, or Tailscale MagicDNS/100.x IP). */
@Serializable
data class NodeEndpoint(
    val host: String,
    val port: Int = DEFAULT_PORT,
    val isTailscale: Boolean = false,
) {
    val wsUrl: String get() = "ws://$host:$port/auraconnect/ws"
    val pairUrl: String get() = "http://$host:$port/auraconnect/pair"

    companion object {
        const val DEFAULT_PORT: Int = 47290
    }
}

/** Persistent trust record for a paired node, storing the derived AES-256 shared key. */
@Serializable
data class PairedPeer(
    val device: DeviceInfo,
    val publicKeyBase64: String,
    val sharedKeyBase64: String,
    val lastEndpoint: NodeEndpoint? = null,
    val pairedAtMs: Long = 0L,
)

/** Live state of an actively connected & authenticated peer. */
@Serializable
data class ConnectedPeer(
    val device: DeviceInfo,
    val endpoint: NodeEndpoint? = null,
    val capabilities: Set<String> = device.capabilities,
    val connectedAtMs: Long = 0L,
    val lastSeenMs: Long = 0L,
)
