package no.aura.connect.guard

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.net.URI
import java.security.SecureRandom
import java.util.Base64

class AuraGuardEndpoint(
    private val process: AuraGuardProcess,
    private val publicKey: (String) -> ByteArray?,
    private val signDigest: (String, ByteArray) -> ByteArray?,
    private val dialRoute: ((String, Int) -> String?)? = null,
    private val onRoute: ((String, Boolean) -> Unit)? = null,
) {
    suspend fun enroll(address: String, token: String, offer: Map<String, Any?>, onIssued: ((Map<String, Any?>) -> Boolean)? = null): Map<String, Any?>? {
        val pairPort = port(offer["port"]) ?: return null
        val devicePort = port(offer["device_port"]) ?: return null
        val qr = offer["offer"] as? Map<*, *> ?: return null
        val bytes = qr["ServerPin"] as? List<*> ?: return null
        if (bytes.size != 32) return null
        val pin = buildString {
            for (value in bytes) {
                val byte = (value as? Number)?.toInt()?.takeIf { it in 0..255 } ?: return null
                append(byte.toString(16).padStart(2, '0'))
            }
        }
        val server = offer["server_certificate"] as? String ?: return null
        val authority = offer["device_ca"] as? String ?: return null
        val keyId = ByteArray(32).also(SecureRandom()::nextBytes)
            .joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
        val common = mapOf("Pin" to pin, "ServerCertificate" to server, "DeviceAuthority" to authority, "IdentityKey" to keyId)
        val result = exchange(address, pairPort, common + mapOf("Operation" to "enroll", "Offer" to qr))
        val certificate = result?.get("certificate") as? String ?: return null
        val identity = common + mapOf("DeviceCertificate" to certificate, "Port" to devicePort)
        if (onIssued != null && !onIssued(identity)) return null
        val check = exchange(address, devicePort, identity + mapOf(
            "Operation" to "request", "Method" to "GET", "Path" to "/api/v1/link/me", "Token" to token,
        ))
        return identity.takeIf { (check?.get("status") as? Number)?.toInt() == 200 }
    }

    suspend fun exchange(
        address: String,
        port: Int,
        command: Map<String, Any?>,
        onEvent: (suspend (Map<String, Any?>) -> Unit)? = null,
        onMedia: ((Map<String, Any?>, InputStream) -> Unit)? = null,
    ): Map<String, Any?>? = withContext(Dispatchers.IO) {
        val pin = command["Pin"] as? String ?: return@withContext null
        if (!pin.matches(Regex("[0-9a-f]{64}"))) return@withContext null
        val uri = runCatching { URI(address) }.getOrNull() ?: return@withContext null
        if (uri.scheme != "https" || uri.userInfo != null) return@withContext null
        val host = uri.host ?: return@withContext null
        val origin = URI("https", null, host, port, null, null, null).toASCIIString()
        val keyId = command["IdentityKey"] as? String ?: pin
        if (!keyId.matches(Regex("[0-9a-f]{64}"))) return@withContext null
        val key = runCatching { publicKey(keyId) }.getOrNull() ?: return@withContext null
        val base = (command - "DialAddress") + mapOf("Origin" to origin, "PublicKey" to Base64.getEncoder().encodeToString(key))
        var delivered = false
        val events: (suspend (Map<String, Any?>) -> Unit)? = onEvent?.let { callback -> { event -> delivered = true; callback(event) } }
        val media: ((Map<String, Any?>, InputStream) -> Unit)? = onMedia?.let { callback -> { metadata, stream -> delivered = true; callback(metadata, stream) } }
        suspend fun send(route: String?): Map<String,Any?>? = process.run(
            if (route == null) base else base + ("DialAddress" to route), events, media,
        ) { digest -> signDigest(keyId,digest) ?: error("AuraGuard key unavailable.") }
        val route = dialRoute?.invoke(address,port)
        if (route != null) {
            if (!route.matches(Regex("127[.]0[.]0[.]1:[0-9]{1,5}")) || route.substringAfterLast(':').toIntOrNull() !in 1..65535) return@withContext null
            send(route)?.let { onRoute?.invoke(address,true); return@withContext it }
            if (delivered) return@withContext null
        }
        send(null)?.also { onRoute?.invoke(address,false) }
    }

    companion object {
        fun port(value: Any?): Int? = (value as? Number)?.toInt()?.takeIf { it in 1..65535 }
            ?: (value as? String)?.toIntOrNull()?.takeIf { it in 1..65535 }
    }
}
