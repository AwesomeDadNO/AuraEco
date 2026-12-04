package no.aura.cortex

import no.aura.compat.ConcurrentHashMap
import no.aura.compat.System

// =====================================================================================
// AuraSync Unified Protocol v3 over AuraConnect / AuraGuard (P-256 ECDH + AES-256-GCM)
//
// Unifies AuraSync, AuraPlay, AuraAuth, AuraRemote, and AuraBackup into ONE encrypted,
// Apple/Google-independent protocol with clear functional namespaces:
//   - `sync.hello`       : Unified capability handshake (deviceId, name, role, activeProfileId, capabilities)
//   - `sync.pushBundle`  : Atomic ProfileBundle push (profile + profile-bound Deezer ARL + likes + playlists + follows + settings + updatedAt)
//   - `sync.pullBundle`  : Atomic ProfileBundle pull (newer updatedAt wins automatically on startup / connect)
//   - `play.*`           : AuraPlay casting, playback control, live state push, and local media serving
//   - `remote.*`         : AuraRemote navigation & text input
//   - `backup.*`         : Full profile & library snapshot export / restore
// =====================================================================================

object AuraCapabilities {
    const val SYNC_PROFILES = "sync.profiles"
    const val SYNC_BUNDLE = "sync.bundle"
    const val AUTH_DEEZER = "auth.deezer"
    const val PLAY_RECEIVER = "play.receiver"
    const val PLAY_CONTROLLER = "play.controller"
    const val REMOTE_CONTROL = "remote.control"
    const val BACKUP_SNAPSHOT = "backup.snapshot"
    const val MEDIA_LOCAL = "media.local"
    const val MEDIA_EXTERNAL = "media.external"

    val FULL_CLIENT: Set<String> = setOf(
        SYNC_PROFILES,
        SYNC_BUNDLE,
        AUTH_DEEZER,
        PLAY_RECEIVER,
        PLAY_CONTROLLER,
        REMOTE_CONTROL,
        BACKUP_SNAPSHOT,
        MEDIA_LOCAL,
        MEDIA_EXTERNAL,
    )
}

/**
 * Unified AuraConnect / AuraSync node handshake exchanged when two nodes connect.
 */
data class AuraNodeHello(
    val protocolVersion: Int = AuraConnectContract.AURASYNC_PROTOCOL_VERSION,
    val deviceId: String,
    val name: String,
    val role: String = "client", // "core" | "client"
    val deviceType: String = "DESKTOP",
    val activeProfileId: String = "p_admin",
    val capabilities: Set<String> = AuraCapabilities.FULL_CLIENT,
    val bundleUpdatedAt: Long = 0L,
) {
    fun toWire(): Map<String, Any?> = linkedMapOf(
        "protocolVersion" to protocolVersion,
        "deviceId" to deviceId,
        "name" to name,
        "role" to role,
        "deviceType" to deviceType,
        "activeProfileId" to activeProfileId,
        "capabilities" to capabilities.sorted(),
        "bundleUpdatedAt" to bundleUpdatedAt,
    )

    companion object {
        fun fromWire(map: Map<*, *>): AuraNodeHello? {
            val deviceId = (map["deviceId"] as? String)?.takeIf { it.isNotBlank() } ?: return null
            val name = (map["name"] as? String).orEmpty().ifBlank { "Aura-enhet" }
            val role = (map["role"] as? String)?.takeIf { it in setOf("core", "client") } ?: "client"
            val deviceType = (map["deviceType"] as? String).orEmpty().ifBlank { "DESKTOP" }
            val activeProfileId = canonicalSyncProfileId((map["activeProfileId"] as? String).orEmpty())
            val caps = (map["capabilities"] as? List<*>)
                ?.mapNotNull { (it as? String)?.takeIf(String::isNotBlank) }
                ?.toSet()
                .orEmpty()
            val ver = (map["protocolVersion"] as? Number)?.toInt() ?: 1
            val updatedAt = (map["bundleUpdatedAt"] as? Number)?.toLong() ?: 0L
            return AuraNodeHello(ver, deviceId, name, role, deviceType, activeProfileId, caps, updatedAt)
        }
    }
}

