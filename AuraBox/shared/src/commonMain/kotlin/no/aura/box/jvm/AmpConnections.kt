package no.aura.box.jvm

import kotlinx.coroutines.IO

import no.aura.compat.System

import no.aura.box.t
import androidx.compose.runtime.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import no.aura.cortex.*
import no.aura.compat.JSONArray
import no.aura.compat.JSONObject
import no.aura.compat.URI
import kotlin.time.Duration.Companion.minutes

/** AuraConnect receiver and AuraAmp playlists, from the TV app. AuraBox has one profile, "main". */
internal class AmpConnections(private val env: JvmEnv) {
    private val profiles = object { val active = "main" }
    private val vault = env.vault("aura_amp")
    private val prefs = env.prefs("aura_amp_playlists")
    val localProfileSync = LocalProfileSync(env)
    suspend fun shareLocalProfile(device: String, profile: String) {
        if (started) localProfileSync.share(connect, device, profile)
    }
    suspend fun acceptLocalProfile(profile: String?) {
        if (started) localProfileSync.accept(connect, profile)
    }
    suspend fun shareLocalConnections(device: String) {
        if (started) localProfileSync.offerConnections(connect, device)
    }
    suspend fun shareLocalSimkl(device: String) {
        if (started) localProfileSync.offerSimkl(connect, device)
    }
    private val localSyncLock = Mutex()
    suspend fun pollLocalProfiles(manual: Boolean = false) = localSyncLock.withLock {
        if (started) localProfileSync.poll(connect, playTargets.map { it.deviceId }.toSet(), manual)
    }
    private val connect get() = AuraCortex.connect
    private var contentProfile = "main"
    private fun playlistPrefs(profile: String) = if (profile == "main") prefs else env.prefs("aura_amp_playlists_$profile")
    fun selectContentProfile(id: String) {
        if (id == contentProfile) return
        contentProfile = id
        playlists = readPlaylists(id)
    }

    var playlists by mutableStateOf(readPlaylists("main"))
        private set
    var arlConfigured by mutableStateOf(vault.get("deezer") != null)
        private set
    var pairing by mutableStateOf<AuraConnect.PairingSession?>(null)
        private set
    var message by mutableStateOf<String?>(null)
        private set
    var localSyncDevices by mutableStateOf<List<AuraConnect.PairedDevice>>(emptyList())
        private set
    var devices by mutableStateOf<List<AuraConnect.PairedDevice>>(emptyList())
        private set
    var player: AmpPlayer? = null
    /** The "Play on" picker is open. */
    var showPlayOn by mutableStateOf(false)
    private var pendingDevice: String? = null
    var credentialDevice by mutableStateOf<String?>(null)
        private set
    private var approval: ((Approval) -> Unit)? = null
    val wasEnabled get() = prefs.getBoolean("enabled", false)
    private fun elapsed() = System.nanoTime() / 1_000_000
    private var started = false
    var request by mutableStateOf<String?>(null)
        private set
    var sas by mutableStateOf<String?>(null)
        private set
    private var credentialDeadline = 0L

    private fun readPlaylists(profile: String): List<AuraPlaylistReference> = runCatching {
        val rows = JSONArray(playlistPrefs(profile).getString("playlists") ?: "[]")
        (0 until rows.length()).map { i ->
            val row = rows.getJSONObject(i)
            val tracks = row.getJSONArray("tracks")
            AuraPlaylistReference(row.getString("id"), row.getString("title"), "", (0 until tracks.length()).mapNotNull { j ->
                val item = tracks.getJSONObject(j)
                AuraTrackReference.fromWire(item.keys().asSequence().associateWith { key -> item.opt(key) })
            })
        }
    }.getOrDefault(emptyList())

    fun localPlaylistsSnapshot(): String = JSONArray(readPlaylists("main").map { JSONObject(it.toWire()) }).toString()

    fun restoreLocalPlaylists(snapshot: String) {
        val rows = runCatching { JSONArray(snapshot) }.getOrNull() ?: return
        if (rows.length() > 50) return
        if (playlistPrefs("main").putString("playlists", snapshot) && contentProfile == "main") playlists = readPlaylists("main")
    }

