package no.aura.connect.transport

import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO as ClientCIO
import io.ktor.client.plugins.websocket.WebSockets as ClientWebSockets
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.install
import io.ktor.server.cio.CIO as ServerCIO
import io.ktor.server.cio.CIOApplicationEngine
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.receiveText
import io.ktor.server.response.respondText
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import io.ktor.server.websocket.WebSockets as ServerWebSockets
import io.ktor.server.websocket.pingPeriod
import io.ktor.server.websocket.timeout
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.WebSocketSession
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.serialization.encodeToString
import no.aura.connect.model.AuraJson
import no.aura.connect.model.Envelope
import no.aura.connect.model.NodeEndpoint
import no.aura.connect.model.PairedPeer
import kotlin.time.Duration.Companion.seconds

private class KtorServerEncryptedChannel(
    private val localDeviceId: String,
    override val peerId: String,
    private val sharedKeyBase64: String,
    override val endpoint: NodeEndpoint?,
    private val session: WebSocketSession,
) : EncryptedChannel {
    private val _incoming = Channel<Envelope>(capacity = Channel.UNLIMITED)
    override val incoming: Flow<Envelope> = _incoming.receiveAsFlow()

    @Volatile
    private var open = true
    override val isOpen: Boolean get() = open

    internal suspend fun emitIncoming(envelope: Envelope) {
        _incoming.send(envelope)
    }

    internal fun markClosed() {
        open = false
    }

    override suspend fun send(envelope: Envelope): Boolean {
        if (!open) return false
        return runCatching {
            val frame = EnvelopeCipher.encrypt(envelope, sharedKeyBase64, localDeviceId)
            session.send(Frame.Text(AuraJson.encodeToString(frame)))
            true
        }.getOrDefault(false)
    }

    override suspend fun close() {
        open = false
        runCatching {
            session.close(CloseReason(CloseReason.Codes.NORMAL, "Closed by AuraConnect"))
        }
    }
}

/**
 * Production Ktor CIO transport for JVM & Android:
 *  - Hosts `/auraconnect/pair/init` and `/auraconnect/pair/confirm` for 6-digit PIN + P-256 ECDH pairing
 *  - Hosts `/auraconnect/ws` for persistent AES-256-GCM encrypted WebSocket channels
 *  - Connects outbound with auto-reconnect and heartbeat via [KtorWebSocketClientChannel]
 */
class KtorJvmNodeTransport : NodeTransport {
    private val httpClient = HttpClient(ClientCIO) {
        install(ClientWebSockets) {
            pingIntervalMillis = 20_000
        }
    }

    private var server: EmbeddedServer<CIOApplicationEngine, CIOApplicationEngine.Configuration>? = null

    @Volatile
    var boundPort: Int = 0
        private set

    override val actualPort: Int get() = boundPort

    private fun pickAvailablePort(preferredPort: Int): Int {
        val candidates = if (preferredPort > 0) {
            (preferredPort..(preferredPort + 32)).toList() + 0
        } else {
            listOf(0)
        }
        for (candidate in candidates) {
            val picked = runCatching {
                java.net.ServerSocket().use { sock ->
                    sock.reuseAddress = true
                    sock.bind(java.net.InetSocketAddress(candidate))
                    sock.localPort
                }
            }.getOrNull()
            if (picked != null && picked > 0) return picked
        }
        return preferredPort
    }

