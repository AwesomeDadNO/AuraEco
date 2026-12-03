package no.aura.amp.desktop.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import no.aura.amp.desktop.model.RepeatMode
import no.aura.amp.desktop.model.TrackItem
import no.aura.compat.Executor
import no.aura.cortex.Approval
import no.aura.cortex.AuraConnect
import no.aura.cortex.AuraConnectContract
import no.aura.cortex.AuraCortex
import no.aura.cortex.AuraPlayController
import no.aura.cortex.AuraPlaySource
import no.aura.cortex.AuraRepeatMode
import no.aura.cortex.AuraTrackReference
import no.aura.cortex.CallError
import no.aura.cortex.CommandResult
import no.aura.cortex.FileSecureStorage
import no.aura.cortex.Permission
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Desktop AuraPlay v2 controller powered by `AuraCortex` and `AuraPlayController` (`no.aura.connect:auraconnect-core:4.0.0`).
 * Mirrors AuraAmp Android's `AuraConnectManager`:
 *  - Discovers AuraBox TVs on LAN, supports both 6-digit code and codeless SAS numeric-comparison pairing
 *  - Hands over queues with `playback.handoff` (metadata + source identifiers only)
 *  - Subscribes to live receiver pushes (`play.subscribe` / `play.state`) with `playback.status` polling fallback
 */
class DesktopAuraPlayGateway : AuraPlayGateway {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var started = false
    private var controller: AuraPlayController? = null
    private var pollJob: Job? = null
    @Volatile private var connectedDeviceId: String? = null
    @Volatile private var pushing = false

    private var sasDecision: ((Boolean) -> Unit)? = null
    private var incomingDecision: ((Approval) -> Unit)? = null

    private val _pairedDevices = MutableStateFlow<List<AuraPlayDevice>>(emptyList())
    override val pairedDevices: StateFlow<List<AuraPlayDevice>> = _pairedDevices.asStateFlow()

    private val _discoveredDevices = MutableStateFlow<List<AuraPlayDevice>>(emptyList())
    override val discoveredDevices: StateFlow<List<AuraPlayDevice>> = _discoveredDevices.asStateFlow()

    private val _connectedDevice = MutableStateFlow<AuraPlayDevice?>(null)
    override val connectedDevice: StateFlow<AuraPlayDevice?> = _connectedDevice.asStateFlow()

    private val _remoteState = MutableStateFlow<AuraPlayRemoteState?>(null)
    override val remoteState: StateFlow<AuraPlayRemoteState?> = _remoteState.asStateFlow()

    private val _phase = MutableStateFlow(AuraPlayPhase.IDLE)
    override val phase: StateFlow<AuraPlayPhase> = _phase.asStateFlow()

    private val _statusMessage = MutableStateFlow<String?>(null)
    override val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    private val _pendingSas = MutableStateFlow<PendingSasPrompt?>(null)
    override val pendingSas: StateFlow<PendingSasPrompt?> = _pendingSas.asStateFlow()

    private val seenDiscovered = ConcurrentHashMap<String, AuraPlayDevice>()

    override fun start() {
        if (started) return
        started = true
        runCatching {
            if (!AuraCortex.isStarted) {
                AuraCortex.start(
                    AuraCortex.Config(
                        storage = FileSecureStorage(File(DesktopStorage.dataDir, "aura-cortex")),
                        deviceName = DesktopStorage.deviceName,
                        deviceType = AuraConnect.DeviceType.DESKTOP,
                        callbackExecutor = Executor { block -> scope.launch { block() } },
                    )
                )
            }
            AuraCortex.connect.onConfirmSas = { code, decide ->
                sasDecision = decide
                val targetName = _discoveredDevices.value.firstOrNull()?.name ?: "AuraBox TV"
                _pendingSas.value = PendingSasPrompt(targetName, code, isIncoming = false)
                _phase.value = AuraPlayPhase.CONFIRM_SAS
                _statusMessage.value = "Viser TV-en kontrolltallet $code?"
            }
            AuraCortex.connect.onApprovePairing = { req, decide ->
                if (!req.codeless || _pendingSas.value != null) {
                    decide(Approval.Deny)
                } else {
                    incomingDecision = decide
                    _pendingSas.value = PendingSasPrompt(req.name, req.sas, isIncoming = true)
                    _statusMessage.value = "${req.name} ønsker å pare (kode ${req.sas})"
                }
            }
            controller = AuraPlayController(AuraCortex.connect) { deviceId, data ->
                if (deviceId == connectedDeviceId) {
                    applyRemoteState(deviceId, data)
                }
            }.also { it.register() }

            AuraCortex.connect.pairedDevices()
                .filter { it.permissions.isEmpty() }
                .forEach { AuraCortex.connect.setPermissions(it.deviceId, Permission.DEFAULT_CONTROLLER) }

            AuraCortex.connect.startAdvertisingForPairedDevices()
            AuraCortex.connect.reconnectAll()
            refreshPaired()
            scan()
        }.onFailure { err ->
            _statusMessage.value = "AuraConnect startet ikke: ${err.message}"
        }
    }

