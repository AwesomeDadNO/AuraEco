package no.aura.connect.transport

import kotlinx.serialization.Serializable
import no.aura.connect.model.DeviceInfo
import no.aura.connect.model.NodeEndpoint
import no.aura.connect.model.PairedPeer
import no.aura.connect.util.currentTimeMillis
import kotlin.io.encoding.Base64

/** Multiplatform security/authentication failure raised by AuraConnect pairing or channel verification. */
class AuraSecurityException(message: String) : Exception(message)

/** Active one-time 6-digit PIN pairing window hosted on a node. */
data class PairingSession(
    val sessionId: String,
    val pin: String,
    val expiresAtMs: Long,
)

@Serializable
data class PairingInitRequest(
    val clientDevice: DeviceInfo,
    val clientPublicKeyBase64: String,
    val clientNonceBase64: String,
)

@Serializable
data class PairingChallengeResponse(
    val pairingToken: String,
    val hostDevice: DeviceInfo,
    val hostPublicKeyBase64: String,
    val hostNonceBase64: String,
    val hostProofBase64: String,
)

@Serializable
data class PairingConfirmRequest(
    val pairingToken: String,
    val clientDeviceId: String,
    val clientProofBase64: String,
)

@Serializable
data class PairingCompleteResponse(
    val accepted: Boolean,
    val hostDevice: DeviceInfo? = null,
    val error: String? = null,
)

@Serializable
data class PairingPromptRequest(
    val requesterId: String,
    val requesterName: String,
    val platform: String = "",
    val requesterPort: Int = 0,
)

@Serializable
data class PairingPromptResponse(
    val ok: Boolean,
    val hostName: String = "",
    val expiresAtMs: Long = 0L,
    val error: String? = null,
)

/** Live incoming pairing request shown as a modal 6-digit PIN popup on the target device. */
data class IncomingPairPrompt(
    val requesterId: String,
    val requesterName: String,
    val pin: String,
    val expiresAtMs: Long,
)

/**
 * Authenticated 6-digit PIN + P-256 ECDH pairing engine.
 *
 * Security properties:
 *  - The 6-digit one-time PIN is never transmitted over the network.
 *  - Both sides compute the P-256 ECDH shared secret and verify PIN-bound HMAC-SHA256 proofs
 *    over both public keys, device IDs, and random nonces (mitigating MITM and wrong-PIN attacks).
 *  - On success, both nodes derive and persist a permanent 256-bit AES-GCM shared key via
 *    HKDF-SHA256 so they remain paired permanently without ever re-pairing.
 */
