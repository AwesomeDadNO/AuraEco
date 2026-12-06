package no.aura.box.jvm

import androidx.compose.runtime.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import no.aura.box.IncomingProfileBackup
import no.aura.box.ProfileSyncDevice
import no.aura.box.RemoteVideo
import no.aura.box.t
import no.aura.connect.AuraConnectNode
import no.aura.connect.handoff.InstalledAuraApp
import no.aura.connect.handoff.createDefaultLocalHandoffProvider
import no.aura.connect.model.AuraJson
import no.aura.connect.model.AuraSnapshot
import no.aura.connect.model.DeviceInfo
import no.aura.connect.model.Envelope
import no.aura.connect.model.NodeEndpoint
import no.aura.connect.model.NodeRole
import no.aura.connect.model.Platform
import no.aura.connect.modules.backup.AuraBackupModule
import no.aura.connect.modules.media.AuraMediaModule
import no.aura.connect.modules.play.AuraPlayModule
import no.aura.connect.modules.play.CastRequest
import no.aura.connect.modules.play.PlayAction
import no.aura.connect.modules.play.PlayCommand
import no.aura.connect.modules.play.PlayMediaItem
import no.aura.connect.modules.play.PlaybackState
import no.aura.connect.modules.remote.AuraRemoteModule
import no.aura.connect.modules.remote.RemoteInputEvent
import no.aura.connect.modules.remote.RemoteKey
import no.aura.connect.modules.speaker.AuraSpeakerModule
import no.aura.connect.modules.speaker.SpeakerStatus
import no.aura.connect.modules.sync.AuraSyncModule
import no.aura.connect.registry.AuraModule
import no.aura.connect.registry.AuraModuleContext
import no.aura.connect.transport.DiscoveredNode
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

internal data class BoxPairedDevice(
    val deviceId: String,
    val name: String,
    val platform: Platform,
    val host: String = "",
    val port: Int = NodeEndpoint.DEFAULT_PORT,
    val profileId: String = "main",
) {
    val isTv: Boolean get() = platform == Platform.ANDROID_TV || platform == Platform.TVOS
    val isAuraBoxDevice: Boolean get() = platform in setOf(
        Platform.ANDROID_TV, Platform.TVOS, Platform.DESKTOP_MACOS, Platform.DESKTOP_LINUX,
        Platform.DESKTOP_WINDOWS, Platform.ANDROID, Platform.IOS,
    )
}

internal data class BoxPairingInfo(
    val code: String,
    val qrData: String,
)

private data class BoxVideoPayload(
    val titleKey: String,
    val title: String,
    val season: Int? = null,
    val episode: Int? = null,
    val positionMs: Long = 0L,
    val queueOnly: Boolean = false,
) {
    fun toJson(): JsonObject = buildJsonObject {
        put("titleKey", titleKey)
        put("title", title)
        season?.let { put("season", it) }
        episode?.let { put("episode", it) }
        put("positionMs", positionMs)
        put("queueOnly", queueOnly)
    }

    companion object {
        fun fromJson(obj: JsonObject?): BoxVideoPayload? {
            obj ?: return null
            val titleKey = obj["titleKey"]?.jsonPrimitive?.contentOrNull ?: return null
            val title = obj["title"]?.jsonPrimitive?.contentOrNull ?: titleKey
            return BoxVideoPayload(
                titleKey = titleKey,
                title = title,
                season = obj["season"]?.jsonPrimitive?.intOrNull,
                episode = obj["episode"]?.jsonPrimitive?.intOrNull,
                positionMs = obj["positionMs"]?.jsonPrimitive?.longOrNull ?: 0L,
                queueOnly = obj["queueOnly"]?.jsonPrimitive?.booleanOrNull ?: false,
            )
        }
    }
}

private data class BoxBackupOfferPayload(
    val serverId: String,
    val profileId: String,
) {
    fun toJson(): JsonObject = buildJsonObject {
        put("serverId", serverId)
        put("profileId", profileId)
    }

    companion object {
        fun fromJson(obj: JsonObject?): BoxBackupOfferPayload? {
            obj ?: return null
            val serverId = obj["serverId"]?.jsonPrimitive?.contentOrNull ?: return null
            val profileId = obj["profileId"]?.jsonPrimitive?.contentOrNull ?: return null
            return BoxBackupOfferPayload(serverId = serverId, profileId = profileId)
        }
    }
}