    var onPlaylistImported: (AuraPlaylistReference) -> Unit = {}

    fun importPlaylist(list: AuraPlaylistReference, publish: Boolean = true) {
        val updated = (listOf(list) + playlists.filterNot { it.id == list.id }).take(50)
        val serialized = JSONArray(updated.map { JSONObject(it.toWire()) }).toString()
        require(serialized.length <= 2_000_000) { "Spillelistelagringen er full" }
        require(playlistPrefs(contentProfile).putString("playlists", serialized)) { "Kunne ikke lagre spillelisten" }
        playlists = updated
        if (publish && contentProfile == "main") onPlaylistImported(list)
    }

    fun arl(): String? = if (profiles.active == "main") vault.get("deezer") else null

    fun saveArl(value: String): Boolean {
        val clean = value.trim()
        if (profiles.active != "main" || !clean.matches(Regex("[a-fA-F0-9]{100,256}"))) return false
        return runCatching { vault.put("deezer", clean); arlConfigured = true; true }.getOrDefault(false)
    }

    fun clearArl() {
        if (profiles.active == "main") { vault.remove("deezer"); arlConfigured = false }
    }

    private val startLock = Mutex()

    suspend fun start(showCode: Boolean) = startLock.withLock {
        if (profiles.active != "main" || !env.hasLocalNetworkAccess) return@withLock
        if (!started) {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    AuraCortex.start(AuraCortex.Config(env.vault("aura_cortex"), env.deviceName, env.deviceType,
                        policy = AuraGuard.GuardPolicy(pairingCodeLifetime = 2.minutes),
                        callbackExecutor = env.callbackExecutor))
                }.isSuccess
            }
            if (!ok) { message = t("AuraConnect needs a local network connection."); return@withLock }
            started = true
            installHandlers()
            // Visible to devices on this network: paired ones reconnect, new ones can ask for one-tap pairing.
            connect.startAdvertisingForPairedDevices()
        }
        refreshDevices()
        if (showCode) {
            prefs.putBoolean("enabled", true)
            message = null
            var session = connect.startAdvertisingAsReceiver()
            if (URI(session.qrData).rawQuery?.contains("host=") != true) {
                withContext(Dispatchers.IO) { AuraCortex.restartNetwork() }
                session = connect.startAdvertisingAsReceiver()
            }
            if (URI(session.qrData).rawQuery?.contains("host=") != true) {
                closePairing()
                message = t("AuraConnect found no local address.")
            } else pairing = session
        }
    }

    var incomingProfileBackup by mutableStateOf<no.aura.box.IncomingProfileBackup?>(null)
    val profileSyncDevices get() = playTargets.filter {
        it.profileId == "main" && it.type in setOf(AuraConnect.DeviceType.DESKTOP, AuraConnect.DeviceType.TABLET, AuraConnect.DeviceType.TV)
    }.map { no.aura.box.ProfileSyncDevice(it.deviceId, it.name) }

    suspend fun sendProfileBackupOffer(deviceId: String, serverId: String, profileId: String): Boolean {
        if (profileSyncDevices.none { it.id == deviceId }) return false
        val reply = kotlinx.coroutines.CompletableDeferred<Boolean>()
        connect.call(deviceId, "aurabox.profile.backup.offer", mapOf("server_id" to serverId, "profile_id" to profileId)) {
            reply.complete(it.ok)
        }
        return kotlinx.coroutines.withTimeoutOrNull(8000) { reply.await() } == true
    }

    private fun installHandlers() {
        localProfileSync.register(connect)
        connect.registerSimpleCommand("aurabox.profile.backup.offer", null) { ctx ->
            val server = (ctx.args["server_id"] as? String)?.takeIf { it.length in 1..128 }
            val profile = (ctx.args["profile_id"] as? String)?.takeIf { it.matches(Regex("[a-zA-Z0-9_-]{1,128}")) }
            if (ctx.profileId != "main" || server == null || profile == null || incomingProfileBackup != null) {
                throw AuraConnectCommandException(CallError.NOT_ALLOWED, "Profile backup offer rejected")
            }
            incomingProfileBackup = no.aura.box.IncomingProfileBackup(server, profile, ctx.device.name)
            mapOf("offered" to true)
        }
        val importer = AuraPlaylistPushHandler {
            object : AuraPlaylistSink {
                override fun canReceive() = contentProfile == "main"
                override fun importOne(playlist: AuraPlaylistReference) = importPlaylist(playlist)
            }
        }
        connect.registerSimpleCommand(AuraConnectContract.PLAYLIST_PUSH, Permission.PLAYLIST_SYNC) { ctx ->
            if (ctx.profileId != "main") throw AuraConnectCommandException(CallError.NOT_ALLOWED, "Feil profil")
            importer.execute(ctx)
        }
        connect.registerSimpleCommand(AuraConnectContract.CREDENTIAL_OFFER, null) { ctx ->
            val kind = ctx.args["kind"] as? String
            val value = ctx.args["value"] as? String
            if (ctx.profileId != "main" || ctx.device.deviceId != credentialDevice || elapsed() >= credentialDeadline || kind !in setOf("deezer.arl", "deezer-arl") ||
                value == null || !saveArl(value)) throw AuraConnectCommandException(CallError.NOT_ALLOWED, "Deezer ARL ble ikke mottatt")
            credentialDeadline = 0L
            credentialDevice = null
            message = t("Deezer ARL received and saved.")
            mapOf("stored" to true)
        }
        // AuraPlay v2: the full playback / queue command set from the shared core, around this device's player.
        val playback = AuraPlaybackCommandHandler { if (profiles.active == "main" && player != null) playbackTarget else null }
        AuraPlaybackCommandHandler.PLAYBACK_OPERATIONS.forEach { op ->
            connect.registerSimpleCommand(op, AuraConnectContract.permissionFor(op)) { ctx ->
                if (ctx.profileId != "main" || profiles.active != "main")
                    throw AuraConnectCommandException(CallError.NOT_ALLOWED, "AuraAmp er ikke tilgjengelig")
                commandSender = ctx.device.deviceId
                try { playback.execute(ctx) } finally { commandSender = null }
            }
        }
        events.register { ctx -> ctx.profileId == "main" && profiles.active == "main" }
        startWatching()
        connect.onApprovePairing = { req, decide ->
            // A codeless (same-network, one-tap) request may arrive any time; a code request needs the pairing screen open.
            if (profiles.active != "main" || (pairing == null && !req.codeless) || approval != null) decide(Approval.Deny)
            else {
                approval = decide
                pendingDevice = req.deviceId
                request = "${req.name.take(48)} · ${req.shortFingerprint}"
                requestName = req.name.take(48)
                requestSas = req.sas
                // AuraConnect gives up after 60 s without an answer; drop the prompt too, or every later request
                // would be refused as "already pending".
                watchScope.launch {
                    delay(60_000)
                    env.callbackExecutor.execute { if (approval === decide) this@AmpConnections.decide(false) }
                }
            }
        }
        remote.register()
        env.remoteKeys?.let { keys ->
            no.aura.cortex.AuraRemoteTarget(connect, press = keys::press, type = keys::type, showing = keys::showing).register()
            // AuraPlay for video: the TV plays a title another device picked, finding its own source.
            no.aura.cortex.AuraVideoTarget(connect) { r ->
                val play = onVideoPlay ?: return@AuraVideoTarget false
                env.callbackExecutor.execute { play(no.aura.box.RemoteVideo(r.titleKey, r.title, r.season, r.episode, r.positionMs)) }
                true
            }.register()
        }
        connect.onShowSas = { code -> if (pairing != null) sas = code }
        connect.onDevicePaired = { refreshDevices() }
        connect.onDeviceUnpaired = { deviceId ->
            localProfileSync.disconnectDevice(deviceId)
            if (credentialDevice == deviceId) {
                credentialDevice = null
                credentialDeadline = 0L
            }
            refreshDevices()
        }
    }

    // ---- One-tap pairing on the same network (codeless, numeric comparison) -----------------------------------

    /** Incoming request: who asks, and the check number to compare with their screen. */
    var requestName by mutableStateOf<String?>(null)
        private set
    var requestSas by mutableStateOf<String?>(null)
        private set
    /** Outgoing pairing: the check number to confirm here, while [pairingWith] waits for approval there. */
    var outgoingSas by mutableStateOf<String?>(null)
        private set
    var pairingWith by mutableStateOf<String?>(null)
        private set
    private var outgoingDecide: ((Boolean) -> Unit)? = null
    /** AuraConnect devices on this network that aren't paired yet. */
    var nearby by mutableStateOf<List<AuraConnect.DiscoveredDevice>>(emptyList())
        private set

    private var nearbyScan: Job? = null

    fun scanNearby() {
        if (!started || !env.hasLocalNetworkAccess) return
        nearby = emptyList()
        nearbyScan?.cancel()
        fun scan() {
            val paired = connect.pairedDevices().map { it.deviceId }.toSet()
            connect.scanForAuraDevices { device ->
                if (device.deviceId !in paired && nearby.none { it.deviceId == device.deviceId }) {
                    nearby = nearby + device
                }
            }
        }
        scan()
        // A startup reconnect may already have occupied the transport's six-second scan.
        nearbyScan = watchScope.launch {
            delay(6_500)
            if (started && env.hasLocalNetworkAccess && nearby.none { it.type.isAuraBoxDevice() }) scan()
        }
    }

    /** Pair with [device] without a code: confirm the check number here, approve on the other screen. */
    fun pairWith(device: AuraConnect.DiscoveredDevice, code: String = "") {
        if (!started || pairingWith != null) return
        pairingWith = device.name
        message = t("Approve on %s …", device.name)
        connect.onConfirmSas = { sas, decide -> env.callbackExecutor.execute { outgoingDecide = decide; outgoingSas = sas } }
        connect.pairWithDevice(device, code) { result ->
            env.callbackExecutor.execute {
                pairingWith = null
                outgoingSas = null
                outgoingDecide = null
                val paired = result.getOrNull()
                message = if (paired != null) t("Paired with %s.", paired.name)
                else pairingFailure((result.exceptionOrNull() as? AuraConnect.PairingException)?.error, device.name)
                if (paired != null) nearby = nearby.filterNot { it.deviceId == paired.deviceId }
                refreshDevices()
            }
        }
    }

    private fun pairingFailure(error: AuraConnect.PairingError?, name: String): String = when (error) {
        AuraConnect.PairingError.WRONG_CODE, AuraConnect.PairingError.CODE_EXPIRED, AuraConnect.PairingError.NOT_ADVERTISING ->
            t("Show a fresh pairing code on the other device and try again.")
        AuraConnect.PairingError.UNREACHABLE ->
            t("Could not reach the other device. Keep AuraBox open on the same local network.")
        AuraConnect.PairingError.DENIED ->
            t("Open the main profile on the other device and approve the pairing request.")
        AuraConnect.PairingError.SAS_REJECTED -> t("The pairing numbers did not match.")
        AuraConnect.PairingError.BUSY -> t("Finish the pending pairing on the other device first.")
        else -> t("Pairing with %s didn't complete.", name)
    }

    fun pairLocalAddress(address: String, code: String) {
        val host = address.substringBeforeLast(':')
        val port = address.substringAfterLast(':', "").toIntOrNull()
        if (port == null || port !in 1..65535 || host.split('.').size != 4 ||
            host.split('.').any { octet -> octet.isEmpty() || octet.any { it !in '0'..'9' } ||
                octet.toIntOrNull()?.let { it in 0..255 } != true }) {
            message = t("Enter the local address and port from the other device.")
            return
        }
        pairWith(AuraConnect.DiscoveredDevice("", t("Other device"), "$host:$port", AuraConnect.DeviceType.TV), code)
    }

    fun confirmOutgoing(matches: Boolean) {
        val decide = outgoingDecide ?: return
        outgoingDecide = null
        outgoingSas = null
        decide(matches)
    }

    // ---- AuraPlay controller: play on another device -------------------------------------------------------

    /** Controls the device we play on; its state is mirrored into [player]. */
    val remote = AuraPlayRemote(AuraCortex.connect) { state -> env.callbackExecutor.execute { player?.applyRemote(state) } }

    /** This device as a remote for a paired TV; never on the TV itself (it is the one being steered). */
    val remoteControl by lazy { no.aura.cortex.AuraRemoteControl(AuraCortex.connect) }
    val remoteTargets: List<AuraConnect.PairedDevice> get() =
        if (env.remoteKeys != null) emptyList() else devices.filter { it.type == AuraConnect.DeviceType.TV }

    /** Set by the TV app: plays a title another device sent ("Play on TV"). Null where films cannot play. */
    @kotlin.concurrent.Volatile internal var onVideoPlay: ((no.aura.box.RemoteVideo) -> Unit)? = null
    val videoControl by lazy { no.aura.cortex.AuraVideoControl(AuraCortex.connect) }

    /** A device's tailnet addresses, asked of AuraCore (set by the extensions when AuraCore is paired). */
    internal var tailnetAddresses: (suspend (name: String, type: String) -> List<String>)? = null

    /**
     * Reaches a paired device: on the local network first, then through Tailscale at the addresses AuraCore knows
     * for it. The device proves who it is either way, so a wrong address only fails.
     */
    suspend fun reach(deviceId: String): Boolean {
        if (!started) return false
        val local = kotlinx.coroutines.CompletableDeferred<Boolean>()
        connect.connect(deviceId) { local.complete(it) }
        if (local.await()) return true
        val device = connect.pairedDevices().firstOrNull { it.deviceId == deviceId } ?: return false
        val addresses = runCatching { tailnetAddresses?.invoke(device.name, device.type.name) }.getOrNull().orEmpty()
        if (addresses.isEmpty()) return false
        val remote = kotlinx.coroutines.CompletableDeferred<Boolean>()
        connect.connectVia(deviceId, addresses) { remote.complete(it) }
        return remote.await()
    }

    /** Every paired device we could play on (phones, pads, desktops, TVs — AuraPlay is any-to-any). */
    val playTargets: List<AuraConnect.PairedDevice> get() = if (started) connect.pairedDevices() else emptyList()

    /**
     * Move the music to [device]: our queue continues there from the same second, this device goes quiet. The device
     * is reached first (home network, else Tailscale), so it also works away from home.
     */
    fun playOn(device: AuraConnect.PairedDevice) {
        val p = player ?: return
        if (p.remote != null && remote.target == device.deviceId) return
        watchScope.launch {
            runCatching { reach(device.deviceId) }
            env.callbackExecutor.execute { moveTo(device) }
        }
    }

    private fun moveTo(device: AuraConnect.PairedDevice) {
        val p = player ?: return
        if (p.remote != null && remote.target == device.deviceId) return
        if (p.remote != null) remote.release()
        val upNext = p.queue.drop(p.index.coerceAtLeast(0))
        val positionMs = p.position()
        val wasPlaying = p.playing
        val localRepeatMode = p.repeatMode
        val localShuffle = p.shuffle
        remote.select(device.deviceId)
        p.attachRemote(remote, device.name)
        if (upNext.isNotEmpty() && (wasPlaying || positionMs > 0)) {
            remote.handoff(upNext.map { it.toReference() }, positionMs)
            if (localRepeatMode != AuraRepeatMode.OFF) remote.repeatMode(localRepeatMode)
            if (localShuffle) remote.shuffle(true)
        }
    }

    /** Move the music back here: the other device pauses, its queue continues on this one from the same second. */
    fun playHere() {
        val p = player ?: return
        if (p.remote == null) return
        val state = remote.state
        val tracks = state?.queue?.map { AmpTrack(it.id.ifBlank { "remote:${it.title}|${it.artist}" }, it.title, it.artist, it.cover.takeIf { c -> c.startsWith("https://") }) }
        remote.release(pause = true)
        p.detachRemote(tracks, state?.positionNowMs() ?: 0L, play = state?.playing ?: true)
    }

    // ---- AuraPlay v2 receiver ------------------------------------------------------------------------------------

    /** The paired device whose command is being handled (commands run one at a time on AuraConnect's callback thread). */
    private var commandSender: String? = null

    private val playbackTarget = object : AuraPlaybackTarget {
        private fun p() = player ?: throw AuraConnectCommandException(CallError.FAILED, "AuraAmp er ikke tilgjengelig")
        private fun AuraTrackReference.local() = toAmpTrack(commandSender)
        override fun resume() = p().resume()
        override fun pause() = p().pause()
        override fun next() = p().next()
        override fun previous() = p().previous()
        override fun seek(positionMs: Long) = p().seekTo(positionMs)
        override fun setShuffle(on: Boolean?) { val pl = p(); pl.shuffle = on ?: !pl.shuffle }
        override fun setRepeat(on: Boolean?) {
            val pl = p()
            if (on == null) pl.cycleRepeat()
            else pl.repeatMode = if (on) AuraRepeatMode.ALL else AuraRepeatMode.OFF
        }
        override fun setRepeatMode(mode: String) { p().repeatMode = AuraRepeatMode.normalize(mode, null) }
        override fun add(track: AuraTrackReference, position: String) =
            if (position == "next") p().insertNext(track.local()) else p().add(track.local())
        override fun removeFromQueue(index: Int) = p().removeAt(index)
        override fun moveInQueue(from: Int, to: Int) = p().move(from, to)
        override fun clearQueue() = p().clearUpcoming()
        override fun handoff(track: AuraTrackReference, upcoming: List<AuraTrackReference>, positionMs: Long) {
            // Someone cast here while this device was playing on another one: play here again.
            if (p().remote != null) { remote.release(); p().detachRemote() }
            p().play((listOf(track) + upcoming).map { it.local() }, 0, positionMs)
        }
        override fun snapshot() = p().remoteStatus()
    }

    /** Pushes the player's state to subscribed controllers (phones/pads following this device). */
    private val events = AuraPlayEvents(AuraCortex.connect, { player?.remoteStatus() })
    private val watchScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var watcher: Job? = null

    /** Every 400 ms, on the player's thread: push when something visible changed, and every 5 s while playing. */
    private fun startWatching() {
        watcher?.cancel()
        var last = ""
        var lastPush = 0L
        watcher = watchScope.launch {
            while (isActive) {
                delay(400)
                if (!events.hasSubscribers) continue
                env.callbackExecutor.execute {
                    val p = player ?: return@execute
                    val current = p.queue.getOrNull(p.index)
                    val signature = "${p.index}|${p.queue.size}|${current?.id}|${p.playing}|${p.shuffle}|${p.repeatMode}|${p.message}"
                    val now = System.currentTimeMillis()
                    if (signature != last || (p.playing && now - lastPush > 5_000)) {
                        last = signature
                        lastPush = now
                        events.changed(p.remoteStatus())
                    }
                }
            }
        }
    }

    /**
     * A local file cast from [senderId]: ask that phone for a short-lived link. Accepted only as plain HTTP to a private
     * LAN address that is the sender's own address, so a paired device can't point this player anywhere else.
     */
    suspend fun openCastMedia(senderId: String, ref: String): String? {
        repeat(2) { attempt ->
            val senderHost = connect.pairedDevice(senderId)?.ipAddress?.substringBeforeLast(':')?.trim('[', ']') ?: return null
            val reply = kotlinx.coroutines.CompletableDeferred<CommandResult>()
            connect.call(senderId, AuraConnectContract.MEDIA_OPEN, mapOf("sourceRef" to ref)) { reply.complete(it) }
            val result = kotlinx.coroutines.withTimeoutOrNull(10_000) { reply.await() }
            if (result != null && result.ok) {
                val url = result.data["url"] as? String ?: return null
                val uri = runCatching { URI(url) }.getOrNull() ?: return null
                val host = uri.host ?: return null
                val latestHost = connect.pairedDevice(senderId)?.ipAddress?.substringBeforeLast(':')?.trim('[', ']') ?: senderHost
                return url.takeIf {
                    uri.scheme == "http" && uri.userInfo == null && (host == senderHost || host == latestHost) &&
                        no.aura.os.v2.mediaserver.ServerAddress.isPrivateLan(host) && it.length <= 512
                }
            }
            val transient = result == null || result.error in setOf(CallError.UNREACHABLE, CallError.TIMEOUT)
            if (!transient || attempt > 0) return null
            runCatching { connect.connect(senderId) }
            delay(800L)
        }
        return null
    }

    fun decide(approved: Boolean, receiveArl: Boolean = false) {
        val callback = approval ?: return
        approval = null
        request = null
        requestName = null
        requestSas = null
        pairing = null
        sas = null
        credentialDevice = pendingDevice.takeIf { approved && receiveArl }
        pendingDevice = null
        credentialDeadline = if (approved && receiveArl) elapsed() + 30_000 else 0L
        val permissions = Permission.DEFAULT_CONTROLLER +
            if (receiveArl) setOf(Permission.CREDENTIAL_RECEIVE) else emptySet()
        callback(if (approved && profiles.active == "main") Approval.Approve("main", permissions) else Approval.Deny)
        message = null
    }

    fun closePairing() {
        decide(false)
        if (started) connect.closePairing()
        pairing = null
        sas = null
        credentialDeadline = 0L
        credentialDevice = null
    }

    fun allowArlFrom(device: AuraConnect.PairedDevice) {
        if (!started || profiles.active != "main" || device.profileId != "main" ||
            devices.none { it.deviceId == device.deviceId }) return
        credentialDevice = device.deviceId
        credentialDeadline = elapsed() + 120_000
        message = t("Send the Deezer ARL from %s within two minutes.", device.name)
    }

    fun expireArlWindow() {
        if (credentialDevice != null && elapsed() >= credentialDeadline) {
            credentialDevice = null
            message = t("The window for receiving the Deezer ARL is closed.")
        }
    }

    fun sendArlTo(device: AuraConnect.PairedDevice) {
        if (!started || profiles.active != "main" || device.profileId != "main" ||
            devices.none { it.deviceId == device.deviceId }) return
        val token = arl() ?: return
        message = t("Sending the Deezer ARL to %s …", device.name)
        connect.call(device.deviceId, AuraConnectContract.CREDENTIAL_OFFER,
            mapOf("kind" to "deezer.arl", "value" to token)) { result ->
            message = if (result.ok) t("Deezer ARL sent.") else t("The phone did not accept the Deezer ARL.")
        }
    }

    fun refreshDevices() {
        if (!started) return
        val paired = connect.pairedDevices()
        devices = paired.filter { it.profileId == "main" }
        localSyncDevices = paired.filter { it.type.isAuraBoxDevice() && localSyncPairingScope(it.profileId) }
    }

    fun forget(id: String) { if (profiles.active == "main" && started) connect.unpair(id) }

    fun stop() {
        closePairing()
        if (started) {
            connect.unregisterCommand(LocalProfileSync.CONNECTIONS_OFFER)
            connect.unregisterCommand(LocalProfileSync.SIMKL_OFFER)
            connect.unregisterCommand(LocalProfileSync.OFFER)
            connect.unregisterCommand(LocalProfileSync.ACCEPT)
            connect.unregisterCommand(LocalProfileSync.EXCHANGE)
            connect.unregisterCommand("aurabox.profile.backup.offer")
            connect.unregisterCommand(AuraConnectContract.PLAYLIST_PUSH)
            connect.unregisterCommand(AuraConnectContract.CREDENTIAL_OFFER)
            AuraPlaybackCommandHandler.PLAYBACK_OPERATIONS.forEach(connect::unregisterCommand)
            listOf(AuraConnectContract.REMOTE_KEY, AuraConnectContract.REMOTE_TEXT, AuraConnectContract.REMOTE_HELLO,
                AuraConnectContract.VIDEO_PLAY).forEach(connect::unregisterCommand)
            events.unregister()
            watcher?.cancel()
            watcher = null
            AuraCortex.stop()
            started = false
        }
    }
}