    override suspend fun startServer(
        port: Int,
        localDeviceId: String,
        pairingEngine: PairingEngine,
        resolvePeerKey: (peerId: String) -> String?,
        onChannelAccepted: suspend (EncryptedChannel) -> Unit,
        onPairingRequested: (PairingPromptRequest, String?) -> PairingPromptResponse,
    ) {
        if (server != null) return
        val chosenPort = pickAvailablePort(port)
        boundPort = chosenPort
        val embedded = embeddedServer(ServerCIO, host = "0.0.0.0", port = chosenPort) {
            install(ServerWebSockets) {
                pingPeriod = 20.seconds
                timeout = 45.seconds
                maxFrameSize = 4L * 1024L * 1024L
            }
            routing {
                post("/auraconnect/pair/request") {
                    val body = call.receiveText()
                    val req = runCatching { AuraJson.decodeFromString<PairingPromptRequest>(body) }.getOrNull()
                    if (req == null) {
                        call.respondText(
                            text = """{"ok":false,"error":"invalid pairing prompt payload"}""",
                            contentType = ContentType.Application.Json,
                            status = HttpStatusCode.BadRequest,
                        )
                        return@post
                    }
                    val remoteHost = call.request.local.remoteAddress.takeIf { it.isNotBlank() }
                    val resp = onPairingRequested(req, remoteHost)
                    val status = if (resp.ok) HttpStatusCode.OK else HttpStatusCode.Conflict
                    call.respondText(
                        text = AuraJson.encodeToString(resp),
                        contentType = ContentType.Application.Json,
                        status = status,
                    )
                }

                post("/auraconnect/pair/init") {
                    val body = call.receiveText()
                    val req = runCatching { AuraJson.decodeFromString<PairingInitRequest>(body) }.getOrNull()
                    if (req == null) {
                        call.respondText(
                            text = """{"error":"invalid pairing init payload"}""",
                            contentType = ContentType.Application.Json,
                            status = HttpStatusCode.BadRequest,
                        )
                        return@post
                    }
                    val remoteHost = call.request.local.remoteAddress.takeIf { it.isNotBlank() }
                    val clientEp = remoteHost?.let { h ->
                        NodeEndpoint(
                            host = h.removePrefix("::ffff:").substringBefore('%'),
                            port = NodeEndpoint.DEFAULT_PORT,
                            isTailscale = DiscoveryProvider.isTailscaleHost(h),
                        )
                    }
                    pairingEngine.handleInit(req, clientEndpoint = clientEp).fold(
                        onSuccess = { challenge ->
                            call.respondText(
                                text = AuraJson.encodeToString(challenge),
                                contentType = ContentType.Application.Json,
                                status = HttpStatusCode.OK,
                            )
                        },
                        onFailure = { err ->
                            call.respondText(
                                text = """{"error":${AuraJson.encodeToString(err.message ?: "pairing unavailable")}}""",
                                contentType = ContentType.Application.Json,
                                status = HttpStatusCode.Conflict,
                            )
                        },
                    )
                }

                post("/auraconnect/pair/confirm") {
                    val body = call.receiveText()
                    val req = runCatching { AuraJson.decodeFromString<PairingConfirmRequest>(body) }.getOrNull()
                    if (req == null) {
                        call.respondText(
                            text = """{"accepted":false,"error":"invalid confirm payload"}""",
                            contentType = ContentType.Application.Json,
                            status = HttpStatusCode.BadRequest,
                        )
                        return@post
                    }
                    val resp = pairingEngine.handleConfirm(req)
                    val status = if (resp.accepted) HttpStatusCode.OK else HttpStatusCode.Unauthorized
                    call.respondText(
                        text = AuraJson.encodeToString(resp),
                        contentType = ContentType.Application.Json,
                        status = status,
                    )
                }

                webSocket("/auraconnect/ws") {
                    val peerId = call.request.queryParameters["deviceId"]?.trim().orEmpty()
                    val sharedKey = peerId.takeIf { it.isNotEmpty() }?.let(resolvePeerKey)
                    if (sharedKey == null) {
                        close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "Unpaired peer"))
                        return@webSocket
                    }
                    val channel = KtorServerEncryptedChannel(
                        localDeviceId = localDeviceId,
                        peerId = peerId,
                        sharedKeyBase64 = sharedKey,
                        endpoint = null,
                        session = this,
                    )
                    onChannelAccepted(channel)
                    try {
                        for (frame in incoming) {
                            if (frame is Frame.Text) {
                                val wire = runCatching {
                                    AuraJson.decodeFromString<EncryptedFrame>(frame.readText())
                                }.getOrNull() ?: continue
                                val envelope = runCatching {
                                    EnvelopeCipher.decrypt(wire, sharedKey)
                                }.getOrNull() ?: continue
                                channel.emitIncoming(envelope)
                            }
                        }
                    } finally {
                        channel.markClosed()
                    }
                }
            }
        }
        embedded.start(wait = false)
        server = embedded
    }

    override suspend fun pairPrompt(
        endpoint: NodeEndpoint,
        request: PairingPromptRequest,
    ): Result<PairingPromptResponse> = ktorPairPrompt(httpClient, endpoint, request)

    override suspend fun pairInit(
        endpoint: NodeEndpoint,
        request: PairingInitRequest,
    ): Result<PairingChallengeResponse> = ktorPairInit(httpClient, endpoint, request)

    override suspend fun pairConfirm(
        endpoint: NodeEndpoint,
        request: PairingConfirmRequest,
    ): Result<PairingCompleteResponse> = ktorPairConfirm(httpClient, endpoint, request)

    override suspend fun connectToPeer(
        localDeviceId: String,
        peer: PairedPeer,
        endpoint: NodeEndpoint,
        scope: CoroutineScope,
        onDisconnected: suspend (peerId: String) -> Unit,
    ): Result<EncryptedChannel> {
        val channel = KtorWebSocketClientChannel(
            localDeviceId = localDeviceId,
            peerId = peer.device.id,
            sharedKeyBase64 = peer.sharedKeyBase64,
            endpoint = endpoint,
            httpClient = httpClient,
            scope = scope,
            onDisconnected = onDisconnected,
        )
        return channel.connectInitial().map { channel }
    }

    override suspend fun stop() {
        runCatching { server?.stop(250, 1_000) }
        server = null
        runCatching { httpClient.close() }
    }
}

actual fun createPlatformNodeTransport(): NodeTransport = KtorJvmNodeTransport()