/**
 * Clean AuraConnect-backed connections hub for AuraBox (TV, Desktop, Tablet, iPad, Remote).
 *
 * Uses a single [AuraConnectNode] with:
 *  - [AuraSyncModule] (`sync.*` — atomic [AuraSnapshot] + [no.aura.connect.modules.bundles.AuraBoxBundle])
 *  - [AuraPlayModule] (`play.*` — music/audio casting & live playback state)
 *  - [AuraRemoteModule] (`remote.*` — D-pad keys & text input)
 *  - [AuraMediaModule] (`media.*` — video/TMDB/TorBox contracts)
 *  - [AuraSpeakerModule] (`speaker.*` — multi-room Pi/Linux speakers)
 *  - [AuraBackupModule] (`backup.*`)
 *  - `box.*` module for video handoff (`box.videoPlay` / `box.videoQueue`) & profile backup offers
 *  - [no.aura.connect.handoff.LocalHandoffProvider] for on-device app-to-app import (e.g. from AuraAmp!)
 */
internal class BoxConnections(private val env: JvmEnv) {
    private val prefs = env.prefs("aura_amp_playlists")
    private val vault = env.vault("auraconnect_v1")
    private val watchScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @OptIn(ExperimentalUuidApi::class)
    private val localDeviceId: String = vault.get("node.deviceId")?.takeIf { it.isNotBlank() }
        ?: "aurabox-${Uuid.random().toHexString().take(8)}".also { vault.put("node.deviceId", it) }

    private val listenPort: Int = when (env.deviceType) {
        Platform.ANDROID_TV, Platform.TVOS -> NodeEndpoint.DEFAULT_PORT
        else -> NodeEndpoint.DEFAULT_PORT + 4
    }

    val localProfileSync = LocalProfileSync(env)

    val node: AuraConnectNode = AuraConnectNode(
        device = DeviceInfo(
            id = localDeviceId,
            name = env.deviceName,
            platform = env.deviceType,
            role = NodeRole.CLIENT,
        ),
        storage = vault,
        listenPort = listenPort,
        handoff = createDefaultLocalHandoffProvider(
            packageId = "no.aura.box",
            displayName = "AuraBox",
        ),
    )

    val syncModule: AuraSyncModule = node.register(
        AuraSyncModule(
            handoffProvider = node.handoff,
            onSnapshotApplied = { incoming ->
                watchScope.launch {
                    val portable = (incoming.modules["aurabox.connections"] as? kotlinx.serialization.json.JsonPrimitive)
                        ?.takeIf { it.isString }?.content
                    if (!portable.isNullOrBlank()) {
                        runCatching { localProfileSync.profiles?.applyConnections?.invoke(portable) }
                    }
                }
                env.callbackExecutor.execute {
                    node.applyImportedPairing(incoming)
                    val profBridge = localProfileSync.profiles
                    if (profBridge != null && incoming.core.profiles.isNotEmpty()) {
                        val existingNames = profBridge.rows().map { it.name.trim().lowercase() }.toSet()
                        var changed = false
                        for (p in incoming.core.profiles) {
                            val cleanName = p.name.trim()
                            if (cleanName.isNotEmpty() && cleanName.lowercase() !in existingNames) {
                                val archiveJson = no.aura.compat.JSONObject().apply {
                                    put("name", cleanName)
                                    p.avatarKey?.takeIf { it.isNotBlank() }?.let { put("avatar", it) }
                                }.toString()
                                if (profBridge.apply(p.id.ifBlank { "main" }, archiveJson)) {
                                    changed = true
                                }
                            }
                        }
                        if (changed) profBridge.changed()
                    }
                    refreshDevices()
                }
            },
        )
    )

    val playModule: AuraPlayModule = node.register(
        AuraPlayModule(isReceiver = true, isController = true)
    )

    val remoteModule: AuraRemoteModule = node.register(
        AuraRemoteModule(
            onInput = { ev ->
                val keys = env.remoteKeys ?: return@AuraRemoteModule
                when (ev) {
                    is RemoteInputEvent.Key -> env.callbackExecutor.execute {
                        keys.press(ev.command.key.name, ev.command.longPress)
                    }
                    is RemoteInputEvent.Text -> env.callbackExecutor.execute {
                        keys.type(ev.command.text)
                    }
                }
            },
        )
    )

