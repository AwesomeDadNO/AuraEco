package no.aura.connect.sync

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/**
 * Hybrid Logical Clock timestamp for conflict-free ordering across devices.
 */
@Serializable
data class HlcTimestamp(
    val millis: Long,
    val counter: Int,
    val nodeAddress: String,
) : Comparable<HlcTimestamp> {
    override fun compareTo(other: HlcTimestamp): Int {
        if (this.millis != other.millis) return this.millis.compareTo(other.millis)
        if (this.counter != other.counter) return this.counter.compareTo(other.counter)
        return this.nodeAddress.compareTo(other.nodeAddress)
    }

    companion object {
        fun now(nodeId: String): HlcTimestamp = HlcTimestamp(
            millis = no.aura.connect.util.currentTimeMillis(),
            counter = 0,
            nodeAddress = nodeId,
        )
    }
}

/**
 * Scoped data record with CRDT / HLC delta metadata.
 */
@Serializable
data class ScopeRecord(
    val scopeName: String,
    val recordId: String,
    val payloadJson: String,
    val isEncrypted: Boolean = false,
    val hlc: HlcTimestamp,
    val isDeleted: Boolean = false,
)

/**
 * Extended ScopeRegistry definitions for all Aura ecosystem apps.
 */
object ScopeNames {
    const val IDENTITY_PROFILE = "identity.profile"
    const val SECRETS_PROVIDERS = "secrets.providers"
    const val MEDIA_PLAYBACK = "media.playback"
    const val MEDIA_LIBRARY = "media.library"
    const val MEDIA_STATS = "media.stats"
    const val EXTENSIONS_PLUGINS = "extensions.plugins"
    const val AURA_JARVIS = "aura.jarvis"
}

@Serializable
data class SyncDeltaPayload(
    val userRootId: String,
    val senderDeviceId: String,
    val records: List<ScopeRecord>,
)