    override fun scan() {
        if (!AuraCortex.isStarted) return
        _phase.value = if (connectedDeviceId != null) AuraPlayPhase.CONNECTED else AuraPlayPhase.SCANNING
        _statusMessage.value = "Søker etter AuraBox / AuraPlay-enheter på lokalnettet…"
        seenDiscovered.clear()
        runCatching {
            AuraCortex.connect.scanForAuraDevices { found ->
                val host = hostOf(found.ipAddress)
                val port = portOf(found.ipAddress) ?: AuraCortex.DEFAULT_PORT
                val dev = AuraPlayDevice(
                    deviceId = found.deviceId,
                    name = found.name,
                    host = host,
                    port = port,
                    type = found.type.name,
                    isPaired = _pairedDevices.value.any { it.deviceId == found.deviceId },
                    isConnected = connectedDeviceId == found.deviceId,
                )
                seenDiscovered["$host:$port"] = dev
                _discoveredDevices.value = seenDiscovered.values.sortedBy { it.name }
            }
        }
        scope.launch {
            delay(8_000L)
            runCatching { AuraCortex.connect.stopScanning() }
            if (_phase.value == AuraPlayPhase.SCANNING) {
                _phase.value = AuraPlayPhase.IDLE
                if (_discoveredDevices.value.isEmpty() && _pairedDevices.value.isEmpty()) {
                    _statusMessage.value = "Ingen AuraBox TV funnet ennå — prøv søk på nytt."
                }
            }
        }
    }

    override fun pairDevice(device: AuraPlayDevice, code: String) {
        if (!AuraCortex.isStarted) start()
        val pin = code.filter { it.isDigit() }
        if (pin.isNotEmpty() && pin.length != 6) {
            _phase.value = AuraPlayPhase.FAILED
            _statusMessage.value = "Paringskoden fra TV-en har 6 sifre."
            return
        }
        _phase.value = AuraPlayPhase.CONNECTING
        _statusMessage.value = if (pin.isEmpty()) "Sammenlign kontrolltallet på ${device.name}…" else "Kobler til ${device.name}…"

        val discovered = AuraConnect.DiscoveredDevice(
            deviceId = device.deviceId.ifBlank { "tv-${device.host}" },
            name = device.name,
            ipAddress = "${device.host}:${device.port}",
            type = AuraConnect.DeviceType.entries.firstOrNull { it.name == device.type } ?: AuraConnect.DeviceType.TV,
        )
        val callback: (Result<AuraConnect.PairedDevice>) -> Unit = { res ->
            _pendingSas.value = null
            sasDecision = null
            if (res.isSuccess) {
                val paired = res.getOrNull()
                if (paired != null) {
                    refreshPaired()
                    activateDevice(paired.deviceId, paired.name, hostOf(paired.ipAddress), portOf(paired.ipAddress) ?: AuraCortex.DEFAULT_PORT, paired.type.name)
                }
            } else {
                _phase.value = AuraPlayPhase.FAILED
                _statusMessage.value = res.exceptionOrNull()?.message ?: "Paring feilet mot ${device.name}."
            }
        }
        if (pin.isEmpty()) {
            AuraCortex.connect.pairCodeless(discovered, callback)
        } else {
            AuraCortex.connect.pairWithDevice(discovered, pin, null, callback)
        }
    }

    override fun confirmSas(matches: Boolean) {
        val pending = _pendingSas.value ?: return
        _pendingSas.value = null
        if (pending.isIncoming) {
            val decide = incomingDecision ?: return
            incomingDecision = null
            decide(if (matches) Approval.Approve("main", Permission.DEFAULT_CONTROLLER) else Approval.Deny)
            if (matches) {
                scope.launch {
                    delay(1_500L)
                    refreshPaired()
                }
            }
        } else {
            val decide = sasDecision ?: return
            sasDecision = null
            _phase.value = if (matches) AuraPlayPhase.AWAITING_APPROVAL else AuraPlayPhase.FAILED
            _statusMessage.value = if (matches) "Godkjenn på ${pending.deviceName}…" else "Paring avbrutt: tallene stemte ikke."
            decide(matches)
        }
    }