class PairingEngine(
    private val localDeviceProvider: () -> DeviceInfo,
    private val localKeyPairProvider: suspend () -> EcKeyPairMaterial,
    private val onPeerPaired: (PairedPeer) -> Unit,
) {
    private data class ActiveHostSession(
        val session: PairingSession,
        val pendingByToken: MutableMap<String, PendingHandover> = LinkedHashMap(),
    )

    private data class PendingHandover(
        val clientDevice: DeviceInfo,
        val clientPublicKeyBase64: String,
        val expectedClientProof: ByteArray,
        val derivedSharedKeyBase64: String,
        val clientEndpoint: NodeEndpoint?,
    )

    private var activeSession: ActiveHostSession? = null

    /** Open a one-time 6-digit PIN pairing window on this node (default TTL: 5 minutes). */
    fun openPairingSession(ttlMs: Long = 5 * 60_000L): PairingSession {
        val now = currentTimeMillis()
        val session = PairingSession(
            sessionId = Base64.encode(AuraCrypto.randomBytes(12)),
            pin = AuraCrypto.generateSixDigitPin(),
            expiresAtMs = now + ttlMs,
        )
        activeSession = ActiveHostSession(session)
        return session
    }

    /** Reuse an unexpired pairing session if at least 60s remain, otherwise open a fresh 5-minute PIN session. */
    fun getOrOpenPairingSession(ttlMs: Long = 5 * 60_000L): PairingSession {
        val now = currentTimeMillis()
        val current = activeSession?.session
        if (current != null && current.expiresAtMs - now > 60_000L) {
            return current
        }
        return openPairingSession(ttlMs)
    }

    /** Cancel any open pairing session. */
    fun cancelPairingSession() {
        activeSession = null
    }

    /** Host step 1: handle [PairingInitRequest], compute ECDH + PIN-bound proof, and issue challenge. */
    suspend fun handleInit(
        request: PairingInitRequest,
        clientEndpoint: NodeEndpoint? = null,
    ): Result<PairingChallengeResponse> {
        val active = activeSession
            ?: return Result.failure(IllegalStateException("No active pairing session on this node"))
        if (currentTimeMillis() > active.session.expiresAtMs) {
            activeSession = null
            return Result.failure(IllegalStateException("Pairing PIN expired"))
        }

        val hostDevice = localDeviceProvider()
        val hostKeys = localKeyPairProvider()
        val hostNonce = AuraCrypto.randomBytes(16)
        val clientNonce = Base64.decode(request.clientNonceBase64)

        val ecdhSecret = AuraCrypto.computeEcdhSharedSecret(
            localPrivateKeyDerBase64 = hostKeys.privateKeyPkcs8Base64,
            remotePublicKeyDerBase64 = request.clientPublicKeyBase64,
        )

        val pinAuthKey = derivePinAuthKey(active.session.pin, ecdhSecret)
        val hostProof = computeProof(
            authKey = pinAuthKey,
            roleTag = "host",
            hostId = hostDevice.id,
            clientId = request.clientDevice.id,
            hostPubB64 = hostKeys.publicKeyDerBase64,
            clientPubB64 = request.clientPublicKeyBase64,
            hostNonce = hostNonce,
            clientNonce = clientNonce,
        )
        val expectedClientProof = computeProof(
            authKey = pinAuthKey,
            roleTag = "client",
            hostId = hostDevice.id,
            clientId = request.clientDevice.id,
            hostPubB64 = hostKeys.publicKeyDerBase64,
            clientPubB64 = request.clientPublicKeyBase64,
            hostNonce = hostNonce,
            clientNonce = clientNonce,
        )

        val permanentSharedKey = AuraCrypto.hkdfSha256(
            ikm = ecdhSecret,
            salt = hostNonce + clientNonce,
            info = "auraconnect-v1-pair-key|${hostDevice.id}|${request.clientDevice.id}".encodeToByteArray(),
            outputSizeBytes = 32,
        )

        val token = Base64.encode(AuraCrypto.randomBytes(16))
        active.pendingByToken[token] = PendingHandover(
            clientDevice = request.clientDevice,
            clientPublicKeyBase64 = request.clientPublicKeyBase64,
            expectedClientProof = expectedClientProof,
            derivedSharedKeyBase64 = Base64.encode(permanentSharedKey),
            clientEndpoint = clientEndpoint,
        )

        return Result.success(
            PairingChallengeResponse(
                pairingToken = token,
                hostDevice = hostDevice,
                hostPublicKeyBase64 = hostKeys.publicKeyDerBase64,
                hostNonceBase64 = Base64.encode(hostNonce),
                hostProofBase64 = Base64.encode(hostProof),
            )
        )
    }

    /** Host step 2: verify client's PIN proof and commit permanent [PairedPeer]. */
    fun handleConfirm(request: PairingConfirmRequest): PairingCompleteResponse {
        val active = activeSession
            ?: return PairingCompleteResponse(accepted = false, error = "No active pairing session")
        val pending = active.pendingByToken.remove(request.pairingToken)
            ?: return PairingCompleteResponse(accepted = false, error = "Unknown or expired pairing token")
        if (pending.clientDevice.id != request.clientDeviceId) {
            return PairingCompleteResponse(accepted = false, error = "Client device mismatch")
        }

        val suppliedProof = runCatching { Base64.decode(request.clientProofBase64) }.getOrNull()
            ?: return PairingCompleteResponse(accepted = false, error = "Malformed client proof")
        if (!AuraCrypto.constantTimeEquals(suppliedProof, pending.expectedClientProof)) {
            return PairingCompleteResponse(accepted = false, error = "Invalid pairing PIN")
        }

        val paired = PairedPeer(
            device = pending.clientDevice,
            publicKeyBase64 = pending.clientPublicKeyBase64,
            sharedKeyBase64 = pending.derivedSharedKeyBase64,
            lastEndpoint = pending.clientEndpoint,
            pairedAtMs = currentTimeMillis(),
        )
        onPeerPaired(paired)
        // Consume one-time PIN after successful pairing
        activeSession = null
        return PairingCompleteResponse(accepted = true, hostDevice = localDeviceProvider())
    }

    /**
     * Client-side 2-step pairing driver against any transport (HTTP or in-memory).
     */
    suspend fun performClientPairing(
        pin: String,
        hostEndpoint: NodeEndpoint?,
        sendInit: suspend (PairingInitRequest) -> Result<PairingChallengeResponse>,
        sendConfirm: suspend (PairingConfirmRequest) -> Result<PairingCompleteResponse>,
    ): Result<PairedPeer> {
        val cleanPin = pin.filter { it.isDigit() }
        if (cleanPin.length != 6) {
            return Result.failure(IllegalArgumentException("Pairing PIN must be exactly 6 digits"))
        }

        val clientDevice = localDeviceProvider()
        val clientKeys = localKeyPairProvider()
        val clientNonce = AuraCrypto.randomBytes(16)

        val challenge = sendInit(
            PairingInitRequest(
                clientDevice = clientDevice,
                clientPublicKeyBase64 = clientKeys.publicKeyDerBase64,
                clientNonceBase64 = Base64.encode(clientNonce),
            )
        ).getOrElse { return Result.failure(it) }

        val hostNonce = Base64.decode(challenge.hostNonceBase64)
        val ecdhSecret = AuraCrypto.computeEcdhSharedSecret(
            localPrivateKeyDerBase64 = clientKeys.privateKeyPkcs8Base64,
            remotePublicKeyDerBase64 = challenge.hostPublicKeyBase64,
        )

        val pinAuthKey = derivePinAuthKey(cleanPin, ecdhSecret)
        val expectedHostProof = computeProof(
            authKey = pinAuthKey,
            roleTag = "host",
            hostId = challenge.hostDevice.id,
            clientId = clientDevice.id,
            hostPubB64 = challenge.hostPublicKeyBase64,
            clientPubB64 = clientKeys.publicKeyDerBase64,
            hostNonce = hostNonce,
            clientNonce = clientNonce,
        )
        val receivedHostProof = Base64.decode(challenge.hostProofBase64)
        if (!AuraCrypto.constantTimeEquals(receivedHostProof, expectedHostProof)) {
            return Result.failure(AuraSecurityException("Invalid pairing PIN (host proof verification failed)"))
        }

        val clientProof = computeProof(
            authKey = pinAuthKey,
            roleTag = "client",
            hostId = challenge.hostDevice.id,
            clientId = clientDevice.id,
            hostPubB64 = challenge.hostPublicKeyBase64,
            clientPubB64 = clientKeys.publicKeyDerBase64,
            hostNonce = hostNonce,
            clientNonce = clientNonce,
        )

        val complete = sendConfirm(
            PairingConfirmRequest(
                pairingToken = challenge.pairingToken,
                clientDeviceId = clientDevice.id,
                clientProofBase64 = Base64.encode(clientProof),
            )
        ).getOrElse { return Result.failure(it) }

        if (!complete.accepted) {
            return Result.failure(AuraSecurityException(complete.error ?: "Pairing rejected by host"))
        }

        val permanentSharedKey = AuraCrypto.hkdfSha256(
            ikm = ecdhSecret,
            salt = hostNonce + clientNonce,
            info = "auraconnect-v1-pair-key|${challenge.hostDevice.id}|${clientDevice.id}".encodeToByteArray(),
            outputSizeBytes = 32,
        )

        val paired = PairedPeer(
            device = complete.hostDevice ?: challenge.hostDevice,
            publicKeyBase64 = challenge.hostPublicKeyBase64,
            sharedKeyBase64 = Base64.encode(permanentSharedKey),
            lastEndpoint = hostEndpoint,
            pairedAtMs = currentTimeMillis(),
        )
        onPeerPaired(paired)
        return Result.success(paired)
    }

    private suspend fun derivePinAuthKey(pin: String, ecdhSecret: ByteArray): ByteArray =
        AuraCrypto.sha256("auraconnect-pin-v1|$pin|".encodeToByteArray() + ecdhSecret)

    private suspend fun computeProof(
        authKey: ByteArray,
        roleTag: String,
        hostId: String,
        clientId: String,
        hostPubB64: String,
        clientPubB64: String,
        hostNonce: ByteArray,
        clientNonce: ByteArray,
    ): ByteArray {
        val transcript = buildString {
            append(roleTag).append('|')
            append(hostId).append('|')
            append(clientId).append('|')
            append(hostPubB64).append('|')
            append(clientPubB64).append('|')
            append(Base64.encode(hostNonce)).append('|')
            append(Base64.encode(clientNonce))
        }.encodeToByteArray()
        return AuraCrypto.hmacSha256(authKey, transcript)
    }
}