data class AuraFollowedArtistWire(
    val name: String,
    val artistId: String = "",
    val imageUrl: String = "",
) {
    fun toWire(): Map<String, Any?> = linkedMapOf(
        "name" to name,
        "artistId" to artistId,
        "imageUrl" to imageUrl,
    )

    companion object {
        fun fromWire(value: Any?): AuraFollowedArtistWire? {
            val map = value as? Map<*, *> ?: return null
            val name = (map["name"] as? String)?.trim()?.takeIf { it.isNotBlank() } ?: return null
            return AuraFollowedArtistWire(
                name = name.take(256),
                artistId = (map["artistId"] as? String).orEmpty().take(128),
                imageUrl = (map["imageUrl"] as? String).orEmpty().take(2048),
            )
        }
    }
}

/**
 * Atomic ProfileBundle: binds user profile metadata, playback preferences, Deezer ARL credential,
 * likes, playlists, followed artists, and equalizer settings to a single [profileId] with a monotonic
 * [updatedAt] timestamp.
 *
 * Guarantees that a Deezer ARL can NEVER drift onto a device without its owning [profileId], name,
 * avatar, and preferred audio quality.
 */
data class AuraProfileBundle(
    val profileId: String,
    val name: String,
    val avatarIndex: Int = 0,
    val customPhotoBase64: String? = null,
    val preferredQuality: String = "LOSSLESS",
    val screensaverIdleMinutes: Int = 5,
    val deezerArl: String? = null,
    val likedTracks: List<AuraTrackReference> = emptyList(),
    val followedArtists: List<AuraFollowedArtistWire> = emptyList(),
    val playlists: List<AuraPlaylistReference> = emptyList(),
    val equalizerJson: String? = null,
    val updatedAt: Long = System.currentTimeMillis(),
) {
    val canonicalProfileId: String get() = canonicalSyncProfileId(profileId)

    fun toWire(): Map<String, Any?> = linkedMapOf(
        "profileId" to canonicalProfileId,
        "name" to name,
        "avatarIndex" to avatarIndex,
        "customPhotoBase64" to customPhotoBase64,
        "preferredQuality" to preferredQuality,
        "screensaverIdleMinutes" to screensaverIdleMinutes,
        "deezerArl" to deezerArl?.takeIf { it.length >= 32 },
        "likedTracks" to likedTracks.take(500).map(AuraTrackReference::toWire),
        "followedArtists" to followedArtists.take(300).map(AuraFollowedArtistWire::toWire),
        "playlists" to playlists.take(50).map(AuraPlaylistReference::toWire),
        "equalizerJson" to equalizerJson,
        "updatedAt" to updatedAt,
    )

    companion object {
        fun fromWire(value: Any?): AuraProfileBundle? {
            val map = value as? Map<*, *> ?: return null
            val profileId = canonicalSyncProfileId((map["profileId"] as? String).orEmpty())
            val name = (map["name"] as? String)?.trim().orEmpty().ifBlank {
                if (profileId == "p_admin") "Hovedprofil" else profileId
            }
            val avatarIndex = (map["avatarIndex"] as? Number)?.toInt()?.coerceIn(0, 64) ?: 0
            val photo = (map["customPhotoBase64"] as? String)?.takeIf { it.isNotBlank() && it.length <= 512_000 }
            val quality = (map["preferredQuality"] as? String)?.trim()?.uppercase()?.takeIf { it.isNotBlank() } ?: "LOSSLESS"
            val idleMins = (map["screensaverIdleMinutes"] as? Number)?.toInt()?.coerceIn(0, 120) ?: 5
            val arl = (map["deezerArl"] as? String)?.trim()?.takeIf { it.length in 32..512 }
            val likes = (map["likedTracks"] as? List<*>).orEmpty().mapNotNull(AuraTrackReference::fromWire)
            val follows = (map["followedArtists"] as? List<*>).orEmpty().mapNotNull(AuraFollowedArtistWire::fromWire)
            val playlists = (map["playlists"] as? List<*>).orEmpty().mapNotNull { rawPl ->
                val pl = rawPl as? Map<*, *> ?: return@mapNotNull null
                val plId = (pl["id"] as? String)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val plTitle = (pl["title"] as? String).orEmpty().ifBlank { "Spilleliste" }
                val plDesc = (pl["description"] as? String).orEmpty()
                val plTracks = (pl["tracks"] as? List<*>).orEmpty().mapNotNull(AuraTrackReference::fromWire)
                AuraPlaylistReference(plId, plTitle, plDesc, plTracks)
            }
            val eqJson = (map["equalizerJson"] as? String)?.takeIf { it.isNotBlank() && it.length <= 64_000 }
            val updatedAt = (map["updatedAt"] as? Number)?.toLong()?.coerceAtLeast(0L) ?: 0L
            return AuraProfileBundle(
                profileId = profileId,
                name = name.take(64),
                avatarIndex = avatarIndex,
                customPhotoBase64 = photo,
                preferredQuality = quality,
                screensaverIdleMinutes = idleMins,
                deezerArl = arl,
                likedTracks = likes,
                followedArtists = follows,
                playlists = playlists,
                equalizerJson = eqJson,
                updatedAt = updatedAt,
            )
        }
    }
}

