package com.aura.amp

import com.aura.amp.i18n.tr

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.aura.amp.data.LocalAudioManager
import com.aura.amp.data.UserPreferences
import com.aura.amp.player.RepeatMode
import com.aura.amp.ui.model.Track
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import no.aura.cortex.AuraConnect
import no.aura.cortex.AuraConnectCommandException
import no.aura.cortex.AuraConnectContract
import no.aura.cortex.AuraCortex
import no.aura.cortex.AuraPlayController
import no.aura.cortex.AuraPlaySource
import no.aura.cortex.AuraTrackReference
import no.aura.cortex.CallError
import no.aura.cortex.CommandResult

/**
 * AuraConnect sender / AuraPlay v2 controller for AuraAmp.
 *
 * Pair once with a TV running AuraBox (6-digit code + matching check number), then:
 *  - [castQueue] hands the queue over in one `playback.handoff` (replaces the TV's queue, starts at the phone's position);
 *  - the TV pushes its state (`play.state`) while we follow it; older receivers are polled instead;
 *  - local songs are streamed from this phone on request (`media.open`, see [AuraPlayMediaServer]);
 *  - seek / shuffle / repeat / queue edits go through the shared AuraPlay command set.
 */
object AuraConnectManager {
    data class Device(val name: String, val host: String, val port: Int)

    data class QueueItem(val id: String, val title: String, val artist: String, val cover: String = "")

    data class RemoteState(
        val title: String = "", val artist: String = "", val album: String = "", val artwork: String = "",
        val positionMs: Long = 0, val durationMs: Long = 0, val playing: Boolean = false, val active: Boolean = false,
        val shuffle: Boolean = false, val repeat: Boolean = false, val index: Int = -1, val queueOffset: Int = 0,
        val queueItems: List<QueueItem> = emptyList(), val message: String? = null, val auraplay: Int = 1,
        val updatedAt: Long = 0,
        val repeatMode: RepeatMode = if (repeat) RepeatMode.ALL else RepeatMode.OFF,
    ) {
        /** v1 shape kept for existing UI: (title, artist) of the current and upcoming songs. */
        val queue: List<Pair<String, String>> get() = queueItems.map { it.title to it.artist }
    }

    enum class Phase { IDLE, SCANNING, CONNECTING, CONFIRM_SAS, AWAITING_APPROVAL, CONNECTED, FAILED }

    private const val PREFS = "aura_connect_v1"
    private const val KEY_LAST_TV = "last_tv"
    const val TV_QUEUE_LIMIT = 200

    private val main = Handler(Looper.getMainLooper())
    private var app: Context? = null
    @Volatile private var connectedDeviceId: String? = null
    private val mediaServer = AuraPlayMediaServer()
    private var controller: AuraPlayController? = null
    /** True when the TV accepted play.subscribe (pushes state); otherwise we poll. */
    @Volatile private var pushing = false

    private val _devices = MutableStateFlow<List<Device>>(emptyList())
    val devices: StateFlow<List<Device>> = _devices.asStateFlow()

    private val _selected = MutableStateFlow<Device?>(null)
    val selected: StateFlow<Device?> = _selected.asStateFlow()

    private val _phase = MutableStateFlow(Phase.IDLE)
    val phase: StateFlow<Phase> = _phase.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    private val _connectedTo = MutableStateFlow<Device?>(null)
    val connectedTo: StateFlow<Device?> = _connectedTo.asStateFlow()

    private val _remote = MutableStateFlow<RemoteState?>(null)
    val remote: StateFlow<RemoteState?> = _remote.asStateFlow()

    /** The check number to compare with the TV while pairing; answer with [confirmSas]. */
    private val _sas = MutableStateFlow<String?>(null)
    val sas: StateFlow<String?> = _sas.asStateFlow()
    private var sasDecision: ((Boolean) -> Unit)? = null

    private val _showRemote = MutableStateFlow(false)
    val showRemote: StateFlow<Boolean> = _showRemote.asStateFlow()
    fun openRemote() { _showRemote.value = true }
    fun closeRemote() { _showRemote.value = false }

    val isCasting: Boolean get() = _connectedTo.value != null && connectedDeviceId != null

    // ---- state: push (v2) with polling fallback (v1 receivers) ------------------------------------------------

