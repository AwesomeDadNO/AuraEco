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
import no.aura.amp.desktop.model.paletteForKey
import no.aura.compat.Executor
import no.aura.cortex.Approval
import no.aura.cortex.AuraCapabilities
import no.aura.cortex.AuraConnect
import no.aura.cortex.AuraConnectCommandException
import no.aura.cortex.AuraConnectContract
import no.aura.cortex.AuraCortex
import no.aura.cortex.AuraGuard
import no.aura.cortex.AuraNodeHello
import no.aura.cortex.AuraPlayController
import no.aura.cortex.AuraPlayEvents
import no.aura.cortex.AuraPlaySource
import no.aura.cortex.AuraPlaybackCommandHandler
import no.aura.cortex.AuraPlaybackTarget
import no.aura.cortex.AuraPlaylistPushHandler
import no.aura.cortex.AuraPlaylistReference
import no.aura.cortex.AuraPlaylistSink
import no.aura.cortex.AuraProfileBundle
import no.aura.cortex.AuraRepeatMode
import no.aura.cortex.AuraSyncBundleNode
import no.aura.cortex.AuraTrackReference
import no.aura.cortex.CallError
import no.aura.cortex.CommandResult
import no.aura.cortex.FileSecureStorage
import no.aura.cortex.Permission
import no.aura.cortex.canonicalSyncProfileId
import java.io.File
import java.net.URI
import java.net.URLDecoder
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.minutes

/**
 * Full Desktop & Android TV AuraPlay v2 controller & receiver powered by `AuraCortex`:
 *  - Starts strictly on `Dispatchers.IO` (Android-safe, zero NetworkOnMainThreadException!)
 *  - Advertises presence on LAN (UDP 47132 + TCP 47131/ephemeral) with both 1-tap codeless SAS pairing AND 6-digit pairing code
 *  - Casts queues with `playback.handoff` (catalog/Deezer/AMC/Plex/local) AND serves local Mac MP3/FLAC files
 *    on-demand over LAN via `AuraPlayMediaServer` + `media.open` (IP-locked, 256-bit token, HTTP Range 206)
 *  - Full AuraPlay v2 receiver: playback control, queue add/next/remove/move/clear, playlists.push, and Deezer ARL credential.offer
 */