fun canonicalSyncProfileId(raw: String): String {
    val t = raw.trim()
    return if (t.isBlank() || t == "main" || t == "default") "p_admin" else t
}

/**
 * Unified AuraSync node coordinator built directly on top of [AuraConnect]:
 *  - Handles `sync.hello` capability negotiation
 *  - Serves & ingests atomic [AuraProfileBundle] over `sync.pullBundle` / `sync.pushBundle`
 *    (strictly honoring `updatedAt` timestamps so newer state wins automatically)
 *  - Serves `backup.export` / `backup.restore` over the same encrypted channel
 *  - Fans out local bundle updates (e.g. ARL or profile change) to every paired peer
 */
class AuraSyncBundleNode(
    private val connect: AuraConnect,
    private val localHello: () -> AuraNodeHello,
    private val localBundle: (profileId: String?) -> AuraProfileBundle?,
    private val onRemoteBundle: (bundle: AuraProfileBundle, fromDevice: AuraConnect.PairedDevice) -> Boolean,
    private val onPeerHello: (deviceId: String, hello: AuraNodeHello) -> Unit = { _, _ -> },
) {
    private val peerHellos = ConcurrentHashMap<String, AuraNodeHello>()

    fun capabilitiesOf(deviceId: String): Set<String> = peerHellos[deviceId]?.capabilities.orEmpty()
    fun helloOf(deviceId: String): AuraNodeHello? = peerHellos[deviceId]

    fun register() {
        connect.registerSimpleCommand(AuraConnectContract.SYNC_HELLO, Permission.PLAYBACK_STATUS) { ctx ->
            AuraNodeHello.fromWire(ctx.args)?.let { remote ->
                peerHellos[ctx.device.deviceId] = remote
                onPeerHello(ctx.device.deviceId, remote)
            }
            localHello().toWire()
        }

        connect.registerSimpleCommand(AuraConnectContract.SYNC_PULL_BUNDLE, Permission.USER_SYNC) { ctx ->
            val requestedProfile = (ctx.args["profileId"] as? String)?.takeIf { it.isNotBlank() }
            val bundle = localBundle(requestedProfile)
                ?: throw AuraConnectCommandException(CallError.FAILED, "No profile bundle available")
            mapOf("bundle" to bundle.toWire())
        }

        connect.registerSimpleCommand(AuraConnectContract.SYNC_PUSH_BUNDLE, Permission.USER_SYNC) { ctx ->
            val incoming = AuraProfileBundle.fromWire(ctx.args["bundle"] ?: ctx.args)
                ?: throw AuraConnectCommandException(CallError.BAD_REQUEST, "Invalid ProfileBundle")
            val current = localBundle(incoming.canonicalProfileId)
            val applied = if (current == null || incoming.updatedAt > current.updatedAt) {
                onRemoteBundle(incoming, ctx.device)
            } else {
                false
            }
            mapOf(
                "applied" to applied,
                "localUpdatedAt" to (localBundle(incoming.canonicalProfileId)?.updatedAt ?: incoming.updatedAt),
            )
        }

        connect.registerSimpleCommand(AuraConnectContract.BACKUP_EXPORT, Permission.USER_SYNC) { ctx ->
            val requestedProfile = (ctx.args["profileId"] as? String)?.takeIf { it.isNotBlank() }
            val bundle = localBundle(requestedProfile)
                ?: throw AuraConnectCommandException(CallError.FAILED, "No backup available")
            mapOf(
                "format" to "aurasync-backup-v3",
                "exportedAt" to System.currentTimeMillis(),
                "bundle" to bundle.toWire(),
            )
        }

        connect.registerSimpleCommand(AuraConnectContract.BACKUP_RESTORE, Permission.USER_SYNC) { ctx ->
            val incoming = AuraProfileBundle.fromWire(ctx.args["bundle"])
                ?: throw AuraConnectCommandException(CallError.BAD_REQUEST, "Invalid backup bundle")
            val applied = onRemoteBundle(incoming.copy(updatedAt = maxOf(incoming.updatedAt, System.currentTimeMillis())), ctx.device)
            mapOf("restored" to applied)
        }
    }

    /** Exchanges `sync.hello` with [deviceId] and automatically pulls a newer [AuraProfileBundle] if available. */
    fun handshakeAndPull(deviceId: String, onDone: (AuraNodeHello?) -> Unit = {}) {
        val myHello = localHello()
        connect.call(deviceId, AuraConnectContract.SYNC_HELLO, myHello.toWire()) { res ->
            if (!res.ok) {
                onDone(null)
                return@call
            }
            val remote = AuraNodeHello.fromWire(res.data)
            if (remote != null) {
                peerHellos[deviceId] = remote
                onPeerHello(deviceId, remote)
                if (AuraCapabilities.SYNC_BUNDLE in remote.capabilities) {
                    val myUpdatedAt = localBundle(myHello.activeProfileId)?.updatedAt ?: 0L
                    if (remote.bundleUpdatedAt > myUpdatedAt || myUpdatedAt == 0L) {
                        pullBundleFrom(deviceId, myHello.activeProfileId)
                    } else if (myUpdatedAt > remote.bundleUpdatedAt) {
                        localBundle(myHello.activeProfileId)?.let { pushBundleTo(deviceId, it) }
                    }
                }
            }
            onDone(remote)
        }
    }

    fun pullBundleFrom(deviceId: String, profileId: String? = null, onResult: (Boolean) -> Unit = {}) {
        val args = if (profileId.isNullOrBlank()) emptyMap() else mapOf("profileId" to canonicalSyncProfileId(profileId))
        connect.call(deviceId, AuraConnectContract.SYNC_PULL_BUNDLE, args) { res ->
            if (!res.ok) {
                onResult(false)
                return@call
            }
            val incoming = AuraProfileBundle.fromWire(res.data["bundle"] ?: res.data)
            val peer = connect.pairedDevice(deviceId)
            if (incoming != null && peer != null) {
                val current = localBundle(incoming.canonicalProfileId)
                val applied = if (current == null || incoming.updatedAt > current.updatedAt) {
                    onRemoteBundle(incoming, peer)
                } else {
                    false
                }
                onResult(applied)
            } else {
                onResult(false)
            }
        }
    }

    fun pushBundleTo(deviceId: String, bundle: AuraProfileBundle, onResult: (Boolean) -> Unit = {}) {
        connect.call(deviceId, AuraConnectContract.SYNC_PUSH_BUNDLE, mapOf("bundle" to bundle.toWire())) { res ->
            onResult(res.ok)
        }
    }

    /** Fans out an updated atomic [AuraProfileBundle] to every paired AuraSync peer over LAN / Tailscale. */
    fun pushBundleToAllPeers(bundle: AuraProfileBundle) {
        connect.pairedDevices().forEach { peer ->
            pushBundleTo(peer.deviceId, bundle)
        }
    }
}
