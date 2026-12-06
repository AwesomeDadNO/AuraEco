package no.aura.connect.transport

import io.ktor.client.HttpClient
import io.ktor.client.engine.darwin.Darwin
import io.ktor.client.plugins.websocket.WebSockets
import kotlinx.coroutines.CoroutineScope
import no.aura.connect.model.NodeEndpoint
import no.aura.connect.model.PairedPeer

/** iOS Ktor Darwin WebSocket + HTTP pairing transport. */
class KtorIosNodeTransport : NodeTransport {
    private val httpClient = HttpClient(Darwin) {
        install(WebSockets) {
            pingIntervalMillis = 20_000
        }
    }

    override suspend fun startServer(
        port: Int,
        localDeviceId: String,
        pairingEngine: PairingEngine,
        resolvePeerKey: (peerId: String) -> String?,
        onChannelAccepted: suspend (EncryptedChannel) -> Unit,
        onPairingRequested: (PairingPromptRequest, String?) -> PairingPromptResponse,
    ) {
        // iOS client nodes connect outbound to AuraCore or paired LAN/Tailscale peers.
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
        runCatching { httpClient.close() }
    }
}

actual fun createPlatformNodeTransport(): NodeTransport = KtorIosNodeTransport()
