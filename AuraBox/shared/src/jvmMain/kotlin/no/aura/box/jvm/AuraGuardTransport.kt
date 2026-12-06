package no.aura.box.jvm

import kotlinx.coroutines.runBlocking
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.Semaphore
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import no.aura.connect.storage.SecureStorage
import no.aura.connect.guard.AuraGuardProcess
import no.aura.connect.guard.relayAuraGuardMedia
import no.aura.connect.guard.AuraGuardEndpoint
import no.aura.connect.guard.AuraGuardEndpoint.Companion.port
import no.aura.corelink.CoreGuardTransport
import no.aura.corelink.CoreJson
import no.aura.corelink.parseCoreJson
import no.aura.os.v2.mediaserver.JsonOut
import no.aura.os.v2.mediaserver.MediaResponse
import java.io.File
import java.net.URI
import java.util.Base64
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit

internal actual fun createGuardTransport(env: JvmEnv, vault: SecureStorage): CoreGuardTransport? =
    env.auraGuardExecutable?.let { AuraGuardTransport(vault, AuraGuardProcess(File(it)), env::auraGuardPublicKey, env::signAuraGuardDigest, env.tailnet?.let { tailnet -> tailnet::guardRoute }, prepareRoute = { env.tailnet?.let { if (it.configured && !it.requiresEnrollment) it.start() } }) }

/** Bridges the separately namespaced Android TV launcher to the shared transport. */
class AuraGuardLauncherBridge(
    vault: SecureStorage,
    executable: String,
    publicKey: (String) -> ByteArray?,
    sign: (String, ByteArray) -> ByteArray?,
    dialRoute: ((String, Int) -> String?)? = null,
    private val prepareRoute: suspend () -> Unit = {},
) {
    data class Peer(val serverId: String, val address: String, val fingerprint: String)

    private val transport = AuraGuardTransport(vault, AuraGuardProcess(File(executable)), publicKey, sign, dialRoute, prepareRoute)
    private fun Peer.shared() = CoreGuardTransport.Peer(serverId, address, fingerprint)

    suspend fun confirmCode(address: String, code: String) = transport.confirmCode(address, code)
    fun activeRoute(peer: Peer?) = transport.activeRoute(peer?.shared())
    fun enabled(peer: Peer?) = transport.enabled(peer?.shared())
    fun forget(peer: Peer) = transport.forget(peer.shared())

    suspend fun enroll(peer: Peer, token: String, offer: Map<String, Any?>) =
        transport.enroll(peer.shared(), token, offer)

    suspend fun request(peer: Peer, token: String, method: String, path: String, headers: Map<String, String>, body: String?): MediaResponse =
        transport.request(peer.shared(), token, method, path, headers, body)

    suspend fun events(peer: Peer, token: String, path: String, onEvent: suspend (Map<String, Any?>) -> Unit) =
        transport.events(peer.shared(), token, path, onEvent)

    fun signedMediaUrl(peer: Peer, token: String, path: String) =
        transport.signedMediaUrl(peer.shared(), token, path)
}