    private val pollRunnable = object : Runnable {
        override fun run() {
            val id = connectedDeviceId ?: return
            val current = _remote.value
            val staleLimitMs = if (current?.playing == true) 25_000L else 45_000L
            val isStale = current == null || System.currentTimeMillis() - current.updatedAt > staleLimitMs
            if (!pushing || isStale) {
                AuraCortex.connect.call(id, AuraConnectContract.PLAYBACK_STATUS, emptyMap()) { res ->
                    if (res.ok) {
                        main.post { applyState(res.data) }
                    } else if (unreachable(res) && connectedDeviceId == id) {
                        // Proactively heal the AuraConnect session if Wi-Fi/power-save interrupted it.
                        AuraCortex.connect.connect(id)
                        controller?.renewNow()
                    }
                }
            }
            main.postDelayed(this, if (pushing) 12_000L else 2_000L)
        }
    }

    private fun startFollowing(deviceId: String) {
        main.removeCallbacks(pollRunnable)
        pushing = false
        controller?.follow(deviceId) { ok -> pushing = ok }
        main.post(pollRunnable)
    }

    private fun stopFollowing() {
        main.removeCallbacks(pollRunnable)
        controller?.stop()
        pushing = false
    }

    private fun applyState(data: Map<String, Any?>) {
        val rows = (data["queue"] as? List<*>)?.mapNotNull { it as? Map<*, *> }.orEmpty()
        val repeatMode = RepeatMode.fromWire(data["repeatMode"] as? String, data["repeat"] as? Boolean)
        _remote.value = RemoteState(
            title = data["title"] as? String ?: "",
            artist = data["artist"] as? String ?: "",
            album = data["album"] as? String ?: "",
            artwork = data["cover"] as? String ?: "",
            positionMs = (data["positionMs"] as? Number)?.toLong() ?: 0L,
            durationMs = (data["durationMs"] as? Number)?.toLong() ?: 0L,
            playing = data["playing"] as? Boolean ?: false,
            active = true,
            shuffle = data["shuffle"] as? Boolean ?: false,
            repeat = repeatMode != RepeatMode.OFF,
            index = (data["index"] as? Number)?.toInt() ?: -1,
            queueOffset = (data["queueOffset"] as? Number)?.toInt() ?: 0,
            queueItems = rows.map {
                QueueItem(it["id"] as? String ?: "", it["title"] as? String ?: "", it["artist"] as? String ?: "", it["cover"] as? String ?: "")
            },
            message = data["message"] as? String,
            auraplay = (data["auraplay"] as? Number)?.toInt() ?: 1,
            updatedAt = System.currentTimeMillis(),
            repeatMode = repeatMode,
        )
    }

    // ---- lifecycle --------------------------------------------------------------------------------------------

    fun init(context: Context) {
        if (app != null) return
        app = context.applicationContext
        if (!AuraCortex.isStarted) {
            try {
                AuraCortex.start(
                    AuraCortex.Config(
                        // Same folder the app's old private copy of the core used, so existing pairings survive.
                        storage = no.aura.cortex.FileSecureStorage(java.io.File(app!!.filesDir, "aura-cortex")),
                        deviceName = "AuraAmp Phone",
                        deviceType = AuraConnect.DeviceType.PHONE,
                        callbackExecutor = no.aura.compat.Executor { command -> main.post(command) },
                    )
                )
            } catch (_: Exception) {}
        }
        // Compare the check number with the TV instead of accepting it blindly (protects against a fake "TV" on the network).
        AuraCortex.connect.onConfirmSas = { code, decide ->
            main.post {
                sasDecision = decide
                _sas.value = code
                _phase.value = Phase.CONFIRM_SAS
                _message.value = tr("Does the TV show %s?", code)
            }
        }
        registerCommands()
        // AuraPlay is any-to-any: paired pads/desktops/TVs may cast to this phone and control it.
        AuraPlayReceiver.start()
        AuraCortex.connect.pairedDevices().filter { it.permissions.isEmpty() }
            .forEach { AuraCortex.connect.setPermissions(it.deviceId, no.aura.cortex.Permission.DEFAULT_CONTROLLER) }
        // Another device on this Wi-Fi asks to pair without a code: show its check number and let the user decide.
        AuraCortex.connect.onApprovePairing = { req, decide ->
            main.post {
                if (!req.codeless || _incoming.value != null) decide(no.aura.cortex.Approval.Deny)
                else {
                    incomingDecision = decide
                    _incoming.value = IncomingRequest(req.name, req.sas)
                }
            }
        }
        try { AuraCortex.connect.startAdvertisingForPairedDevices() } catch (_: Exception) {}

        // Paired TVs reconnect by themselves on the same Wi-Fi. Resume casting only if that's where we left off.
        try {
            AuraCortex.connect.reconnectAll()
            refreshPaired()
            val prefs = app!!.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val lastActive = prefs.getString(KEY_ACTIVE_TV, null)
            // Only resume casting if that device actually answers; otherwise play on the phone.
            pairedTvs.value.firstOrNull { it.deviceId == lastActive }?.let { tv ->
                reach(tv) {
                    AuraCortex.connect.call(tv.deviceId, AuraConnectContract.PLAYBACK_STATUS) { res ->
                        main.post { if (res.ok && connectedDeviceId == null) { activate(tv); applyState(res.data) } }
                    }
                }
            }
        } catch (_: Exception) {}

        registerNetworkWatcher(app!!)
        scan()
    }

