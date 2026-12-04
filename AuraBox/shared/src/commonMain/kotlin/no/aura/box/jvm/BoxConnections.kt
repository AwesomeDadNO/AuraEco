package no.aura.box.jvm

import kotlinx.coroutines.IO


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
import no.aura.compat.URI
import kotlin.time.Duration.Companion.minutes

/** AuraConnect pairing, profile sync and video handoff for AuraBox. */
internal class BoxConnections(private val env: JvmEnv) {
    private val profiles = object { val active = "main" }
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
    var pairing by mutableStateOf<AuraConnect.PairingSession?>(null)
        private set
    var message by mutableStateOf<String?>(null)
        private set
    var localSyncDevices by mutableStateOf<List<AuraConnect.PairedDevice>>(emptyList())
        private set
    var devices by mutableStateOf<List<AuraConnect.PairedDevice>>(emptyList())
        private set
    private var approval: ((Approval) -> Unit)? = null
    val wasEnabled get() = prefs.getBoolean("enabled", false)
    private var started = false
    var request by mutableStateOf<String?>(null)
        private set
    var sas by mutableStateOf<String?>(null)
        private set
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
        connect.onApprovePairing = { req, decide ->
            // A codeless (same-network, one-tap) request may arrive any time; a code request needs the pairing screen open.
            if (profiles.active != "main" || (pairing == null && !req.codeless) || approval != null) decide(Approval.Deny)
            else {
                approval = decide
                request = "${req.name.take(48)} · ${req.shortFingerprint}"
                requestName = req.name.take(48)
                requestSas = req.sas
                // AuraConnect gives up after 60 s without an answer; drop the prompt too, or every later request
                // would be refused as "already pending".
                watchScope.launch {
                    delay(60_000)
                    env.callbackExecutor.execute { if (approval === decide) this@BoxConnections.decide(false) }
                }
            }
        }
        env.remoteKeys?.let { keys ->
            no.aura.cortex.AuraRemoteTarget(connect, press = keys::press, type = keys::type, showing = keys::showing).register()
            // AuraPlay for video: the TV plays a title another device picked, finding its own source.
            no.aura.cortex.AuraVideoTarget(connect) { r ->
                val play = onVideoPlay ?: return@AuraVideoTarget false
                env.callbackExecutor.execute { play(no.aura.box.RemoteVideo(r.titleKey, r.title, r.season, r.episode, r.positionMs)) }
                true
            }.register()
            connect.registerCommand(AuraConnectContract.VIDEO_QUEUE_ADD, Permission.QUEUE_EDIT) { ctx, respond ->
                val request = no.aura.cortex.AuraVideoRequest.fromWire(ctx.args)
                val enqueue = onVideoQueue
                if (request == null || enqueue == null) {
                    respond(no.aura.cortex.CommandResult.fail(no.aura.cortex.CallError.BAD_REQUEST, "Videokø er utilgjengelig."))
                } else env.callbackExecutor.execute {
                    enqueue(no.aura.box.RemoteVideo(request.titleKey, request.title, request.season, request.episode, 0)) { added ->
                        respond(if (added) no.aura.cortex.CommandResult.ok()
                        else no.aura.cortex.CommandResult.fail(no.aura.cortex.CallError.FAILED, "Tittelen kunne ikke legges i kø."))
                    }
                }
            }
        }
        connect.onShowSas = { code -> if (pairing != null) sas = code }
        connect.onDevicePaired = { refreshDevices() }
        connect.onDeviceUnpaired = { deviceId ->
            localProfileSync.disconnectDevice(deviceId)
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

    /** This device as a remote for a paired TV; never on the TV itself (it is the one being steered). */
    val remoteControl by lazy { no.aura.cortex.AuraRemoteControl(AuraCortex.connect) }
    val remoteTargets: List<AuraConnect.PairedDevice> get() =
        if (env.remoteKeys != null) emptyList() else devices.filter { it.type == AuraConnect.DeviceType.TV }

    /** Set by the TV app: plays a title another device sent ("Play on TV"). Null where films cannot play. */
    @kotlin.concurrent.Volatile internal var onVideoPlay: ((no.aura.box.RemoteVideo) -> Unit)? = null
    @kotlin.concurrent.Volatile internal var onVideoQueue: ((no.aura.box.RemoteVideo, (Boolean) -> Unit) -> Unit)? = null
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

    private val watchScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    fun decide(approved: Boolean) {
        val callback = approval ?: return
        approval = null
        request = null
        requestName = null
        requestSas = null
        pairing = null
        sas = null
        callback(if (approved) Approval.Approve("main", Permission.DEFAULT_CONTROLLER) else Approval.Deny)
        message = null
    }

    fun closePairing() {
        decide(false)
        if (started) connect.closePairing()
        pairing = null
        sas = null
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
            listOf(AuraConnectContract.REMOTE_KEY, AuraConnectContract.REMOTE_TEXT, AuraConnectContract.REMOTE_HELLO,
                AuraConnectContract.VIDEO_PLAY, AuraConnectContract.VIDEO_QUEUE_ADD).forEach(connect::unregisterCommand)
            AuraCortex.stop()
            started = false
        }
    }
}
