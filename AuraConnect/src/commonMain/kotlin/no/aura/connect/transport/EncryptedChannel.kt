package no.aura.connect.transport

import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.WebSocketSession
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import no.aura.connect.model.AuraJson
import no.aura.connect.model.Envelope
import no.aura.connect.model.NodeEndpoint
import no.aura.connect.model.PairedPeer
import kotlin.io.encoding.Base64

/**
 * Encrypted wire frame transmitted over the single persistent AuraConnect WebSocket channel.
 * Every [Envelope] is serialized to UTF-8 JSON and encrypted with AES-256-GCM using the
 * permanent peer shared key derived during P-256 ECDH PIN pairing.
 */
@Serializable
data class EncryptedFrame(
    val version: Int = 1,
    val senderId: String,
    val ciphertextBase64: String,
)

/**
 * AES-256-GCM envelope codec binding `version|senderId` as Additional Authenticated Data (AAD).
 */
object EnvelopeCipher {
    suspend fun encrypt(envelope: Envelope, sharedKeyBase64: String, frameSenderId: String = envelope.senderId): EncryptedFrame {
        val key = Base64.decode(sharedKeyBase64)
        val plain = AuraJson.encodeToString(envelope).encodeToByteArray()
        val aad = "auraconnect-v1|$frameSenderId".encodeToByteArray()
        val sealed = AuraCrypto.aesGcmEncrypt(keyBytes = key, plaintext = plain, associatedData = aad)
        return EncryptedFrame(
            version = 1,
            senderId = frameSenderId,
            ciphertextBase64 = Base64.encode(sealed),
        )
    }

    suspend fun decrypt(frame: EncryptedFrame, sharedKeyBase64: String): Envelope {
        val key = Base64.decode(sharedKeyBase64)
        val aad = "auraconnect-v1|${frame.senderId}".encodeToByteArray()
        val plain = AuraCrypto.aesGcmDecrypt(
            keyBytes = key,
            ciphertextWithIvAndTag = Base64.decode(frame.ciphertextBase64),
            associatedData = aad,
        )
        return AuraJson.decodeFromString<Envelope>(plain.decodeToString())
    }
}

/**
 * Bidirectional encrypted channel carrying [Envelope] messages to and from a single paired peer.
 */
interface EncryptedChannel {
    val peerId: String
    val endpoint: NodeEndpoint?
    val isOpen: Boolean
    val incoming: Flow<Envelope>

    suspend fun send(envelope: Envelope): Boolean
    suspend fun close()
}

/**
 * Transport engine interface powering [no.aura.connect.AuraConnectNode].
 * Two first-class implementations exist:
 *  1. [KtorNodeTransport] — real Ktor WebSocket server + client with auto-reconnect & heartbeat.
 *  2. [InMemoryTransportMesh] — deterministic in-memory mesh running the exact same AES-256-GCM
 *     framing and 2-step P-256 ECDH PIN pairing for `commonTest`.
 */
interface NodeTransport {
    suspend fun startServer(
        port: Int,
        localDeviceId: String,
        pairingEngine: PairingEngine,
        resolvePeerKey: (peerId: String) -> String?,
        onChannelAccepted: suspend (EncryptedChannel) -> Unit,
        onPairingRequested: (PairingPromptRequest, String?) -> PairingPromptResponse = { _, _ ->
            PairingPromptResponse(ok = false, error = "Pairing prompt not configured")
        },
    )

    suspend fun pairPrompt(endpoint: NodeEndpoint, request: PairingPromptRequest): Result<PairingPromptResponse> =
        Result.failure(UnsupportedOperationException("pairPrompt unsupported"))

    suspend fun pairInit(endpoint: NodeEndpoint, request: PairingInitRequest): Result<PairingChallengeResponse>

    suspend fun pairConfirm(endpoint: NodeEndpoint, request: PairingConfirmRequest): Result<PairingCompleteResponse>

    suspend fun connectToPeer(
        localDeviceId: String,
        peer: PairedPeer,
        endpoint: NodeEndpoint,
        scope: CoroutineScope,
        onDisconnected: suspend (peerId: String) -> Unit = {},
    ): Result<EncryptedChannel>

    val actualPort: Int get() = 0

    suspend fun stop()
}

/**
 * Persistent Ktor WebSocket client channel with AES-256-GCM encryption, heartbeat pings,
 * and automatic exponential-backoff reconnect.
 */