    private var networkCallbackRegistered = false
    private val networkRecoverRunnable = Runnable {
        val id = connectedDeviceId ?: return@Runnable
        Thread({
            runCatching { AuraCortex.restartNetwork() }
            runCatching { mediaServer.restart() }
            runCatching { AuraCortex.connect.connect(id) }
            main.post { if (connectedDeviceId == id) controller?.renewNow() }
        }, "auraplay-net-recover").apply { isDaemon = true }.start()
    }

    private fun registerNetworkWatcher(context: Context) {
        if (networkCallbackRegistered) return
        networkCallbackRegistered = true
        runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            val req = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build()
            cm.registerNetworkCallback(req, object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = scheduleNetworkRecovery()
                override fun onLinkPropertiesChanged(network: Network, linkProperties: android.net.LinkProperties) = scheduleNetworkRecovery()
            })
        }
    }

    private fun scheduleNetworkRecovery() {
        if (connectedDeviceId == null) return
        main.removeCallbacks(networkRecoverRunnable)
        main.postDelayed(networkRecoverRunnable, 1_200L)
    }

    // ---- one-tap pairing on the same Wi-Fi (codeless, numeric comparison) ------------------------------------

    data class IncomingRequest(val name: String, val sas: String)
    private val _incoming = MutableStateFlow<IncomingRequest?>(null)
    /** Another device asks to pair with this phone; compare [IncomingRequest.sas] with its screen. */
    val incoming: StateFlow<IncomingRequest?> = _incoming.asStateFlow()
    private var incomingDecision: ((no.aura.cortex.Approval) -> Unit)? = null

    fun answerIncoming(allow: Boolean) {
        val decide = incomingDecision ?: return
        incomingDecision = null
        _incoming.value = null
        decide(if (allow) no.aura.cortex.Approval.Approve("main", no.aura.cortex.Permission.DEFAULT_CONTROLLER) else no.aura.cortex.Approval.Deny)
        if (allow) main.postDelayed({ refreshPaired() }, 1_500)
    }

    // ---- switching between this phone and paired TVs (no re-pairing) ------------------------------------------

    data class PairedTv(val deviceId: String, val name: String, val device: Device, val type: String = AuraConnect.DeviceType.TV.name)

    private const val KEY_ACTIVE_TV = "active_tv"
    private val _pairedTvs = MutableStateFlow<List<PairedTv>>(emptyList())
    /** TVs this phone is paired with — tap one to play there, no code needed again. */
    val pairedTvs: StateFlow<List<PairedTv>> = _pairedTvs.asStateFlow()

    private fun refreshPaired() {
        _pairedTvs.value = AuraCortex.connect.pairedDevices()
            .filter { it.type != AuraConnect.DeviceType.PHONE }
            .map { PairedTv(it.deviceId, it.name, Device(it.name, hostOf(it.ipAddress), portOf(it.ipAddress) ?: AuraCortex.DEFAULT_PORT), it.type.name) }
    }

    private fun activate(tv: PairedTv) {
        connectedDeviceId = tv.deviceId
        _connectedTo.value = tv.device
        _phase.value = Phase.CONNECTED
        _message.value = tr("Playing on %s", tv.name)
        keepScanning = false
        startFollowing(tv.deviceId)
        app?.let { AuraPlayCastService.start(it) }
        app?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.edit()?.putString(KEY_ACTIVE_TV, tv.deviceId)?.apply()
    }

    /** Move the music to [tv]: what the phone plays continues there from the same second; the phone goes quiet. */
    fun playOn(tv: PairedTv) {
        if (connectedDeviceId == tv.deviceId) return
        if (connectedDeviceId != null) playOnPhone(handBack = false)
        _message.value = tr("Connecting to %s …", tv.name)
        reach(tv) {
            if (connectedDeviceId == tv.deviceId) return@reach
            activate(tv)
            onConnected?.invoke()
        }
    }

    private val reachScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)

    /**
     * Reaches [tv] on the home network first; away from home, through Tailscale at the addresses AuraCore knows for
     * it. The TV proves who it is at any address, so a wrong one only fails. [then] runs on the main thread either way.
     */
    private fun reach(tv: PairedTv, then: () -> Unit) {
        AuraCortex.connect.connect(tv.deviceId) { local ->
            val context = app
            if (local || context == null) { main.post(then); return@connect }
            reachScope.launch {
                val addresses = com.aura.amp.ui.components.tailnetAddresses(context, tv.name, tv.type)
                if (addresses.isEmpty()) main.post(then)
                else AuraCortex.connect.connectVia(tv.deviceId, addresses) { main.post(then) }
            }
        }
    }

    /**
     * Move the music back to this phone: the TV pauses, and its queue continues here from the same second.
     * The pairing stays, so switching back is one tap.
     */
    fun playOnPhone(handBack: Boolean = true) {
        val id = connectedDeviceId ?: return
        val state = _remote.value
        val handOver = if (handBack && state != null) handBackQueue(state) else null
        if (handBack) AuraCortex.connect.call(id, AuraConnectContract.PLAYBACK_PAUSE) { }
        stopFollowing()
        mediaServer.stop()
        connectedDeviceId = null
        _connectedTo.value = null
        _remote.value = null
        _phase.value = Phase.IDLE
        _message.value = tr("Playing on this phone")
        app?.let { AuraPlayCastService.stop(it) }
        app?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.edit()?.remove(KEY_ACTIVE_TV)?.apply()
        handOver?.let { (tracks, positionMs) ->
            com.aura.amp.player.AudioPlayerManager.endMirror()
            if (state?.playing == true) com.aura.amp.player.AudioPlayerManager.playQueue(tracks, 0, app, positionMs)
            else com.aura.amp.player.AudioPlayerManager.loadQueue(tracks, positionMs)
        }
    }

    /** Remove the pairing with [tv] for good (it must be paired again with a code). */
    fun forget(tv: PairedTv) {
        if (connectedDeviceId == tv.deviceId) playOnPhone()
        try { AuraCortex.connect.unpair(tv.deviceId) } catch (_: Exception) {}
        refreshPaired()
        _message.value = tr("Forgot %s", tv.name)
    }

    // What we cast, keyed by the id the TV gives each track (see AuraBox toAmpTrack), so the TV's queue maps back.
    private val castTracks = java.util.concurrent.ConcurrentHashMap<String, Track>()

    private fun rememberCast(tracks: List<Track>) {
        tracks.forEach { t ->
            val w = wireTrack(t)
            val tvId = if (w.source == AuraPlaySource.DEEZER && w.sourceRef != null) "deezer:${w.sourceRef}" else "cast:${w.source}:${w.id}"
            castTracks[tvId] = t
        }
        if (castTracks.size > 2_000) castTracks.clear()
    }

    /** The TV's current song and what follows, as phone tracks, and where in the song the TV is. */
    private fun handBackQueue(state: RemoteState): Pair<List<Track>, Long>? {
        val tracks = state.queueItems.map { item ->
            castTracks[item.id] ?: Track(
                id = "tv:${item.title}|${item.artist}", title = item.title, artist = item.artist,
                coverUrl = item.cover, origin = "deezer", // non-numeric id: matched on Deezer by artist + title when played
            )
        }.filter { it.title.isNotBlank() }
        if (tracks.isEmpty()) return null
        val elapsed = if (state.playing) System.currentTimeMillis() - state.updatedAt else 0L
        return tracks to (state.positionMs + elapsed).coerceAtLeast(0L)
    }

    private fun registerCommands() {
        controller = AuraPlayController(AuraCortex.connect) { _, state -> main.post { applyState(state) } }.also { it.register() }
        // The TV asks for a link to a local song we cast to it. Only the TV we're casting to, only our own local files.
        // Runs off the main thread: opening the share socket there is refused by Android (NetworkOnMainThread).
        AuraCortex.connect.registerCommand(AuraConnectContract.MEDIA_OPEN, null) { ctx, respond ->
            Thread({
                val result = try {
                    val ctxApp = app ?: throw AuraConnectCommandException(CallError.FAILED, "Not ready")
                    if (ctx.device.deviceId != connectedDeviceId) throw AuraConnectCommandException(CallError.NOT_ALLOWED, "Not casting to this device")
                    val ref = ctx.args["sourceRef"] as? String ?: throw AuraConnectCommandException(CallError.BAD_REQUEST, "sourceRef required")
                    val file = LocalAudioManager.localFile(ctxApp, ref) ?: throw AuraConnectCommandException(CallError.FAILED, "Song not on this phone")
                    val url = mediaServer.offer(file, hostOf(ctx.device.ipAddress))
                        ?: throw AuraConnectCommandException(CallError.FAILED, "Couldn't share the song on the local network")
                    CommandResult.ok(mapOf("url" to url))
                } catch (e: AuraConnectCommandException) {
                    CommandResult.fail(e.callError, e.message)
                } catch (e: Exception) {
                    CommandResult.fail(CallError.FAILED, e.javaClass.simpleName)
                }
                respond(result)
            }, "auraplay-media-open").start()
        }
    }

    @Volatile private var keepScanning = false

    fun scan() {
        if (_connectedTo.value != null) return
        _phase.value = Phase.SCANNING
        _message.value = tr("Searching for AURA devices…")
        val list = mutableListOf<Device>()
        try {
            AuraCortex.connect.scanForAuraDevices { d ->
                main.post {
                    val dev = Device(d.name, hostOf(d.ipAddress), portOf(d.ipAddress) ?: AuraCortex.DEFAULT_PORT)
                    if (list.none { it.host == dev.host }) {
                        list.add(dev)
                        _devices.value = list.toList()
                        autoSelect()
                    }
                }
            }
        } catch (_: Exception) {}
        _devices.value = list.toList() + _devices.value.filter { d -> list.none { it.host == d.host } }
        autoSelect()
        main.removeCallbacks(stopScan)
        if (!keepScanning) main.postDelayed(stopScan, 30_000)
    }

    private fun hostOf(address: String): String {
        val a = address.trim()
        return when {
            a.startsWith("[") -> a.substring(1).substringBefore(']')
            a.count { it == ':' } == 1 -> a.substringBefore(':')
            else -> a.substringBefore('%')
        }
    }

    private fun portOf(address: String): Int? {
        val a = address.trim()
        return when {
            a.startsWith("[") -> a.substringAfter("]", "").removePrefix(":").toIntOrNull()
            a.count { it == ':' } == 1 -> a.substringAfter(':').toIntOrNull()
            else -> null
        }
    }

    fun setConnectScreenVisible(visible: Boolean) {
        if (_connectedTo.value != null) return
        keepScanning = visible
        if (visible) scan() else { main.removeCallbacks(stopScan); main.postDelayed(stopScan, 5_000) }
    }

    private val stopScan = Runnable {
        if (keepScanning || _connectedTo.value != null) return@Runnable
        try { AuraCortex.connect.stopScanning() } catch (_: Exception) {}
        if (_phase.value == Phase.SCANNING) _phase.value = Phase.IDLE
    }

    fun select(device: Device) { _selected.value = device }

    fun addManual(hostPort: String): Device? {
        val m = Regex("^\\s*((?:\\d{1,3}\\.){3}\\d{1,3}):(\\d{4,5})\\s*$").find(hostPort) ?: return null
        val d = Device("TV ${m.groupValues[1]}", m.groupValues[1], m.groupValues[2].toInt())
        _devices.value = (_devices.value.filterNot { it.host == d.host && it.port == d.port }) + d
        _selected.value = d
        return d
    }

    fun savedArl(): String? = app?.let { UserPreferences.getDeezerArlToken(it) }?.trim()?.takeIf { it.matches(Regex("[a-fA-F0-9]{100,256}")) }

    // ---- pairing ----------------------------------------------------------------------------------------------

    /** Pair with [device]: one tap (no code, compare the check number) — or with the TV's 6-digit [code] if given. */
    fun connect(device: Device, code: String, sendArl: Boolean) {
        val pin = code.filter { it.isDigit() }
        if (pin.isNotEmpty() && pin.length != 6) { _message.value = tr("The code from the TV has 6 digits."); _phase.value = Phase.FAILED; return }
        main.removeCallbacks(stopScan)
        keepScanning = false
        _selected.value = device
        _phase.value = Phase.CONNECTING
        _message.value = tr("Connecting to %s…", device.name)

        val discovered = AuraConnect.DiscoveredDevice(
            deviceId = "tv-${device.host}",
            name = device.name,
            ipAddress = "${device.host}:${device.port}",
            type = AuraConnect.DeviceType.TV,
        )
        val pairing: ((Result<AuraConnect.PairedDevice>) -> Unit) -> Unit =
            if (pin.isEmpty()) { cb -> AuraCortex.connect.pairCodeless(discovered, cb) } else { cb -> AuraCortex.connect.pairWithDevice(discovered, pin, null, cb) }
        if (pin.isEmpty()) _message.value = tr("Check the number on %s …", device.name)
        pairing { res ->
            main.post {
                _sas.value = null
                sasDecision = null
                if (res.isSuccess) {
                    val paired = res.getOrNull()
                    connectedDeviceId = paired?.deviceId
                    _connectedTo.value = device
                    _phase.value = Phase.CONNECTED
                    _message.value = tr("Connected")
                    keepScanning = false
                    try { AuraCortex.connect.stopScanning() } catch (_: Exception) {}
                    paired?.let { startFollowing(it.deviceId) }
                    app?.let { AuraPlayCastService.start(it) }
                    refreshPaired()
                    app?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.edit()
                        ?.putString(KEY_LAST_TV, device.name)?.putString(KEY_ACTIVE_TV, paired?.deviceId)?.apply()
                    onConnected?.invoke()
                    if (sendArl && !savedArl().isNullOrBlank() && paired != null) {
                        AuraCortex.connect.call(paired.deviceId, AuraConnectContract.CREDENTIAL_OFFER,
                            mapOf("kind" to AuraConnectContract.DEEZER_ARL_KIND, "value" to savedArl()!!)) { _ -> }
                    }
                } else {
                    _phase.value = Phase.FAILED
                    _message.value = res.exceptionOrNull()?.message ?: tr("Pairing failed (check the code and that the TV is on)")
                }
            }
        }
    }

    /** The user compared the check number on the phone with the one on the TV. */
    fun confirmSas(matches: Boolean) {
        val decide = sasDecision ?: return
        sasDecision = null
        _sas.value = null
        _phase.value = if (matches) Phase.AWAITING_APPROVAL else Phase.FAILED
        _message.value = if (matches) tr("Approve on the TV…") else tr("Pairing stopped: the numbers didn't match.")
        decide(matches)
    }

    /** Stop casting and continue on this phone. Keeps the pairing (use [forget] to remove it). */
    fun disconnect() = playOnPhone()

    // ---- remote control ---------------------------------------------------------------------------------------

    fun pause() = command(AuraConnectContract.PLAYBACK_PAUSE)
    fun resume() = command(AuraConnectContract.PLAYBACK_PLAY)
    fun next() = command(AuraConnectContract.PLAYBACK_NEXT)
    fun previous() = command(AuraConnectContract.PLAYBACK_PREVIOUS)
    fun togglePlay() = if (_remote.value?.playing == true) pause() else resume()
    fun seek(positionMs: Long) = command(AuraConnectContract.PLAYBACK_SEEK, mapOf("positionMs" to positionMs.coerceAtLeast(0)))
    fun setShuffle(on: Boolean) = command(AuraConnectContract.PLAYBACK_SHUFFLE, mapOf("on" to on))
    fun setRepeat(on: Boolean) = setRepeatMode(if (on) RepeatMode.ALL else RepeatMode.OFF)
    fun setRepeatMode(mode: RepeatMode): Boolean {
        _remote.value = _remote.value?.copy(repeat = mode != RepeatMode.OFF, repeatMode = mode)
        return command(
            AuraConnectContract.PLAYBACK_REPEAT,
            mapOf("on" to (mode != RepeatMode.OFF), "mode" to mode.wireValue),
        )
    }
    fun cycleRepeat() {
        val current = _remote.value?.repeatMode ?: RepeatMode.OFF
        val next = when (current) {
            RepeatMode.OFF -> RepeatMode.ALL
            RepeatMode.ALL -> RepeatMode.ONE
            RepeatMode.ONE -> RepeatMode.OFF
        }
        setRepeatMode(next)
    }
    fun removeFromQueue(index: Int) = command(AuraConnectContract.QUEUE_REMOVE, mapOf("index" to index))
    fun clearUpcoming() = command(AuraConnectContract.QUEUE_CLEAR)

    private fun command(op: String, args: Map<String, Any?> = emptyMap(), retryOnTransient: Boolean = true): Boolean {
        val id = connectedDeviceId ?: return false.also { _message.value = tr("Not connected to a TV") }
        AuraCortex.connect.call(id, op, args) { res ->
            main.post {
                if (connectedDeviceId != id) return@post
                when {
                    res.ok -> applyState(res.data)
                    retryOnTransient && res.error in setOf(CallError.UNREACHABLE, CallError.TIMEOUT) -> {
                        // A brief Wi-Fi sleep or power-save blip shouldn't tear down the cast session: reconnect and retry once.
                        AuraCortex.connect.connect(id)
                        controller?.renewNow()
                        main.postDelayed({
                            if (connectedDeviceId == id) command(op, args, retryOnTransient = false)
                        }, 1_200L)
                    }
                    unreachable(res) -> fallBackToPhone { }
                    else -> _message.value = res.message ?: tr("Command failed")
                }
            }
        }
        return true
    }

    /** Handle a queue edit on the selected device. False means playback is local. */
    fun queue(track: Track, next: Boolean = false): Boolean {
        val id = connectedDeviceId ?: return false
        if (track.isAlbum || track.title.isBlank()) {
            queueError("Select a playable song to add it to the TV queue.")
            return true
        }
        val deviceName = _connectedTo.value?.name ?: tr("The TV")
        rememberCast(listOf(track))
        sendQueueAdd(id, track, next, deviceName, retryOnTransient = true)
        return true
    }

    private fun sendQueueAdd(
        id: String,
        track: Track,
        next: Boolean,
        deviceName: String,
        retryOnTransient: Boolean,
    ) {
        AuraCortex.connect.call(id, AuraConnectContract.QUEUE_ADD,
            mapOf("track" to wireTrack(track).toWire(), "position" to if (next) "next" else "end")) { res ->
            main.post {
                if (connectedDeviceId != id) return@post
                when {
                    res.ok -> applyState(res.data)
                    retryOnTransient && res.error in setOf(CallError.UNREACHABLE, CallError.TIMEOUT) -> {
                        AuraCortex.connect.connect(id)
                        controller?.renewNow()
                        main.postDelayed({
                            if (connectedDeviceId == id) sendQueueAdd(id, track, next, deviceName, retryOnTransient = false)
                        }, 1_200L)
                    }
                    unreachable(res) -> queueError("Could not confirm the queue change on $deviceName. Check its queue before trying again.")
                    else -> queueError(res.message ?: tr("%s did not accept the queue change.", deviceName))
                }
            }
        }
    }

    private fun queueError(message: String) {
        _message.value = message
        app?.let { Toast.makeText(it, message, Toast.LENGTH_LONG).show() }
    }

    private fun unreachable(res: CommandResult) =
        !res.ok && res.error in setOf(CallError.UNREACHABLE, CallError.TIMEOUT, CallError.NOT_PAIRED)

    /** The device we cast to didn't answer: go back to playing on this phone (pairing kept), then run [then]. */
    private fun fallBackToPhone(then: () -> Unit) {
        val name = _connectedTo.value?.name ?: tr("The TV")
        playOnPhone(handBack = false)
        _message.value = tr("%s didn't answer — playing on this phone", name)
        android.widget.Toast.makeText(app, tr("%s didn't answer — playing on this phone", name), android.widget.Toast.LENGTH_LONG).show()
        then()
    }

    /** Hand [tracks] over to the TV, starting at [startIndex] (and [positionMs] into it), replacing the TV's queue. */
    fun castQueue(tracks: List<Track>, startIndex: Int = 0, positionMs: Long = 0L): String {
        val id = connectedDeviceId ?: return "Not connected to TV".also { _message.value = it }
        val playable = tracks.filter { !it.isAlbum && it.title.isNotBlank() }
        if (playable.isEmpty()) return "Couldn't send to the TV".also { _message.value = it }
        val start = tracks.getOrNull(startIndex)?.let { playable.indexOf(it) }?.takeIf { it >= 0 } ?: 0
        val ordered = (playable.drop(start) + playable.take(start)).take(TV_QUEUE_LIMIT + 1)
        rememberCast(ordered)
        val wire = ordered.map { wireTrack(it).toWire() }
        sendHandoff(id, ordered, wire, positionMs, retryOnTransient = true)
        return "Playing on ${_connectedTo.value?.name ?: "TV"}"
    }

    private fun sendHandoff(
        id: String,
        ordered: List<Track>,
        wire: List<Map<String, Any?>>,
        positionMs: Long,
        retryOnTransient: Boolean,
    ) {
        AuraCortex.connect.call(id, AuraConnectContract.PLAYBACK_HANDOFF,
            mapOf("track" to wire.first(), "upcoming" to wire.drop(1), "positionMs" to positionMs.coerceAtLeast(0))) { res ->
            main.post {
                if (connectedDeviceId != id) return@post
                when {
                    res.ok -> {
                        applyState(res.data)
                        _message.value = "Playing on ${_connectedTo.value?.name ?: "TV"}"
                    }
                    retryOnTransient && res.error in setOf(CallError.UNREACHABLE, CallError.TIMEOUT) -> {
                        AuraCortex.connect.connect(id)
                        controller?.renewNow()
                        main.postDelayed({
                            if (connectedDeviceId == id) sendHandoff(id, ordered, wire, positionMs, retryOnTransient = false)
                        }, 1_200L)
                    }
                    unreachable(res) -> fallBackToPhone { com.aura.amp.player.AudioPlayerManager.playQueue(ordered, 0, app, positionMs) }
                    else -> _message.value = res.message ?: tr("The TV didn't accept the queue")
                }
            }
        }
    }

    /** Metadata + source identifiers only — never a stream URL or a server token. */
    private fun wireTrack(t: Track): AuraTrackReference {
        val (source, ref) = when (t.origin) {
            "deezer" -> AuraPlaySource.DEEZER to t.id.removePrefix("deezer:").takeIf { it.all(Char::isDigit) }
            "local" -> AuraPlaySource.LOCAL to t.id
            "plex" -> AuraPlaySource.PLEX to t.id.removePrefix("plex:")
            "jellyfin" -> AuraPlaySource.JELLYFIN to t.id.removePrefix("jellyfin:")
            "emby" -> AuraPlaySource.EMBY to t.id.removePrefix("emby:")
            "amc" -> AuraPlaySource.AMC to t.id.removePrefix("amc:")
            else -> AuraPlaySource.CATALOG to null
        }
        return AuraTrackReference(
            id = t.id, title = t.title, artist = t.artist, durationMs = t.durationSeconds * 1000L,
            cover = t.coverUrl.takeIf { it.startsWith("https://") }, album = t.album.ifBlank { null },
            source = source, sourceRef = ref,
        )
    }

    val canSendPlaylists: Boolean get() = connectedDeviceId != null

    private val _sendProgress = MutableStateFlow<Pair<Int, Int>?>(null)
    val sendProgress: StateFlow<Pair<Int, Int>?> = _sendProgress.asStateFlow()

    fun sendPlaylists(playlists: List<Triple<String, String, List<Track>>>, liked: List<Track>?): Boolean {
        val id = connectedDeviceId ?: return false.also { _message.value = tr("Not connected to TV") }
        val all = playlists + listOfNotNull(liked?.takeIf { it.isNotEmpty() }?.let { Triple("liked", "Liked Songs", it) })
        val wire = all.map { (pid, title, tracks) ->
            mapOf("id" to pid, "title" to title, "tracks" to tracks.filter { !it.isAlbum }.map { wireTrack(it).toWire() })
        }
        _message.value = tr("Sending to the TV…")
        AuraCortex.connect.call(id, AuraConnectContract.PLAYLIST_PUSH, mapOf("playlists" to wire)) { res ->
            main.post {
                _message.value = if (res.ok) tr("Sent to the TV") else res.message ?: tr("Couldn't send the playlists")
            }
        }
        return true
    }

    var onConnected: (() -> Unit)? = null

    private fun autoSelect() {
        val current = _selected.value
        if (current != null && _devices.value.any { it.host == current.host && it.port == current.port }) return
        val last = app?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.getString(KEY_LAST_TV, null)
        _selected.value = _devices.value.firstOrNull { it.name == last } ?: _devices.value.singleOrNull() ?: current
    }
}