    val mediaModule: AuraMediaModule = node.register(AuraMediaModule())
    val speakerModule: AuraSpeakerModule = node.register(AuraSpeakerModule(isSink = false, isController = true))
    val backupModule: AuraBackupModule = node.register(AuraBackupModule())

    private val boxModule: AuraModule = node.register(object : AuraModule {
        override val id: String = "box"
        override val capabilities: Set<String> = setOf("box.video", "box.backupOffer")
        private var ctx: AuraModuleContext? = null
        override fun onAttach(context: AuraModuleContext) { ctx = context }
        override suspend fun handle(envelope: Envelope): Envelope? {
            val context = ctx ?: return null
            return when (envelope.action) {
                "videoPlay" -> {
                    val req = runCatching { BoxVideoPayload.fromJson(envelope.payload?.jsonObject) }.getOrNull() ?: return null
                    val handler = onVideoPlay
                    val ok = if (handler != null) {
                        env.callbackExecutor.execute {
                            handler(RemoteVideo(req.titleKey, req.title, req.season, req.episode, req.positionMs))
                        }
                        true
                    } else false
                    envelope.reply(context.localDevice.id, "videoPlay.reply", buildJsonObject { put("ok", ok) })
                }
                "videoQueue" -> {
                    val req = runCatching { BoxVideoPayload.fromJson(envelope.payload?.jsonObject) }.getOrNull() ?: return null
                    val handler = onVideoQueue
                    val ok = if (handler != null) {
                        val done = kotlinx.coroutines.CompletableDeferred<Boolean>()
                        env.callbackExecutor.execute {
                            handler(RemoteVideo(req.titleKey, req.title, req.season, req.episode, 0L)) { done.complete(it) }
                        }
                        kotlinx.coroutines.withTimeoutOrNull(5_000L) { done.await() } == true
                    } else false
                    envelope.reply(context.localDevice.id, "videoQueue.reply", buildJsonObject { put("ok", ok) })
                }
                "backupOffer" -> {
                    val req = runCatching { BoxBackupOfferPayload.fromJson(envelope.payload?.jsonObject) }.getOrNull() ?: return null
                    val senderName = node.connectedPeers.value.firstOrNull { it.device.id == envelope.senderId }?.device?.name
                        ?: envelope.senderId
                    env.callbackExecutor.execute {
                        incomingProfileBackup = IncomingProfileBackup(req.serverId, req.profileId, senderName)
                    }
                    envelope.reply(context.localDevice.id, "backupOffer.reply", buildJsonObject { put("ok", true) })
                }
                else -> null
            }
        }
    })

    var pairing by mutableStateOf<BoxPairingInfo?>(null)
        private set
    var message by mutableStateOf<String?>(null)
        private set
    var localSyncDevices by mutableStateOf<List<BoxPairedDevice>>(emptyList())
        private set
    var devices by mutableStateOf<List<BoxPairedDevice>>(emptyList())
        private set
    var nearby by mutableStateOf<List<DiscoveredNode>>(emptyList())
        private set
    var request by mutableStateOf<String?>(null)
        private set
    var sas by mutableStateOf<String?>(null)
        private set
    var requestName by mutableStateOf<String?>(null)
        private set
    var requestSas by mutableStateOf<String?>(null)
        private set
    var outgoingSas by mutableStateOf<String?>(null)
        private set
    var pairingWith by mutableStateOf<String?>(null)
        private set
    var incomingPairPrompt by mutableStateOf<no.aura.connect.transport.IncomingPairPrompt?>(null)
        private set
    var requestedPairTarget by mutableStateOf<DiscoveredNode?>(null)
        private set
    var incomingProfileBackup by mutableStateOf<IncomingProfileBackup?>(null)

    val wasEnabled get() = prefs.getBoolean("enabled", false)
    val availableSpeakers: StateFlow<Map<String, SpeakerStatus>> get() = speakerModule.speakers

    @kotlin.concurrent.Volatile internal var onVideoPlay: ((RemoteVideo) -> Unit)? = null
    @kotlin.concurrent.Volatile internal var onVideoQueue: ((RemoteVideo, (Boolean) -> Unit) -> Unit)? = null
    internal var tailnetAddresses: (suspend (name: String, type: String) -> List<String>)? = null

    private var started = false
    private val startLock = Mutex()
    private val localSyncLock = Mutex()

    val remoteTargets: List<BoxPairedDevice>
        get() = if (env.remoteKeys != null) emptyList() else devices.filter { it.isTv }

    val playTargets: List<BoxPairedDevice>
        get() = devices

