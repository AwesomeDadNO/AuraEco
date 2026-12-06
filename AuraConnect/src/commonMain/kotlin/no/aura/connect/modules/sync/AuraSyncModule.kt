package no.aura.connect.modules.sync

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.encodeToJsonElement
import no.aura.connect.handoff.HandoffSnapshotMerger
import no.aura.connect.handoff.LocalHandoffProvider
import no.aura.connect.model.AuraJson
import no.aura.connect.model.AuraSnapshot
import no.aura.connect.model.ConnectedPeer
import no.aura.connect.model.Envelope
import no.aura.connect.model.NodeRole
import no.aura.connect.registry.AuraModule
import no.aura.connect.registry.AuraModuleContext
import no.aura.connect.util.currentTimeMillis

@Serializable
data class SyncedTrackRef(
    val id: String,
    val title: String,
    val artist: String,
    val album: String = "",
    val durationMs: Long = 0L,
    val coverUrl: String? = null,
    val source: String = "catalog",
    val sourceRef: String? = null,
)

@Serializable
data class SyncedPlaylist(
    val id: String,
    val title: String,
    val description: String = "",
    val tracks: List<SyncedTrackRef> = emptyList(),
    val updatedAt: Long = 0L,
)

@Serializable
data class SyncedArtist(
    val id: String,
    val name: String,
    val imageUrl: String? = null,
)

/**
 * Atomic user profile + profile-bound service tokens (e.g. Deezer ARL) + settings + library state.
 * Conflict resolution uses monotonic [updatedAt] epoch milliseconds (Last-Write-Wins).
 */
@Serializable
data class ProfileBundle(
    val profileId: String,
    val name: String,
    val avatarId: String = "default",
    val customPhotoBase64: String? = null,
    val preferredQuality: String = "HIGH",
    val screensaverIdleMinutes: Int = 5,
    val serviceTokens: Map<String, String> = emptyMap(),
    val settings: Map<String, String> = emptyMap(),
    val likedTracks: List<SyncedTrackRef> = emptyList(),
    val followedArtists: List<SyncedArtist> = emptyList(),
    val playlists: List<SyncedPlaylist> = emptyList(),
    val updatedAt: Long = currentTimeMillis(),
) {
    /** Profile-bound Deezer ARL token (never detached from [profileId]). */
    val deezerArl: String?
        get() = serviceTokens[TOKEN_DEEZER_ARL]?.trim()?.takeIf { it.isNotEmpty() }

    /** Return a copy with an updated Deezer ARL token and fresh [updatedAt] timestamp. */
    fun withDeezerArl(arl: String, updatedAtMs: Long = currentTimeMillis()): ProfileBundle =
        copy(
            serviceTokens = serviceTokens + (TOKEN_DEEZER_ARL to arl.trim()),
            updatedAt = maxOf(updatedAtMs, updatedAt + 1L),
        )

    companion object {
        const val TOKEN_DEEZER_ARL: String = "deezer.arl"
        const val MAIN_PROFILE_ID: String = "p_admin"
    }
}

@Serializable
data class PullBundleRequest(
    val profileId: String? = null,
)

@Serializable
data class PullBundleResponse(
    val bundles: List<ProfileBundle>,
)

@Serializable
data class PushBundleAck(
    val profileId: String,
    val applied: Boolean,
    val updatedAt: Long,
)

/**
 * AuraSync module (`sync.*`):
 *  - Manages atomic [ProfileBundle] state with Last-Write-Wins ([ProfileBundle.updatedAt]).
 *  - Automatically pushes updates to `CORE` first (when connected) and fans out to peers.
 *  - Automatically pulls newer bundles whenever a peer connects or starts up.
 */