class KtorWebSocketClientChannel(
    private val localDeviceId: String,
    override val peerId: String,
    private val sharedKeyBase64: String,
    override val endpoint: NodeEndpoint,
    private val httpClient: HttpClient,
    private val scope: CoroutineScope,
    private val heartbeatIntervalMs: Long = 15_000L,
    private val onDisconnected: suspend (String) -> Unit = {},
) : EncryptedChannel {

    private val _incoming = Channel<Envelope>(capacity = Channel.UNLIMITED)
    override val incoming: Flow<Envelope> = _incoming.receiveAsFlow()

    private var activeSession: WebSocketSession? = null
    private var closedManually = false
    private var loopJob: Job? = null

    override val isOpen: Boolean
        get() = !closedManually && activeSession != null

    suspend fun connectInitial(): Result<Unit> {
        return try {
            val session = openSession()
            activeSession = session
            startReadAndReconnectLoop(session)
            Result.success(Unit)
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    private suspend fun openSession(): WebSocketSession {
        val url = "${endpoint.wsUrl}?deviceId=$localDeviceId"
        return httpClient.webSocketSession(urlString = url)
    }

    private fun startReadAndReconnectLoop(initialSession: WebSocketSession) {
        loopJob = scope.launch {
            var session: WebSocketSession? = initialSession
            var backoffMs = 1_000L

            while (isActive && !closedManually) {
                val current = session
                if (current == null) {
                    delay(backoffMs)
                    backoffMs = (backoffMs * 2).coerceAtMost(30_000L)
                    session = runCatching { openSession() }.getOrNull()
                    if (session != null) {
                        activeSession = session
                        backoffMs = 1_000L
                    }
                    continue
                }

                val heartbeatJob = launch {
                    while (isActive && !closedManually && activeSession === current) {
                        delay(heartbeatIntervalMs)
                        runCatching {
                            val ping = Envelope(
                                senderId = localDeviceId,
                                targetId = peerId,
                                module = Envelope.MODULE_SYSTEM,
                                action = "ping",
                            )
                            val frame = EnvelopeCipher.encrypt(ping, sharedKeyBase64, localDeviceId)
                            current.send(Frame.Text(AuraJson.encodeToString(frame)))
                        }.onFailure { break }
                    }
                }

                try {
                    for (frame in current.incoming) {
                        if (frame is Frame.Text) {
                            val wire = runCatching {
                                AuraJson.decodeFromString<EncryptedFrame>(frame.readText())
                            }.getOrNull() ?: continue
                            val envelope = runCatching {
                                EnvelopeCipher.decrypt(wire, sharedKeyBase64)
                            }.getOrNull() ?: continue
                            _incoming.trySend(envelope)
                        }
                    }
                } catch (_: Throwable) {
                    // Fall through to reconnect
                } finally {
                    heartbeatJob.cancel()
                    if (activeSession === current) {
                        activeSession = null
                    }
                    runCatching { current.close() }
                    session = null
                    if (!closedManually) {
                        onDisconnected(peerId)
                    }
                }
            }
        }
    }

    override suspend fun send(envelope: Envelope): Boolean {
        val session = activeSession ?: return false
        return runCatching {
            val frame = EnvelopeCipher.encrypt(envelope, sharedKeyBase64, localDeviceId)
            session.send(Frame.Text(AuraJson.encodeToString(frame)))
            true
        }.getOrDefault(false)
    }

    override suspend fun close() {
        closedManually = true
        loopJob?.cancel()
        runCatching {
            activeSession?.close(CloseReason(CloseReason.Codes.NORMAL, "Node stopped"))
        }
        activeSession = null
    }
}

/**
 * In-memory encrypted channel pair running genuine AES-256-GCM [EnvelopeCipher] on every frame.
 */
class InMemoryEncryptedChannel(
    private val localDeviceId: String,
    override val peerId: String,
    private val sharedKeyBase64: String,
    override val endpoint: NodeEndpoint? = null,
) : EncryptedChannel {
    private val _incoming = Channel<Envelope>(capacity = Channel.UNLIMITED)
    override val incoming: Flow<Envelope> = _incoming.receiveAsFlow()

    internal var remote: InMemoryEncryptedChannel? = null
    private var open = true
    override val isOpen: Boolean get() = open

    /** Track raw encrypted frames sent across the wire (useful for verifying encryption in tests). */
    var encryptedFrameCount: Int = 0
        private set

    override suspend fun send(envelope: Envelope): Boolean {
        val target = remote
        if (!open || target == null || !target.open) return false
        val encrypted = EnvelopeCipher.encrypt(envelope, sharedKeyBase64, localDeviceId)
        encryptedFrameCount++
        val decrypted = EnvelopeCipher.decrypt(encrypted, target.sharedKeyBase64)
        target._incoming.send(decrypted)
        return true
    }

    override suspend fun close() {
        open = false
        remote?.open = false
    }
}

/**
 * In-memory mesh hub linking multiple [no.aura.connect.AuraConnectNode] instances in tests
 * with full P-256 ECDH PIN pairing and AES-256-GCM encrypted frame verification.
 */
class InMemoryTransportMesh {
    private data class HostedNode(
        val deviceId: String,
        val pairingEngine: PairingEngine,
        val resolvePeerKey: (String) -> String?,
        val onChannelAccepted: suspend (EncryptedChannel) -> Unit,
        val onPairingRequested: (PairingPromptRequest, String?) -> PairingPromptResponse,
    )

    private val hosts = LinkedHashMap<String, HostedNode>()
    val discoveryBus = InMemoryDiscoveryBus()

    fun createTransport(nodeDeviceId: String): NodeTransport = object : NodeTransport {
        override suspend fun startServer(
            port: Int,
            localDeviceId: String,
            pairingEngine: PairingEngine,
            resolvePeerKey: (String) -> String?,
            onChannelAccepted: suspend (EncryptedChannel) -> Unit,
            onPairingRequested: (PairingPromptRequest, String?) -> PairingPromptResponse,
        ) {
            hosts["mem://$localDeviceId"] = HostedNode(
                deviceId = localDeviceId,
                pairingEngine = pairingEngine,
                resolvePeerKey = resolvePeerKey,
                onChannelAccepted = onChannelAccepted,
                onPairingRequested = onPairingRequested,
            )
        }

        override suspend fun pairPrompt(
            endpoint: NodeEndpoint,
            request: PairingPromptRequest,
        ): Result<PairingPromptResponse> {
            val host = hosts[endpoint.host]
                ?: return Result.failure(IllegalStateException("No in-memory node at ${endpoint.host}"))
            return Result.success(host.onPairingRequested(request, "mem://${request.requesterId}"))
        }

        override suspend fun pairInit(
            endpoint: NodeEndpoint,
            request: PairingInitRequest,
        ): Result<PairingChallengeResponse> {
            val host = hosts[endpoint.host]
                ?: return Result.failure(IllegalStateException("No in-memory node at ${endpoint.host}"))
            return host.pairingEngine.handleInit(
                request = request,
                clientEndpoint = NodeEndpoint(host = "mem://${request.clientDevice.id}", port = endpoint.port),
            )
        }

        override suspend fun pairConfirm(
            endpoint: NodeEndpoint,
            request: PairingConfirmRequest,
        ): Result<PairingCompleteResponse> {
            val host = hosts[endpoint.host]
                ?: return Result.failure(IllegalStateException("No in-memory node at ${endpoint.host}"))
            return Result.success(host.pairingEngine.handleConfirm(request))
        }

        override suspend fun connectToPeer(
            localDeviceId: String,
            peer: PairedPeer,
            endpoint: NodeEndpoint,
            scope: CoroutineScope,
            onDisconnected: suspend (String) -> Unit,
        ): Result<EncryptedChannel> {
            val host = hosts[endpoint.host]
                ?: return Result.failure(IllegalStateException("No in-memory node at ${endpoint.host}"))
            val hostSharedKey = host.resolvePeerKey(localDeviceId)
                ?: return Result.failure(AuraSecurityException("Remote host ${host.deviceId} does not trust $localDeviceId"))

            val clientSide = InMemoryEncryptedChannel(
                localDeviceId = localDeviceId,
                peerId = host.deviceId,
                sharedKeyBase64 = peer.sharedKeyBase64,
                endpoint = endpoint,
            )
            val hostSide = InMemoryEncryptedChannel(
                localDeviceId = host.deviceId,
                peerId = localDeviceId,
                sharedKeyBase64 = hostSharedKey,
                endpoint = NodeEndpoint(host = "mem://$localDeviceId", port = endpoint.port),
            )
            clientSide.remote = hostSide
            hostSide.remote = clientSide

            host.onChannelAccepted(hostSide)
            return Result.success(clientSide)
        }

        override suspend fun stop() {
            hosts.remove("mem://$nodeDeviceId")
        }
    }
}

/** Shared Ktor HTTP pairing helper used by platform Ktor transports. */
internal suspend fun ktorPairPrompt(
    client: HttpClient,
    endpoint: NodeEndpoint,
    request: PairingPromptRequest,
): Result<PairingPromptResponse> = runCatching {
    val resp = client.post("${endpoint.pairUrl}/request") {
        contentType(ContentType.Application.Json)
        setBody(AuraJson.encodeToString(request))
    }
    if (!resp.status.isSuccess()) {
        error("Pairing request failed (${resp.status.value}): ${resp.bodyAsText()}")
    }
    AuraJson.decodeFromString<PairingPromptResponse>(resp.bodyAsText())
}

internal suspend fun ktorPairInit(
    client: HttpClient,
    endpoint: NodeEndpoint,
    request: PairingInitRequest,
): Result<PairingChallengeResponse> = runCatching {
    val resp = client.post("${endpoint.pairUrl}/init") {
        contentType(ContentType.Application.Json)
        setBody(AuraJson.encodeToString(request))
    }
    if (!resp.status.isSuccess()) {
        error("Pairing init failed (${resp.status.value}): ${resp.bodyAsText()}")
    }
    AuraJson.decodeFromString<PairingChallengeResponse>(resp.bodyAsText())
}

internal suspend fun ktorPairConfirm(
    client: HttpClient,
    endpoint: NodeEndpoint,
    request: PairingConfirmRequest,
): Result<PairingCompleteResponse> = runCatching {
    val resp = client.post("${endpoint.pairUrl}/confirm") {
        contentType(ContentType.Application.Json)
        setBody(AuraJson.encodeToString(request))
    }
    if (!resp.status.isSuccess()) {
        error("Pairing confirm failed (${resp.status.value}): ${resp.bodyAsText()}")
    }
    AuraJson.decodeFromString<PairingCompleteResponse>(resp.bodyAsText())
}

/** Creates the platform's Ktor WebSocket + HTTP transport engine. */
expect fun createPlatformNodeTransport(): NodeTransport