private class AuraGuardTransport(
    private val vault: SecureStorage,
    private val process: AuraGuardProcess,
    platformKey: (String) -> ByteArray?,
    platformSign: (String, ByteArray) -> ByteArray?,
    dialRoute: ((String, Int) -> String?)? = null,
    private val prepareRoute: suspend () -> Unit = {},
) : CoreGuardTransport {
    private val routes=androidx.compose.runtime.mutableStateMapOf<String,String>()
    private val endpoint = AuraGuardEndpoint(process, platformKey, platformSign, dialRoute) { address, viaTailnet ->
        routes[address]=if(viaTailnet) "Tailscale" else "Local"
    }
    override suspend fun confirmCode(address: String, code: String): CoreJson? {
        val response=process.run(mapOf("Operation" to "pair-code", "Origin" to address, "Code" to code), signDigest = { error("Unexpected signing request during code confirmation") })
        if ((response?.get("status") as? Number)?.toInt()!=200) return null
        return parseCoreJson(response["body"] as? String)
    }
    override fun activeRoute(peer: CoreGuardTransport.Peer?) = peer?.let { routes[it.address] }
    private val enrollment = Mutex()
    private val credentialsLock = Any()
    private val renewalRetry = mutableMapOf<String, Long>()
    private val relay by lazy { StreamProxy() }
    private val mediaSlots = Semaphore(12)
    private fun storageKey(peer: CoreGuardTransport.Peer) = "auraguard/v1/${peer.serverId}/${peer.fingerprint}"
    private fun load(peer: CoreGuardTransport.Peer) = parseCoreJson(vault.get(storageKey(peer)))

    override fun enabled(peer: CoreGuardTransport.Peer?) = peer != null && vault.get(storageKey(peer)) != null

    override fun forget(peer: CoreGuardTransport.Peer) {
        synchronized(credentialsLock) {
            val key = storageKey(peer)
            renewalRetry.remove(key)
            vault.remove(key)
        }
    }

    override suspend fun enroll(peer: CoreGuardTransport.Peer, token: String, offer: CoreJson): Boolean =
        enrollment.withLock {
            val identity = endpoint.enroll(peer.address, token, offer, onIssued={ issued ->
                val saved=JsonOut.write(issued)
                synchronized(credentialsLock) {
                    val key=storageKey(peer)
                    vault.put(key,saved)
                    renewalRetry.remove(key)
                    vault.get(key)==saved
                }
            })
            identity != null
        }

    private suspend fun identity(peer: CoreGuardTransport.Peer, token: String): CoreJson? {
        val current = load(peer) ?: return null
        if (!renewalDue(current)) return current
        return enrollment.withLock {
            val key = storageKey(peer)
            val original = vault.get(key) ?: return@withLock null
            val latest = parseCoreJson(original) ?: return@withLock null
            if (!renewalDue(latest)) return@withLock latest
            val destination = port(latest["Port"]) ?: return@withLock null
            val now = System.nanoTime()
            if (synchronized(credentialsLock) { renewalRetry[key]?.let { now - it < 0 } == true }) {
                return@withLock latest
            }
            val reply = call(peer, destination, latest + mapOf("Operation" to "renew", "Token" to token))
            val renewed = reply?.get("certificate") as? String
            synchronized(credentialsLock) {
                if (vault.get(key) != original) return@synchronized load(peer)
                if (renewed == null) {
                    renewalRetry[key] = System.nanoTime() + TimeUnit.MINUTES.toNanos(1)
                    return@synchronized latest
                }
                val replacement = latest + ("DeviceCertificate" to renewed)
                val saved = JsonOut.write(replacement)
                val persisted = runCatching { vault.put(key, saved); vault.get(key) == saved }.getOrDefault(false)
                if (persisted) {
                    renewalRetry.remove(key)
                    replacement
                } else {
                    renewalRetry[key] = System.nanoTime() + TimeUnit.MINUTES.toNanos(1)
                    load(peer)
                }
            }
        }
    }

    private fun renewalDue(identity: CoreJson): Boolean {
        val encoded = identity["DeviceCertificate"] as? String ?: return false
        val expires = runCatching {
            val der = Base64.getDecoder().decode(encoded)
            (CertificateFactory.getInstance("X.509").generateCertificate(der.inputStream()) as X509Certificate).notAfter.time
        }.getOrNull() ?: return false
        return expires - System.currentTimeMillis() <= TimeUnit.HOURS.toMillis(6)
    }

    override suspend fun request(
        peer: CoreGuardTransport.Peer,
        token: String,
        method: String,
        path: String,
        headers: Map<String, String>,
        body: String?,
    ): MediaResponse {
        val identity = identity(peer, token) ?: return MediaResponse(403, null)
        val destination = port(identity["Port"]) ?: return MediaResponse(403, null)
        val result = call(peer, destination, identity + mapOf(
            "Operation" to "request", "Token" to token, "Method" to method, "Path" to path,
            "Headers" to headers.mapValues { listOf(it.value) }, "Body" to body,
        ))
        return MediaResponse((result?.get("status") as? Number)?.toInt() ?: 0, result?.get("body") as? String)
    }

    private suspend fun call(peer: CoreGuardTransport.Peer, port: Int, command: CoreJson, onEvent: (suspend (CoreJson) -> Unit)? = null,
        onMedia: ((CoreJson, InputStream) -> Unit)? = null): CoreJson? {
        prepareRoute()
        return endpoint.exchange(peer.address, port, command, onEvent, onMedia)
    }

    override suspend fun events(peer: CoreGuardTransport.Peer, token: String, path: String, onEvent: suspend (CoreJson) -> Unit): Int {
        val identity = identity(peer, token) ?: return 403
        val destination = port(identity["Port"]) ?: return 403
        val result = call(peer, destination, identity + mapOf(
            "Operation" to "events", "Token" to token, "Path" to path,
        ), onEvent)
        return (result?.get("status") as? Number)?.toInt() ?: 0
    }

    override fun signedMediaUrl(peer: CoreGuardTransport.Peer, token: String, path: String): String? {
        val resource = runCatching { URI(path) }.getOrNull() ?: return null
        if (resource.isAbsolute || resource.rawAuthority != null || !resource.rawPath.startsWith("/api/v1/media/")) return null
        if (resource.rawQuery?.split('&')?.none { it.startsWith("ag=") } != false) return null
        return relay.serveGuarded { method, range, output ->
            if (!mediaSlots.tryAcquire()) {
                mediaError(output)
                return@serveGuarded
            }
            try {
                val started = relayAuraGuardMedia(method, range, output) { headers, receive ->
                    val identity = runBlocking { identity(peer, token) }
                    val destination = port(identity?.get("Port"))
                    if (identity == null || destination == null) false else {
                        var received = false
                        runBlocking {
                            call(peer, destination, identity + mapOf(
                                "Operation" to "media", "Token" to token, "Method" to method, "Path" to path,
                                "Headers" to headers.mapValues { listOf(it.value) },
                            ), onMedia = { response, input -> received = true; receive(response, input) })
                        }
                        received
                    }
                }
                if (!started) mediaError(output)
            } finally {
                mediaSlots.release()
            }
        }
    }

    private fun mediaError(output: OutputStream) {
        output.write("HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
    }
}