class AuraSyncModule(
    private val activeProfileIdProvider: () -> String = { ProfileBundle.MAIN_PROFILE_ID },
    private val handoffProvider: LocalHandoffProvider? = null,
    private val onBundleApplied: (ProfileBundle) -> Unit = {},
    private val onSnapshotApplied: (AuraSnapshot) -> Unit = {},
) : AuraModule {

    override val id: String = MODULE_ID
    override val capabilities: Set<String> = setOf(
        "sync.profiles",
        "sync.bundle",
        "sync.snapshot",
        "auth.deezer",
    )

    private var ctx: AuraModuleContext? = null
    private val _bundles = MutableStateFlow<Map<String, ProfileBundle>>(emptyMap())
    val bundles: StateFlow<Map<String, ProfileBundle>> = _bundles.asStateFlow()

    private val _snapshot = MutableStateFlow<AuraSnapshot?>(null)
    val snapshot: StateFlow<AuraSnapshot?> = _snapshot.asStateFlow()

    override fun onAttach(context: AuraModuleContext) {
        ctx = context
    }

    override fun onDetach() {
        ctx = null
    }

    /** Smart-merge without losing other apps' module pockets.
     * Self-publication can suppress the import callback to avoid pairing/refresh feedback loops.
     * Actual imports retain notification by default.
     */
    suspend fun applySnapshotLocally(
        incoming: AuraSnapshot, publishToHandoff: Boolean = true, notifyApplied: Boolean = true,
    ): AuraSnapshot {
        val current = _snapshot.value
        val merged = if (current == null) incoming else HandoffSnapshotMerger.smartMerge(current, incoming)
        _snapshot.value = merged
        if (notifyApplied) onSnapshotApplied(merged)
        if (publishToHandoff) {
            handoffProvider?.publishLocalSnapshot(merged)
        }
        return merged
    }

    /**
     * Save [snapshot] locally (Smart Merge), publish to on-device [LocalHandoffProvider],
     * and push to `CORE` (first) and connected peers.
     */
    suspend fun pushSnapshot(snapshot: AuraSnapshot): Boolean {
        val merged = applySnapshotLocally(snapshot, publishToHandoff = true)
        val context = ctx ?: return false
        val peers = context.connectedPeers.value
        if (peers.isEmpty()) return false

        val payload = AuraJson.encodeToJsonElement(merged)
        var delivered = false
        val corePeer = peers.firstOrNull { it.device.role == NodeRole.CORE }
        if (corePeer != null) {
            if (context.send(
                    Envelope(
                        senderId = context.localDevice.id,
                        targetId = corePeer.device.id,
                        module = MODULE_ID,
                        action = ACTION_PUSH_SNAPSHOT,
                        payload = payload,
                    )
                )
            ) delivered = true
        }
        for (peer in peers) {
            if (peer.device.id == corePeer?.device?.id) continue
            if (context.send(
                    Envelope(
                        senderId = context.localDevice.id,
                        targetId = peer.device.id,
                        module = MODULE_ID,
                        action = ACTION_PUSH_SNAPSHOT,
                        payload = payload,
                    )
                )
            ) delivered = true
        }
        return delivered
    }

    /** Pull authoritative [AuraSnapshot] from [targetId] (defaults to `"core"`) and Smart Merge locally. */
    suspend fun pullSnapshot(targetId: String = Envelope.TARGET_CORE): AuraSnapshot? {
        val context = ctx ?: return null
        val reply = context.request(
            Envelope(
                senderId = context.localDevice.id,
                targetId = targetId,
                module = MODULE_ID,
                action = ACTION_PULL_SNAPSHOT,
            )
        ) ?: return null
        val remote = runCatching { reply.decodePayload<AuraSnapshot>() }.getOrNull() ?: return null
        return applySnapshotLocally(remote, publishToHandoff = true)
    }

    /** Returns the latest stored [ProfileBundle] for [profileId], if any. */
    fun getBundle(profileId: String = activeProfileIdProvider()): ProfileBundle? =
        _bundles.value[canonicalProfileId(profileId)]

    /** Apply a local or remote bundle strictly using LWW (`incoming.updatedAt > existing.updatedAt`). */
    fun applyBundleLocally(incoming: ProfileBundle): Boolean {
        val normalized = incoming.copy(profileId = canonicalProfileId(incoming.profileId))
        val existing = _bundles.value[normalized.profileId]
        if (existing != null && existing.updatedAt >= normalized.updatedAt) {
            return false
        }
        val next = LinkedHashMap(_bundles.value)
        next[normalized.profileId] = normalized
        _bundles.value = next
        onBundleApplied(normalized)
        return true
    }

    /**
     * Save [bundle] locally and synchronize atomically:
     *  1. If connected to a `CORE` node, push to `CORE` first (which fans out to every other device).
     *  2. Also push directly to any directly-connected non-CORE peers (P2P mode without AuraCore).
     */
    suspend fun pushBundle(bundle: ProfileBundle): Boolean {
        val normalized = bundle.copy(profileId = canonicalProfileId(bundle.profileId))
        applyBundleLocally(normalized)

        val context = ctx ?: return false
        val peers = context.connectedPeers.value
        if (peers.isEmpty()) return false

        val payload = AuraJson.encodeToJsonElement(normalized)
        var delivered = false

        val corePeer = peers.firstOrNull { it.device.role == NodeRole.CORE }
        if (corePeer != null) {
            val env = Envelope(
                senderId = context.localDevice.id,
                targetId = corePeer.device.id,
                module = MODULE_ID,
                action = ACTION_PUSH_BUNDLE,
                payload = payload,
            )
            if (context.send(env)) delivered = true
        }

        // Direct P2P peers (or broadcast from CORE)
        for (peer in peers) {
            if (peer.device.id == corePeer?.device?.id) continue
            val env = Envelope(
                senderId = context.localDevice.id,
                targetId = peer.device.id,
                module = MODULE_ID,
                action = ACTION_PUSH_BUNDLE,
                payload = payload,
            )
            if (context.send(env)) delivered = true
        }
        return delivered
    }

    /** Pull latest bundle(s) from [targetId] (defaults to `"core"`) and apply any newer state locally. */
    suspend fun pullBundles(targetId: String = Envelope.TARGET_CORE, profileId: String? = null): List<ProfileBundle> {
        val context = ctx ?: return emptyList()
        val req = Envelope.create(
            senderId = context.localDevice.id,
            targetId = targetId,
            module = MODULE_ID,
            action = ACTION_PULL_BUNDLE,
            payload = PullBundleRequest(profileId = profileId?.let(::canonicalProfileId)),
        )
        val reply = context.request(req) ?: return emptyList()
        val resp = runCatching { reply.decodePayload<PullBundleResponse>() }.getOrNull() ?: return emptyList()
        resp.bundles.forEach { applyBundleLocally(it) }
        return resp.bundles
    }

    override suspend fun onPeerConnected(peer: ConnectedPeer) {
        val context = ctx ?: return
        if (context.localDevice.role == NodeRole.CLIENT) {
            if (peer.device.role == NodeRole.CORE) {
                pullBundles(targetId = peer.device.id)
                pullSnapshot(targetId = peer.device.id)
            } else {
                // Direct P2P peer connected: exchange latest snapshot & bundles so linked devices sync seamlessly!
                pullSnapshot(targetId = peer.device.id)
                pullBundles(targetId = peer.device.id)
            }
        }
    }

    override suspend fun handle(envelope: Envelope): Envelope? {
        val context = ctx ?: return null
        return when (envelope.action) {
            ACTION_PUSH_BUNDLE, ACTION_BUNDLE_UPDATED -> {
                val incoming = runCatching { envelope.decodePayload<ProfileBundle>() }.getOrNull() ?: return null
                val applied = applyBundleLocally(incoming)
                // If this node is CORE and a newer bundle arrived, fan out to all other connected clients!
                if (applied && context.localDevice.role == NodeRole.CORE) {
                    val payload = AuraJson.encodeToJsonElement(
                        incoming.copy(profileId = canonicalProfileId(incoming.profileId))
                    )
                    for (peer in context.connectedPeers.value) {
                        if (peer.device.id == envelope.senderId) continue
                        context.send(
                            Envelope(
                                senderId = context.localDevice.id,
                                targetId = peer.device.id,
                                module = MODULE_ID,
                                action = ACTION_BUNDLE_UPDATED,
                                payload = payload,
                            )
                        )
                    }
                }
                envelope.reply(
                    fromDeviceId = context.localDevice.id,
                    action = "$ACTION_PUSH_BUNDLE.ack",
                    payload = AuraJson.encodeToJsonElement(
                        PushBundleAck(
                            profileId = canonicalProfileId(incoming.profileId),
                            applied = applied,
                            updatedAt = _bundles.value[canonicalProfileId(incoming.profileId)]?.updatedAt ?: incoming.updatedAt,
                        )
                    ),
                )
            }

            ACTION_PULL_BUNDLE -> {
                val req = runCatching { envelope.decodePayload<PullBundleRequest>() }.getOrDefault(PullBundleRequest())
                val list = if (req.profileId != null) {
                    listOfNotNull(_bundles.value[canonicalProfileId(req.profileId)])
                } else {
                    _bundles.value.values.toList()
                }
                envelope.reply(
                    fromDeviceId = context.localDevice.id,
                    action = "$ACTION_PULL_BUNDLE.reply",
                    payload = AuraJson.encodeToJsonElement(PullBundleResponse(bundles = list)),
                )
            }

            ACTION_PUSH_SNAPSHOT, ACTION_SNAPSHOT_UPDATED -> {
                val incoming = runCatching { envelope.decodePayload<AuraSnapshot>() }.getOrNull() ?: return null
                val merged = applySnapshotLocally(incoming, publishToHandoff = true)
                if (context.localDevice.role == NodeRole.CORE) {
                    val payload = AuraJson.encodeToJsonElement(merged)
                    for (peer in context.connectedPeers.value) {
                        if (peer.device.id == envelope.senderId) continue
                        context.send(
                            Envelope(
                                senderId = context.localDevice.id,
                                targetId = peer.device.id,
                                module = MODULE_ID,
                                action = ACTION_SNAPSHOT_UPDATED,
                                payload = payload,
                            )
                        )
                    }
                }
                envelope.reply(
                    fromDeviceId = context.localDevice.id,
                    action = "$ACTION_PUSH_SNAPSHOT.reply",
                    payload = AuraJson.encodeToJsonElement(merged),
                )
            }

            ACTION_PULL_SNAPSHOT -> {
                val snap = _snapshot.value ?: return null
                envelope.reply(
                    fromDeviceId = context.localDevice.id,
                    action = "$ACTION_PULL_SNAPSHOT.reply",
                    payload = AuraJson.encodeToJsonElement(snap),
                )
            }

            else -> null
        }
    }

    companion object {
        const val MODULE_ID: String = "sync"
        const val ACTION_PUSH_BUNDLE: String = "pushBundle"
        const val ACTION_PULL_BUNDLE: String = "pullBundle"
        const val ACTION_BUNDLE_UPDATED: String = "bundleUpdated"
        const val ACTION_PUSH_SNAPSHOT: String = "pushSnapshot"
        const val ACTION_PULL_SNAPSHOT: String = "pullSnapshot"
        const val ACTION_SNAPSHOT_UPDATED: String = "snapshotUpdated"

        fun canonicalProfileId(raw: String): String {
            val clean = raw.trim()
            return if (clean.isEmpty() || clean == "default" || clean == "main") {
                ProfileBundle.MAIN_PROFILE_ID
            } else {
                clean
            }
        }
    }
}