    val profileSyncDevices: List<ProfileSyncDevice>
        get() = devices.filter { it.isAuraBoxDevice }.map { ProfileSyncDevice(it.deviceId, it.name) }

    suspend fun start(showCode: Boolean) = startLock.withLock {
        if (!env.hasLocalNetworkAccess) return@withLock
        if (!started) {
            runCatching { node.startAndAwaitReady() }.onFailure {
                message = t("AuraConnect needs a local network connection.")
                return@withLock
            }
            started = true
            watchScope.launch {
                node.pairedPeers.collect { refreshDevices() }
            }
            watchScope.launch {
                node.discoveredNodes.collect { found ->
                    val pairedIds = node.pairedPeers.value.map { it.device.id }.toSet()
                    env.callbackExecutor.execute {
                        nearby = found.filter { it.deviceId !in pairedIds }
                        if (requestedPairTarget?.deviceId in pairedIds) {
                            requestedPairTarget = null
                        }
                    }
                }
            }
            watchScope.launch {
                node.incomingPairPrompt.collect { prompt ->
                    env.callbackExecutor.execute {
                        incomingPairPrompt = prompt
                        if (prompt != null) {
                            pairing = BoxPairingInfo(
                                code = prompt.pin,
                                qrData = "auraconnect://pair?port=${node.let { listenPort }}&pin=${prompt.pin}",
                            )
                        }
                    }
                }
            }
        }
        refreshDevices()
        if (showCode) {
            prefs.putBoolean("enabled", true)
            message = null
            val session = node.startPairingSession()
            pairing = BoxPairingInfo(
                code = session.pin,
                qrData = "auraconnect://pair?port=$listenPort&pin=${session.pin}",
            )
        }
    }

    fun scanNearby() {
        if (!started || !env.hasLocalNetworkAccess) return
        val pairedIds = node.pairedPeers.value.map { it.device.id }.toSet()
        nearby = node.discoveredNodes.value.filter { it.deviceId !in pairedIds }
        watchScope.launch { speakerModule.listSpeakers() }
    }

    fun requestPairingOn(device: DiscoveredNode) {
        requestedPairTarget = device
        message = null
        watchScope.launch {
            if (!started) start(showCode = false)
            val res = node.requestPairingPrompt(device.endpoint)
            env.callbackExecutor.execute {
                message = res.fold(
                    onSuccess = { t("Enter the 6-digit code shown on %s.", device.name) },
                    onFailure = { t("Open AuraSync on the other device and select Show pairing code.") },
                )
            }
        }
    }

    fun requestPairingOnAddress(address: String) {
        val clean = address.trim().removePrefix("http://").removePrefix("https://").removePrefix("ws://").substringBefore("/")
        val hasExplicitPort = clean.contains(':') && clean.substringAfterLast(':').toIntOrNull() != null
        val host = if (hasExplicitPort) clean.substringBeforeLast(':').trim() else clean.trim()
        val explicitPort = if (hasExplicitPort) clean.substringAfterLast(':').toIntOrNull() else null
        if (host.isBlank()) return
        val candidatePorts = if (explicitPort != null) {
            listOf(explicitPort)
        } else {
            listOf(
                NodeEndpoint.DEFAULT_PORT,
                NodeEndpoint.DEFAULT_PORT + 4,
                NodeEndpoint.DEFAULT_PORT + 2,
                NodeEndpoint.DEFAULT_PORT + 1,
            )
        }
        watchScope.launch {
            if (!started) start(showCode = false)
            for (port in candidatePorts) {
                val ep = NodeEndpoint(host = host, port = port)
                val res = node.requestPairingPrompt(ep)
                if (res.isSuccess) {
                    val remoteName = res.getOrNull()?.hostName?.takeIf { it.isNotBlank() } ?: host
                    env.callbackExecutor.execute {
                        message = t("Enter the 6-digit code shown on %s.", remoteName)
                    }
                    return@launch
                }
            }
        }
    }

    fun cancelRequestedPairing() {
        requestedPairTarget = null
    }

    fun dismissIncomingPairPrompt() {
        node.dismissIncomingPairPrompt()
        incomingPairPrompt = null
        pairing = null
    }