    override fun connectPaired(deviceId: String) {
        val dev = _pairedDevices.value.firstOrNull { it.deviceId == deviceId } ?: return
        if (connectedDeviceId == deviceId) return
        _phase.value = AuraPlayPhase.CONNECTING
        _statusMessage.value = "Kobler til ${dev.name} via AuraPlay v2…"
        AuraCortex.connect.connect(deviceId) {
            activateDevice(dev.deviceId, dev.name, dev.host, dev.port, dev.type)
        }
    }

    private fun activateDevice(deviceId: String, name: String, host: String, port: Int, type: String) {
        connectedDeviceId = deviceId
        val activeDev = AuraPlayDevice(deviceId, name, host, port, type, isPaired = true, isConnected = true)
        _connectedDevice.value = activeDev
        _phase.value = AuraPlayPhase.CONNECTED
        _statusMessage.value = "Tilkoblet $name (AuraPlay v2)"
        refreshPaired()
        startFollowing(deviceId)
    }

    private fun startFollowing(deviceId: String) {
        stopFollowing()
        pushing = false
        controller?.follow(deviceId) { ok -> pushing = ok }
        pollJob = scope.launch {
            while (isActive && connectedDeviceId == deviceId) {
                val current = _remoteState.value
                val staleLimit = if (current?.playing == true) 20_000L else 40_000L
                val isStale = current == null || System.currentTimeMillis() - current.updatedAtMs > staleLimit
                if (!pushing || isStale) {
                    AuraCortex.connect.call(deviceId, AuraConnectContract.PLAYBACK_STATUS, emptyMap()) { res ->
                        if (res.ok) {
                            applyRemoteState(deviceId, res.data)
                        } else if (isTransientError(res) && connectedDeviceId == deviceId) {
                            AuraCortex.connect.connect(deviceId)
                            controller?.renewNow()
                        }
                    }
                }
                delay(if (pushing) 10_000L else 2_000L)
            }
        }
    }

    private fun stopFollowing() {
        pollJob?.cancel()
        pollJob = null
        controller?.stop()
        pushing = false
    }

    override fun disconnectRemote(pauseRemote: Boolean) {
        val id = connectedDeviceId ?: return
        if (pauseRemote) {
            AuraCortex.connect.call(id, AuraConnectContract.PLAYBACK_PAUSE) { }
        }
        stopFollowing()
        connectedDeviceId = null
        _connectedDevice.value = null
        _remoteState.value = null
        _phase.value = AuraPlayPhase.IDLE
        _statusMessage.value = "Spiller lokalt på denne Mac-en"
        refreshPaired()
    }

    override fun forgetDevice(deviceId: String) {
        if (connectedDeviceId == deviceId) disconnectRemote(pauseRemote = false)
        runCatching { AuraCortex.connect.unpair(deviceId) }
        refreshPaired()
    }

    override fun handoffQueue(tracks: List<TrackItem>, startIndex: Int, positionMs: Long) {
        val id = connectedDeviceId ?: return
        val playable = tracks.filter { it.title.isNotBlank() }
        if (playable.isEmpty()) return
        val start = startIndex.coerceIn(0, playable.lastIndex)
        val ordered = (playable.drop(start) + playable.take(start)).take(200)
        val wire = ordered.map { toWireTrack(it).toWire() }
        AuraCortex.connect.call(
            id,
            AuraConnectContract.PLAYBACK_HANDOFF,
            mapOf(
                "track" to wire.first(),
                "upcoming" to wire.drop(1),
                "positionMs" to positionMs.coerceAtLeast(0L),
            ),
        ) { res ->
            if (res.ok) {
                applyRemoteState(id, res.data)
            } else {
                _statusMessage.value = res.message ?: "Mottakeren godtok ikke køen."
            }
        }
    }