class DesktopAuraPlayGateway(
    private val isTvDevice: Boolean = false,
) : AuraPlayGateway {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mediaServer = AuraPlayMediaServer()
    private val sharedLocalFiles = ConcurrentHashMap<String, File>()

    @Volatile private var started = false
    private var controller: AuraPlayController? = null
    private var receiverEvents: AuraPlayEvents? = null
    private var syncBundleNode: AuraSyncBundleNode? = null
    private var pollJob: Job? = null
    private var incomingTimeoutJob: Job? = null
    @Volatile private var connectedDeviceId: String? = null
    @Volatile private var pushing = false
    @Volatile private var localBridge: LocalAuraPlaybackBridge? = null
    @Volatile private var arlProviderFn: () -> String = { "" }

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

    private val _receiverReady = MutableStateFlow(false)
    override val receiverReady: StateFlow<Boolean> = _receiverReady.asStateFlow()

    private val _pairingCode = MutableStateFlow<String?>(null)
    override val pairingCode: StateFlow<String?> = _pairingCode.asStateFlow()

    private val _localEndpoint = MutableStateFlow<String?>(null)
    override val localEndpoint: StateFlow<String?> = _localEndpoint.asStateFlow()

    private val seenDiscovered = ConcurrentHashMap<String, AuraPlayDevice>()

    override fun attachLocalPlaybackBridge(
        bridge: LocalAuraPlaybackBridge,
        arlSupplier: () -> String,
    ) {
        localBridge = bridge
        arlProviderFn = arlSupplier
        if (started && AuraCortex.isStarted) {
            scope.launch(Dispatchers.IO) { registerReceiverCommands() }
        }
    }

    override fun notifyLocalPlaybackChanged() {
        val bridge = localBridge ?: return
        receiverEvents?.changed(bridge.snapshot())
    }

    override fun start() {
        if (started) return
        started = true
        scope.launch(Dispatchers.IO) {
            runCatching {
                val deviceType = if (isTvDevice) AuraConnect.DeviceType.TV else AuraConnect.DeviceType.DESKTOP
                if (!AuraCortex.isStarted) {
                    AuraCortex.start(
                        AuraCortex.Config(
                            storage = FileSecureStorage(File(DesktopStorage.dataDir, "aura-cortex")),
                            deviceName = DesktopStorage.deviceName,
                            deviceType = deviceType,
                            policy = AuraGuard.GuardPolicy(pairingCodeLifetime = 10.minutes),
                            callbackExecutor = Executor { block -> scope.launch { block() } },
                        )
                    )
                }
                AuraCortex.connect.onConfirmSas = { code, decide ->
                    sasDecision = decide
                    val targetName = _discoveredDevices.value.firstOrNull()?.name ?: "AuraBox TV"
                    _pendingSas.value = PendingSasPrompt(targetName, code, isIncoming = false)
                    _phase.value = AuraPlayPhase.CONFIRM_SAS
                    _statusMessage.value = "Viser enheten kontrolltallet $code?"
                }
                AuraCortex.connect.onShowSas = { code ->
                    val current = _pendingSas.value
                    if (current == null) {
                        _statusMessage.value = "Kontrolltall for innkommende paring: $code"
                    }
                }
                AuraCortex.connect.onApprovePairing = { req, decide ->
                    val allowThisRequest = req.codeless || _pairingCode.value != null
                    if (!allowThisRequest || _pendingSas.value != null) {
                        decide(Approval.Deny)
                    } else {
                        incomingDecision = decide
                        _pendingSas.value = PendingSasPrompt(req.name.ifBlank { "AuraAmp Mobil" }, req.sas, isIncoming = true)
                        _statusMessage.value = "${req.name} ønsker å pare (kontrolltall ${req.sas})"
                        // Auto-clear after 60s (matches AuraConnect APPROVAL_TIMEOUT_MS) so future pairings never get stuck
                        incomingTimeoutJob?.cancel()
                        incomingTimeoutJob = scope.launch {
                            delay(60_000L)
                            if (incomingDecision === decide) {
                                incomingDecision = null
                                _pendingSas.value = null
                                runCatching { decide(Approval.Deny) }
                                _statusMessage.value = "Paringsforespørsel fra ${req.name} utløp."
                            }
                        }
                    }
                }
                AuraCortex.connect.onDevicePaired = { paired ->
                    _pairingCode.value = null
                    _pendingSas.value = null
                    incomingDecision = null
                    incomingTimeoutJob?.cancel()
                    runCatching {
                        AuraCortex.connect.setPermissions(paired.deviceId, Permission.DEFAULT_SYNC_PEER)
                    }
                    refreshPaired()
                    syncBundleNode?.handshakeAndPull(paired.deviceId)
                    _statusMessage.value = "Paret med ${paired.name} — synkroniserer profil & klar for AuraPlay!"
                }
                AuraCortex.connect.onDeviceConnected = { connected ->
                    syncBundleNode?.handshakeAndPull(connected.deviceId)
                }
                AuraCortex.connect.onDeviceUnpaired = {
                    refreshPaired()
                }
                AuraCortex.connect.arlProvider = { arlProviderFn().takeIf { it.isNotBlank() } }

                // Controller side: receive play.state pushes from connected TV
                controller = AuraPlayController(AuraCortex.connect) { deviceId, data ->
                    if (deviceId == connectedDeviceId) {
                        applyRemoteState(deviceId, data)
                    }
                }.also { it.register() }

                // Local file serving for AuraPlay v2 casting (`media.open`)
                AuraCortex.connect.registerSimpleCommand(AuraConnectContract.MEDIA_OPEN, null) { ctx ->
                    val ref = (ctx.args["sourceRef"] as? String)?.trim().orEmpty()
                    val file = sharedLocalFiles[ref]
                        ?: throw AuraConnectCommandException(CallError.BAD_REQUEST, "Ukjent lokal lydfil")
                    val receiverIp = hostOf(ctx.device.ipAddress)
                    val url = mediaServer.offer(file, receiverIp)
                        ?: throw AuraConnectCommandException(CallError.FAILED, "Kunne ikke åpne lokal strøm")
                    mapOf("url" to url)
                }

                // Receiver side: allow AuraAmp Phone / AuraBox to control AuraAmp Desktop & TV
                registerReceiverCommands()

                AuraCortex.connect.pairedDevices()
                    .filter { Permission.USER_SYNC !in it.permissions }
                    .forEach { AuraCortex.connect.setPermissions(it.deviceId, Permission.DEFAULT_SYNC_PEER) }

                // Start receiver listener + discover actual LAN IP:port (restarts network once if Wi-Fi wasn't ready)
                AuraCortex.connect.startAdvertisingForPairedDevices()
                val probeSession = runCatching { AuraCortex.connect.startAdvertisingAsReceiver(deviceType) }.getOrNull()
                var ep = extractEndpointFromQr(probeSession?.qrData)
                if (ep == null) {
                    runCatching { AuraCortex.restartNetwork() }
                    val retrySession = runCatching { AuraCortex.connect.startAdvertisingAsReceiver(deviceType) }.getOrNull()
                    ep = extractEndpointFromQr(retrySession?.qrData)
                    if (retrySession != null) _pairingCode.value = retrySession.code
                } else if (probeSession != null) {
                    _pairingCode.value = probeSession.code
                }
                _localEndpoint.value = ep
                if (ep != null) {
                    _statusMessage.value = "AuraSync / AuraPlay klar på $ep"
                }

                AuraCortex.connect.reconnectAll()
                refreshPaired()
                syncBundlesWithAllPeers()
                scan()
            }.onFailure { err ->
                started = false
                _statusMessage.value = "AuraConnect startet ikke: ${err.message}"
            }
        }
    }

    override fun openPairingWindow() {
        scope.launch(Dispatchers.IO) {
            if (!started || !AuraCortex.isStarted) {
                start()
                delay(600L)
            }
            if (!AuraCortex.isStarted) return@launch
            runCatching {
                val deviceType = if (isTvDevice) AuraConnect.DeviceType.TV else AuraConnect.DeviceType.DESKTOP
                var session = AuraCortex.connect.startAdvertisingAsReceiver(deviceType)
                var ep = extractEndpointFromQr(session.qrData)
                if (ep == null) {
                    runCatching { AuraCortex.restartNetwork() }
                    session = AuraCortex.connect.startAdvertisingAsReceiver(deviceType)
                    ep = extractEndpointFromQr(session.qrData)
                }
                _pairingCode.value = session.code
                _localEndpoint.value = ep
                _statusMessage.value = if (ep != null) {
                    "Paringskode ${session.code} aktiv på $ep"
                } else {
                    "Paringskode ${session.code} aktiv (venter på lokalnett)"
                }
            }.onFailure { err ->
                _statusMessage.value = "Kunne ikke åpne paringskode: ${err.message}"
            }
        }
    }

    override fun closePairingWindow() {
        _pairingCode.value = null
        scope.launch(Dispatchers.IO) {
            runCatching {
                if (AuraCortex.isStarted) AuraCortex.connect.closePairing()
            }
        }
    }

    private fun extractEndpointFromQr(qrData: String?): String? {
        if (qrData.isNullOrBlank()) return null
        return runCatching {
            val query = URI(qrData).rawQuery.orEmpty()
            val params = query.split('&').mapNotNull { kv ->
                val idx = kv.indexOf('=')
                if (idx <= 0) null else kv.substring(0, idx) to URLDecoder.decode(kv.substring(idx + 1), "UTF-8")
            }.toMap()
            val host = params["host"]?.trim().orEmpty()
            val port = params["port"]?.trim().orEmpty()
            if (host.isNotBlank() && port.isNotBlank()) "$host:$port" else null
        }.getOrNull()
    }

    private fun registerReceiverCommands() {
        if (!AuraCortex.isStarted || localBridge == null) return
        val playbackHandler = AuraPlaybackCommandHandler {
            localBridge?.let { LocalPlaybackTargetAdapter(it) { notifyLocalPlaybackChanged() } }
        }
        AuraPlaybackCommandHandler.PLAYBACK_OPERATIONS.forEach { op ->
            AuraCortex.connect.registerSimpleCommand(op, AuraConnectContract.permissionFor(op)) { ctx ->
                playbackHandler.execute(ctx)
            }
        }
        // Receive playlists pushed from AuraAmp Phone / AuraBox
        val playlistHandler = AuraPlaylistPushHandler {
            val bridge = localBridge ?: return@AuraPlaylistPushHandler null
            object : AuraPlaylistSink {
                override fun canReceive(): Boolean = true
                override fun importOne(playlist: AuraPlaylistReference) {
                    val tracks = playlist.tracks.mapIndexed { idx, ref ->
                        fromWireTrack(ref, idx + 1)
                    }
                    bridge.onReceivedPlaylists(
                        listOf(
                            UserPlaylist(
                                id = playlist.id.ifBlank { "auraplay_${System.currentTimeMillis()}" },
                                name = playlist.title.ifBlank { "Importert via AuraPlay" },
                                description = playlist.description.ifBlank { "Sendt via AuraPlay" },
                                tracks = tracks,
                            )
                        )
                    )
                }
            }
        }
        AuraCortex.connect.registerSimpleCommand(
            AuraConnectContract.PLAYLIST_PUSH,
            AuraConnectContract.permissionFor(AuraConnectContract.PLAYLIST_PUSH),
        ) { ctx ->
            playlistHandler.execute(ctx)
        }
        // Receive Deezer ARL offered from AuraAmp Phone during pairing or settings
        AuraCortex.connect.registerSimpleCommand(AuraConnectContract.CREDENTIAL_OFFER, null) { ctx ->
            val kind = (ctx.args["kind"] as? String).orEmpty()
            val token = ((ctx.args["token"] as? String) ?: (ctx.args["value"] as? String)).orEmpty().trim()
            if (kind == AuraConnectContract.DEEZER_ARL_KIND && token.length >= 32) {
                localBridge?.onReceivedDeezerArl(token)
                _statusMessage.value = "Mottok Deezer ARL fra ${ctx.device.name}!"
                mapOf("accepted" to true)
            } else {
                throw AuraConnectCommandException(CallError.BAD_REQUEST, "Ugyldig nøkkel")
            }
        }
        if (receiverEvents == null) {
            receiverEvents = AuraPlayEvents(AuraCortex.connect, snapshot = { localBridge?.snapshot() })
                .also { it.register() }
        }
        if (syncBundleNode == null) {
            syncBundleNode = AuraSyncBundleNode(
                connect = AuraCortex.connect,
                localHello = {
                    val activeProf = canonicalSyncProfileId(localBridge?.activeProfileId().orEmpty())
                    val updatedAt = localBridge?.exportProfileBundle(activeProf)?.updatedAt ?: 0L
                    AuraNodeHello(
                        protocolVersion = AuraConnectContract.AURASYNC_PROTOCOL_VERSION,
                        deviceId = AuraCortex.connect.identity.deviceId,
                        name = DesktopStorage.deviceName,
                        role = "client",
                        deviceType = if (isTvDevice) "TV" else "DESKTOP",
                        activeProfileId = activeProf,
                        capabilities = AuraCapabilities.FULL_CLIENT,
                        bundleUpdatedAt = updatedAt,
                    )
                },
                localBundle = { requestedProfile -> localBridge?.exportProfileBundle(requestedProfile) },
                onRemoteBundle = { bundle, fromDevice ->
                    val applied = localBridge?.applyRemoteProfileBundle(bundle) == true
                    if (applied) {
                        _statusMessage.value = "AuraSync mottok profil «${bundle.name}» fra ${fromDevice.name}"
                    }
                    applied
                },
            ).also { it.register() }
        }
        _receiverReady.value = true
    }

    override fun pushProfileBundleToPeers(bundle: AuraProfileBundle) {
        scope.launch(Dispatchers.IO) {
            if (!AuraCortex.isStarted) return@launch
            syncBundleNode?.pushBundleToAllPeers(bundle)
        }
    }

    override fun syncBundlesWithAllPeers() {
        scope.launch(Dispatchers.IO) {
            if (!AuraCortex.isStarted) return@launch
            val node = syncBundleNode ?: return@launch
            AuraCortex.connect.pairedDevices().forEach { peer ->
                node.handshakeAndPull(peer.deviceId)
            }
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
                    _statusMessage.value = "Ingen AuraBox TV funnet ennå — bruk søk eller oppgi IP manuelt."
                }
            }
        }
    }

    override fun pairManualAddress(hostPort: String, code: String, onConnected: () -> Unit) {
        val clean = hostPort.trim()
            .removePrefix("http://")
            .removePrefix("https://")
            .substringBefore('/')
        if (clean.isBlank()) {
            _phase.value = AuraPlayPhase.FAILED
            _statusMessage.value = "Oppgi IP-adressen til TV-en (f.eks. 192.168.10.239:47131)."
            return
        }
        val host = hostOf(clean)
        val port = portOf(clean) ?: AuraCortex.DEFAULT_PORT
        pairDevice(
            AuraPlayDevice(
                deviceId = "manual-$host",
                name = "TV ($host)",
                host = host,
                port = port,
                type = "TV",
            ),
            code = code,
            onConnected = onConnected,
        )
    }

    override fun pairDevice(device: AuraPlayDevice, code: String, onConnected: () -> Unit) {
        scope.launch(Dispatchers.IO) {
            if (!started || !AuraCortex.isStarted) {
                start()
                delay(700L)
            }
            if (!AuraCortex.isStarted) {
                _phase.value = AuraPlayPhase.FAILED
                _statusMessage.value = "AuraConnect er ikke klar på lokalnettet."
                return@launch
            }
            val pin = code.filter { it.isDigit() }
            if (pin.isNotEmpty() && pin.length != 6) {
                _phase.value = AuraPlayPhase.FAILED
                _statusMessage.value = "Paringskoden fra TV-en har 6 sifre."
                return@launch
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
                        onConnected()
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
    }

    override fun confirmSas(matches: Boolean) {
        val pending = _pendingSas.value ?: return
        _pendingSas.value = null
        incomingTimeoutJob?.cancel()
        incomingTimeoutJob = null
        if (pending.isIncoming) {
            val decide = incomingDecision ?: return
            incomingDecision = null
            decide(if (matches) Approval.Approve("main", Permission.DEFAULT_SYNC_PEER) else Approval.Deny)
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

    override fun connectPaired(deviceId: String, onConnected: () -> Unit) {
        val dev = _pairedDevices.value.firstOrNull { it.deviceId == deviceId } ?: return
        if (connectedDeviceId == deviceId) {
            onConnected()
            return
        }
        _phase.value = AuraPlayPhase.CONNECTING
        _statusMessage.value = "Kobler til ${dev.name} via AuraPlay v2…"
        AuraCortex.connect.connect(deviceId) { ok ->
            activateDevice(dev.deviceId, dev.name, dev.host, dev.port, dev.type)
            if (!ok) {
                _statusMessage.value = "Kobler til ${dev.name} (prøver på nytt)…"
            }
            onConnected()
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
        mediaServer.revokeAll()
        sharedLocalFiles.clear()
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

        // Register local MP3/FLAC files so the TV can fetch them securely via `media.open`
        sharedLocalFiles.clear()
        val wire = ordered.map { track ->
            val ref = toWireTrack(track)
            if (track.origin == "local" && track.localPath.isNotBlank()) {
                val f = File(track.localPath)
                if (f.isFile) sharedLocalFiles[ref.sourceRef ?: track.id] = f
            }
            ref.toWire()
        }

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
                _statusMessage.value = "Sender «${ordered.first().title}» til ${_connectedDevice.value?.name ?: "TV"}"
            } else {
                _statusMessage.value = res.message ?: "Mottakeren godtok ikke køen."
            }
        }
    }

    override fun sendPlaylists(playlists: List<UserPlaylist>, likedTracks: List<TrackItem>) {
        val id = connectedDeviceId ?: run {
            _statusMessage.value = "Koble til en AuraBox TV først for å sende spillelister."
            return
        }
        val payload = buildList {
            if (likedTracks.isNotEmpty()) {
                add(
                    AuraPlaylistReference(
                        id = "aura_liked",
                        title = "Likte sanger",
                        description = "Synkronisert fra AuraAmp Desktop",
                        tracks = likedTracks.take(500).map(::toWireTrack),
                    ).toWire()
                )
            }
            playlists.take(20).forEach { pl ->
                add(
                    AuraPlaylistReference(
                        id = pl.id,
                        title = pl.name,
                        description = pl.description,
                        tracks = pl.tracks.take(500).map(::toWireTrack),
                    ).toWire()
                )
            }
        }
        if (payload.isEmpty()) {
            _statusMessage.value = "Ingen spillelister å sende."
            return
        }
        AuraCortex.connect.call(
            id,
            AuraConnectContract.PLAYLIST_PUSH,
            mapOf("playlists" to payload),
        ) { res ->
            _statusMessage.value = if (res.ok) {
                "Sendte ${payload.size} spillelister til ${_connectedDevice.value?.name ?: "TV"}."
            } else {
                res.message ?: "Kunne ikke sende spillelister til TV."
            }
        }
    }

    override fun sendDeezerArl(arl: String) {
        val id = connectedDeviceId ?: run {
            _statusMessage.value = "Koble til en AuraBox TV først."
            return
        }
        val clean = arl.trim()
        if (clean.length < 32) {
            _statusMessage.value = "Ingen gyldig Deezer ARL lagret i Eclipse ennå."
            return
        }
        AuraCortex.connect.call(
            id,
            AuraConnectContract.CREDENTIAL_OFFER,
            mapOf(
                "kind" to AuraConnectContract.DEEZER_ARL_KIND,
                "token" to clean,
            ),
        ) { res ->
            _statusMessage.value = if (res.ok) {
                "Deezer ARL overført kryptert til ${_connectedDevice.value?.name ?: "TV"}."
            } else {
                res.message ?: "TV-en må først åpne mottak av Deezer-nøkkel i AuraBox-innstillinger."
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
            "deezer" -> AuraPlaySource.DEEZER to t.sourceRef.ifBlank { t.id.removePrefix("deezer:") }
            "plex" -> AuraPlaySource.PLEX to t.sourceRef.ifBlank { t.id }
            "jellyfin" -> AuraPlaySource.JELLYFIN to t.sourceRef.ifBlank { t.id }
            "emby" -> AuraPlaySource.EMBY to t.sourceRef.ifBlank { t.id }
            "local" -> AuraPlaySource.LOCAL to t.id.replace(Regex("[^a-zA-Z0-9._:-]"), "_")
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
        mediaServer.stop()
        receiverEvents?.unregister()
        receiverEvents = null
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

    private fun fromWireTrack(ref: AuraTrackReference, number: Int): TrackItem = TrackItem(
        id = ref.id.ifBlank { "auraplay_${number}_${System.currentTimeMillis()}" },
        number = number,
        title = ref.title.ifBlank { "Ukjent spor" },
        artist = ref.artist.ifBlank { "Ukjent artist" },
        album = ref.album.orEmpty(),
        durationSec = (ref.durationMs / 1000L).toInt().coerceAtLeast(180),
        qualityLabel = "AuraPlay • Innkommende",
        artwork = paletteForKey("${ref.artist}|${ref.album.orEmpty()}"),
        coverUrl = ref.cover.orEmpty(),
        origin = ref.source ?: "catalog",
        sourceRef = ref.sourceRef.orEmpty(),
    )

    private inner class LocalPlaybackTargetAdapter(
        private val bridge: LocalAuraPlaybackBridge,
        private val onChanged: () -> Unit,
    ) : AuraPlaybackTarget {
        override fun resume() { bridge.resume(); onChanged() }
        override fun pause() { bridge.pause(); onChanged() }
        override fun next() { bridge.next(); onChanged() }
        override fun previous() { bridge.previous(); onChanged() }
        override fun seek(positionMs: Long) { bridge.seek(positionMs); onChanged() }
        override fun setShuffle(on: Boolean?) { bridge.setShuffle(on); onChanged() }
        override fun setRepeat(on: Boolean?) {
            bridge.setRepeatMode(if (on == true) RepeatMode.ALL else RepeatMode.OFF)
            onChanged()
        }
        override fun setRepeatMode(mode: String) {
            bridge.setRepeatMode(
                when (mode) {
                    AuraRepeatMode.ONE -> RepeatMode.ONE
                    AuraRepeatMode.ALL -> RepeatMode.ALL
                    else -> RepeatMode.OFF
                }
            )
            onChanged()
        }
        override fun add(track: AuraTrackReference, position: String) {
            bridge.addToQueue(fromWireTrack(track, 1), playNext = position.equals("next", ignoreCase = true))
            onChanged()
        }
        override fun removeFromQueue(index: Int) { bridge.removeFromQueue(index); onChanged() }
        override fun moveInQueue(from: Int, to: Int) { bridge.moveInQueue(from, to); onChanged() }
        override fun clearQueue() { bridge.clearQueue(); onChanged() }
        override fun handoff(track: AuraTrackReference, upcoming: List<AuraTrackReference>, positionMs: Long) {
            val all = (listOf(track) + upcoming).mapIndexed { i, ref -> fromWireTrack(ref, i + 1) }
            bridge.handoffFromRemote(all, positionMs)
            onChanged()
        }
        override fun snapshot(): Map<String, Any?> = bridge.snapshot()
    }
}