    fun pairWith(device: DiscoveredNode, code: String = "") {
        val pin = code.filter(Char::isDigit)
        if (pin.length != 6) {
            requestPairingOn(device)
            return
        }
        pairingWith = device.name
        message = null
        watchScope.launch {
            if (!started) start(showCode = false)
            if (!started) {
                env.callbackExecutor.execute {
                    pairingWith = null
                    message = t("AuraConnect needs a local network connection.")
                }
                return@launch
            }
            val res = node.pairWithPin(device.endpoint, pin)
            if (res.isSuccess) {
                val paired = res.getOrThrow()
                runCatching {
                    publishCurrentHandoffSnapshot()
                    syncModule.snapshot.value?.let { snap -> syncModule.pushSnapshot(snap) }
                    syncModule.pullSnapshot(paired.device.id)
                    if (localProfileSync.enabled) {
                        localProfileSync.offerConnections(syncModule, paired.device.id)
                    }
                }
            }
            env.callbackExecutor.execute {
                pairingWith = null
                if (res.isSuccess) requestedPairTarget = null
                message = res.fold(
                    onSuccess = { t("Paired with %s.", it.device.name) },
                    onFailure = { it.message ?: t("Pairing with %s didn't complete.", device.name) },
                )
                refreshDevices()
            }
        }
    }

    fun pairLocalAddress(address: String, code: String) {
        val pin = code.filter(Char::isDigit)
        if (pin.length != 6) {
            message = t("Show a fresh pairing code on the other device and try again.")
            return
        }
        val clean = address.trim().removePrefix("http://").removePrefix("https://").removePrefix("ws://").substringBefore("/")
        val hasExplicitPort = clean.contains(':') && clean.substringAfterLast(':').toIntOrNull() != null
        val host = if (hasExplicitPort) clean.substringBeforeLast(':').trim() else clean.trim()
        val explicitPort = if (hasExplicitPort) clean.substringAfterLast(':').toIntOrNull() else null
        if (host.isBlank() || (explicitPort != null && explicitPort !in 1..65535)) {
            message = t("Enter the local address and port from the other device.")
            return
        }
        val candidatePorts = if (explicitPort != null) {
            listOf(explicitPort)
        } else {
            listOf(
                NodeEndpoint.DEFAULT_PORT,
                NodeEndpoint.DEFAULT_PORT + 1,
                NodeEndpoint.DEFAULT_PORT + 2,
                NodeEndpoint.DEFAULT_PORT + 4,
            )
        }
        pairingWith = host
        message = null
        watchScope.launch {
            if (!started) start(showCode = false)
            if (!started) {
                env.callbackExecutor.execute {
                    pairingWith = null
                    message = t("AuraConnect needs a local network connection.")
                }
                return@launch
            }
            var lastError: Throwable? = null
            for (port in candidatePorts) {
                val ep = NodeEndpoint(host = host, port = port)
                node.addManualEndpoint(host, port)
                val res = node.pairWithPin(ep, pin)
                if (res.isSuccess) {
                    val paired = res.getOrThrow()
                    runCatching {
                        publishCurrentHandoffSnapshot()
                        syncModule.snapshot.value?.let { snap -> syncModule.pushSnapshot(snap) }
                        syncModule.pullSnapshot(paired.device.id)
                        if (localProfileSync.enabled) {
                            localProfileSync.offerConnections(syncModule, paired.device.id)
                        }
                    }
                    env.callbackExecutor.execute {
                        pairingWith = null
                        requestedPairTarget = null
                        message = t("Paired with %s.", paired.device.name)
                        refreshDevices()
                    }
                    return@launch
                }
                lastError = res.exceptionOrNull()
            }
            env.callbackExecutor.execute {
                pairingWith = null
                message = lastError?.message ?: t("Pairing with %s didn't complete.", host)
                refreshDevices()
            }
        }
    }

    suspend fun reach(deviceId: String): Boolean {
        if (!started) return false
        if (node.connectedPeers.value.any { it.device.id == deviceId }) return true
        if (node.connectToPairedPeer(deviceId).isSuccess) return true
        val peer = devices.firstOrNull { it.deviceId == deviceId } ?: return false
        val addrs = runCatching { tailnetAddresses?.invoke(peer.name, peer.platform.name) }.getOrNull().orEmpty()
        for (addr in addrs) {
            val host = addr.substringBefore(':').trim()
            val port = addr.substringAfter(':', "").toIntOrNull() ?: peer.port
            if (host.isNotBlank() && node.connectToPairedPeer(deviceId, NodeEndpoint(host, port)).isSuccess) {
                return true
            }
        }
        return false
    }