    override fun play() = sendCommand(AuraConnectContract.PLAYBACK_PLAY)
    override fun pause() = sendCommand(AuraConnectContract.PLAYBACK_PAUSE)
    override fun togglePlay() = if (_remoteState.value?.playing == true) pause() else play()
    override fun next() = sendCommand(AuraConnectContract.PLAYBACK_NEXT)
    override fun previous() = sendCommand(AuraConnectContract.PLAYBACK_PREVIOUS)
    override fun seekTo(positionMs: Long) = sendCommand(AuraConnectContract.PLAYBACK_SEEK, mapOf("positionMs" to positionMs.coerceAtLeast(0L)))
    override fun setShuffle(enabled: Boolean) = sendCommand(AuraConnectContract.PLAYBACK_SHUFFLE, mapOf("on" to enabled))
    override fun setRepeatMode(mode: RepeatMode) {
        val wire = when (mode) {
            RepeatMode.OFF -> AuraRepeatMode.OFF
            RepeatMode.ALL -> AuraRepeatMode.ALL
            RepeatMode.ONE -> AuraRepeatMode.ONE
        }
        sendCommand(AuraConnectContract.PLAYBACK_REPEAT, mapOf("on" to (mode != RepeatMode.OFF), "mode" to wire))
    }
    override fun removeFromQueue(index: Int) = sendCommand(AuraConnectContract.QUEUE_REMOVE, mapOf("index" to index.coerceAtLeast(0)))

    private fun sendCommand(op: String, args: Map<String, Any?> = emptyMap()) {
        val id = connectedDeviceId ?: return
        AuraCortex.connect.call(id, op, args) { res ->
            if (res.ok) {
                applyRemoteState(id, res.data)
            } else if (isTransientError(res) && connectedDeviceId == id) {
                AuraCortex.connect.connect(id)
                controller?.renewNow()
            } else {
                _statusMessage.value = res.message ?: "AuraPlay-kommando feilet."
            }
        }
    }

    private fun applyRemoteState(deviceId: String, data: Map<String, Any?>) {
        val rows = (data["queue"] as? List<*>)?.mapNotNull { it as? Map<*, *> }.orEmpty()
        val repeatWire = AuraRepeatMode.normalize(data["repeatMode"] as? String, data["repeat"] as? Boolean)
        val repeatMode = when (repeatWire) {
            AuraRepeatMode.ONE -> RepeatMode.ONE
            AuraRepeatMode.ALL -> RepeatMode.ALL
            else -> RepeatMode.OFF
        }
        val devName = _connectedDevice.value?.name ?: "AuraBox TV"
        _remoteState.value = AuraPlayRemoteState(
            deviceId = deviceId,
            deviceName = devName,
            title = data["title"] as? String ?: "",
            artist = data["artist"] as? String ?: "",
            album = data["album"] as? String ?: "",
            coverUrl = data["cover"] as? String ?: "",
            positionMs = (data["positionMs"] as? Number)?.toLong() ?: 0L,
            durationMs = (data["durationMs"] as? Number)?.toLong() ?: 0L,
            playing = data["playing"] as? Boolean ?: false,
            active = true,
            shuffle = data["shuffle"] as? Boolean ?: false,
            repeatMode = repeatMode,
            index = (data["index"] as? Number)?.toInt() ?: -1,
            queueItems = rows.map {
                AuraPlayQueueItem(
                    id = it["id"] as? String ?: "",
                    title = it["title"] as? String ?: "",
                    artist = it["artist"] as? String ?: "",
                    coverUrl = it["cover"] as? String ?: "",
                )
            },
            auraplayVersion = (data["auraplay"] as? Number)?.toInt() ?: 2,
            updatedAtMs = System.currentTimeMillis(),
        )
    }

    private fun toWireTrack(t: TrackItem): AuraTrackReference {
        val (source, ref) = when (t.origin) {
            "amc" -> AuraPlaySource.AMC to t.sourceRef.ifBlank { t.id.removePrefix("amc:") }
            "local" -> AuraPlaySource.LOCAL to t.id
            else -> AuraPlaySource.CATALOG to null
        }
        return AuraTrackReference(
            id = t.id,
            title = t.title,
            artist = t.artist,
            durationMs = t.durationSec * 1000L,
            cover = t.coverUrl.takeIf { it.startsWith("https://") },
            album = t.album.ifBlank { null },
            source = source,
            sourceRef = ref,
        )
    }

    private fun refreshPaired() {
        val devices = runCatching { AuraCortex.connect.pairedDevices() }.getOrDefault(emptyList())
        _pairedDevices.value = devices.map {
            AuraPlayDevice(
                deviceId = it.deviceId,
                name = it.name,
                host = hostOf(it.ipAddress),
                port = portOf(it.ipAddress) ?: AuraCortex.DEFAULT_PORT,
                type = it.type.name,
                isPaired = true,
                isConnected = it.deviceId == connectedDeviceId,
            )
        }
    }

    override fun stop() {
        stopFollowing()
        runCatching { AuraCortex.connect.stopScanning() }
        started = false
    }

    private fun isTransientError(res: CommandResult): Boolean =
        !res.ok && res.error in setOf(CallError.UNREACHABLE, CallError.TIMEOUT)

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
}