    suspend fun sendVideo(deviceId: String, video: RemoteVideo, queueOnly: Boolean): Boolean {
        if (!reach(deviceId)) return false
        val reply = node.request(
            Envelope(
                id = "box-vid-${no.aura.connect.util.currentTimeMillis()}",
                senderId = localDeviceId,
                targetId = deviceId,
                module = "box",
                action = if (queueOnly) "videoQueue" else "videoPlay",
                payload = BoxVideoPayload(video.titleKey, video.title, video.season, video.episode, video.positionMs, queueOnly).toJson(),
            ),
            timeoutMs = 8_000L,
        )
        return reply != null
    }

    suspend fun sendRemoteKey(deviceId: String, key: RemoteKey, longPress: Boolean = false): Boolean {
        if (!reach(deviceId)) return false
        return remoteModule.sendKey(deviceId, key, longPress)
    }

    suspend fun sendRemoteText(deviceId: String, text: String, submit: Boolean = false): Boolean {
        if (!reach(deviceId)) return false
        return remoteModule.sendText(deviceId, text, submit)
    }

    suspend fun castAudio(deviceId: String, tracks: List<PlayMediaItem>, queueOnly: Boolean): Boolean {
        if (tracks.isEmpty() || !reach(deviceId)) return false
        return if (queueOnly) {
            tracks.all { playModule.sendCommand(deviceId, PlayCommand(PlayAction.QUEUE_ADD, item = it)) }
        } else {
            playModule.cast(deviceId, CastRequest(items = tracks, autoPlay = true))
        }
    }

    suspend fun sendAudioCommand(deviceId: String, action: PlayAction): Boolean {
        if (!reach(deviceId)) return false
        return playModule.sendCommand(deviceId, PlayCommand(action))
    }

    fun remoteAudioState(deviceId: String): PlaybackState? = playModule.remoteStates.value[deviceId]

    suspend fun sendProfileBackupOffer(deviceId: String, serverId: String, profileId: String): Boolean {
        if (!reach(deviceId)) return false
        val reply = node.request(
            Envelope(
                id = "box-bak-${no.aura.connect.util.currentTimeMillis()}",
                senderId = localDeviceId,
                targetId = deviceId,
                module = "box",
                action = "backupOffer",
                payload = BoxBackupOfferPayload(serverId, profileId).toJson(),
            ),
            timeoutMs = 8_000L,
        )
        return reply != null
    }

    suspend fun discoverLocalHandoffApps(): List<InstalledAuraApp> = node.handoff.discoverLocalApps()

    suspend fun importFromLocalApp(packageId: String): Result<AuraSnapshot> =
        node.handoff.importFromApp(packageId).onSuccess { snap ->
            node.applyImportedPairing(snap)
            syncModule.applySnapshotLocally(snap, publishToHandoff = true)
        }

    suspend fun shareLocalProfile(device: String, profile: String) {
        if (started) localProfileSync.share(syncModule, device, profile)
    }

    suspend fun acceptLocalProfile(profile: String?) {
        if (started) localProfileSync.accept(syncModule, profile)
    }

    suspend fun shareLocalConnections(device: String) {
        if (started) localProfileSync.offerConnections(syncModule, device)
    }

    suspend fun shareLocalSimkl(device: String) {
        if (started) localProfileSync.offerSimkl(syncModule, device)
    }

    suspend fun pollLocalProfiles(manual: Boolean = false) = localSyncLock.withLock {
        if (started) localProfileSync.poll(syncModule, devices.map { it.deviceId }.toSet(), manual)
    }

    fun decide(approved: Boolean) {
        request = null
        requestName = null
        requestSas = null
    }

    fun confirmOutgoing(matches: Boolean) {
        outgoingSas = null
    }

    fun closePairing() {
        pairing = null
        sas = null
    }

    fun refreshDevices() {
        if (!started) return
        val list = node.pairedPeers.value.map { p ->
            BoxPairedDevice(
                deviceId = p.device.id,
                name = p.device.name,
                platform = p.device.platform,
                host = p.lastEndpoint?.host.orEmpty(),
                port = p.lastEndpoint?.port ?: NodeEndpoint.DEFAULT_PORT,
            )
        }
        devices = list
        localSyncDevices = list.filter { it.isAuraBoxDevice }
        publishCurrentHandoffSnapshot()
    }

    fun publishCurrentHandoffSnapshot() {
        watchScope.launch {
            runCatching {
                val now = no.aura.connect.util.currentTimeMillis()
                val localRows = localProfileSync.profiles?.rows?.invoke().orEmpty()
                val auraProfiles = if (localRows.isNotEmpty()) {
                    localRows.map { row ->
                        no.aura.connect.model.AuraProfile(
                            id = row.id,
                            name = row.name,
                            avatarKey = row.avatar.toString(),
                            updatedAt = now,
                        )
                    }
                } else {
                    listOf(
                        no.aura.connect.model.AuraProfile(
                            id = "main",
                            name = env.deviceName,
                            updatedAt = now,
                        )
                    )
                }
                val trusted = node.pairedPeers.value.map { p ->
                    no.aura.connect.model.TrustedPeerDevice(
                        deviceId = p.device.id,
                        name = p.device.name,
                        platform = p.device.platform.name,
                        sharedSecretBase64 = p.sharedKeyBase64,
                        host = p.lastEndpoint?.host.orEmpty(),
                        port = p.lastEndpoint?.port ?: 0,
                    )
                }
                val corePeer = node.pairedPeers.value.firstOrNull { it.device.role == no.aura.connect.model.NodeRole.CORE }
                val pairedCoreCreds = corePeer?.lastEndpoint?.let { ep ->
                    no.aura.connect.model.PairedCoreCredentials(
                        coreDeviceId = corePeer.device.id,
                        coreName = corePeer.device.name,
                        lanUrl = "http://${ep.host}:${ep.port}",
                        corePublicKeyBase64 = corePeer.publicKeyBase64,
                        clientPrivateKeyBase64 = corePeer.sharedKeyBase64,
                    )
                }
                val existingCore = syncModule.snapshot.value?.core?.pairedCore
                val portableConnections = runCatching { localProfileSync.profiles?.readConnections?.invoke() }.getOrNull().orEmpty()
                val snap = AuraSnapshot(
                    snapshotId = "box-$localDeviceId-$now",
                    createdAt = now,
                    sourceApp = env.deviceName.substringBefore(" ·").ifBlank { "AuraBox" },
                    sourceDeviceId = localDeviceId,
                    core = no.aura.connect.model.CoreBundle(
                        activeProfileId = auraProfiles.first().id,
                        profiles = auraProfiles,
                        pairedCore = pairedCoreCreds ?: existingCore,
                        trustedPeers = trusted,
                        globalPreferences = no.aura.connect.model.GlobalPreferences(
                            language = no.aura.box.I18n.language.code,
                            updatedAt = now,
                        ),
                    ),
                    modules = if (portableConnections.isNotBlank()) {
                        mapOf("aurabox.connections" to kotlinx.serialization.json.JsonPrimitive(portableConnections))
                    } else emptyMap(),
                )
                syncModule.applySnapshotLocally(snap, publishToHandoff = true, notifyApplied = false)
            }
        }
    }

    suspend fun applyImportedHandoffSnapshot(snap: AuraSnapshot) {
        node.applyImportedPairing(snap)
        syncModule.applySnapshotLocally(snap, publishToHandoff = true)
        val lang = snap.core.globalPreferences.language
        if (lang.isNotBlank()) {
            no.aura.box.I18n.language = no.aura.box.Language.fromCode(lang)
        }
        val profBridge = localProfileSync.profiles
        if (profBridge != null && snap.core.profiles.isNotEmpty()) {
            val existingNames = profBridge.rows().map { it.name.trim().lowercase() }.toSet()
            var changed = false
            for (p in snap.core.profiles) {
                val cleanName = p.name.trim()
                if (cleanName.isNotEmpty() && cleanName.lowercase() !in existingNames) {
                    val archiveJson = no.aura.compat.JSONObject().apply {
                        put("name", cleanName)
                        p.avatarKey?.takeIf { it.isNotBlank() }?.let { put("avatar", it) }
                    }.toString()
                    if (profBridge.apply(p.id.ifBlank { "main" }, archiveJson)) {
                        changed = true
                    }
                }
            }
            if (changed) profBridge.changed()
        }
        refreshDevices()
    }

    fun forget(id: String) {
        if (!started) return
        watchScope.launch {
            node.unpairPeer(id)
            env.callbackExecutor.execute {
                localProfileSync.disconnectDevice(id)
                refreshDevices()
            }
        }
    }

    fun stop() {
        closePairing()
        if (started) {
            started = false
            watchScope.launch { node.stop() }
        }
    }
}
