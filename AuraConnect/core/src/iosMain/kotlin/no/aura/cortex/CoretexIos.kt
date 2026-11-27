@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, dev.whyoleg.cryptography.DelicateCryptographyApi::class)

package no.aura.cortex

import dev.whyoleg.cryptography.CryptographyProvider
import dev.whyoleg.cryptography.algorithms.AES
import dev.whyoleg.cryptography.algorithms.EC
import dev.whyoleg.cryptography.algorithms.ECDH
import dev.whyoleg.cryptography.algorithms.HMAC
import dev.whyoleg.cryptography.algorithms.SHA256
import dev.whyoleg.cryptography.providers.openssl3.Openssl3
import io.ktor.network.selector.SelectorManager
import io.ktor.network.sockets.BoundDatagramSocket
import io.ktor.network.sockets.Datagram
import io.ktor.network.sockets.InetSocketAddress
import io.ktor.network.sockets.ServerSocket
import io.ktor.network.sockets.aSocket
import io.ktor.network.sockets.openReadChannel
import io.ktor.network.sockets.openWriteChannel
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.readByteArray
import io.ktor.utils.io.readInt
import io.ktor.utils.io.writeByteArray
import io.ktor.utils.io.writeInt
import kotlinx.cinterop.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.Buffer
import kotlinx.io.readByteArray
import no.aura.compat.secureRandomBytes
import no.aura.compat.synchronized
import platform.posix.AF_INET
import platform.posix.IFF_LOOPBACK
import platform.posix.IFF_UP
import platform.darwin.freeifaddrs
import platform.darwin.getifaddrs
import platform.darwin.ifaddrs
import platform.posix.sockaddr_in
import kotlin.concurrent.Volatile

/**
 * P-256 ECDH + AES-256-GCM + SHA-256/HMAC on OpenSSL (cryptography-kotlin), with the same key encodings as the JVM's
 * JcaGuardCrypto (PKCS#8 private keys, X.509 SubjectPublicKeyInfo public keys), so an iPad pairs with any Aura device.
 */
internal class OpensslGuardCrypto : AuraGuard.GuardCrypto {
    private val provider = CryptographyProvider.Openssl3
    private val ecdh = provider.get(ECDH)

    override fun randomBytes(size: Int) = secureRandomBytes(size)

    override fun generateKeyPair(): Pair<ByteArray, ByteArray> {
        val kp = ecdh.keyPairGenerator(EC.Curve.P256).generateKeyBlocking()
        return kp.privateKey.encodeToByteArrayBlocking(EC.PrivateKey.Format.DER) to
            kp.publicKey.encodeToByteArrayBlocking(EC.PublicKey.Format.DER)
    }

    override fun agree(privateKey: ByteArray, peerPublicKey: ByteArray): ByteArray {
        // Kun P-256 godtas: SubjectPublicKeyInfo med P-256-OID og et ukomprimert punkt (som JVM-versjonen sjekker kurven).
        require(peerPublicKey.size == P256_SPKI_PREFIX.size + 65 && peerPublicKey.copyOf(P256_SPKI_PREFIX.size).contentEquals(P256_SPKI_PREFIX)) { "Feil kurve" }
        val priv = ecdh.privateKeyDecoder(EC.Curve.P256).decodeFromByteArrayBlocking(EC.PrivateKey.Format.DER, privateKey)
        val pub = ecdh.publicKeyDecoder(EC.Curve.P256).decodeFromByteArrayBlocking(EC.PublicKey.Format.DER, peerPublicKey)
        return priv.sharedSecretGenerator().generateSharedSecretToByteArrayBlocking(pub)
    }

    override fun sha256(data: ByteArray): ByteArray = provider.get(SHA256).hasher().hashBlocking(data)

    override fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray =
        provider.get(HMAC).keyDecoder(SHA256).decodeFromByteArrayBlocking(HMAC.Key.Format.RAW, key).signatureGenerator().generateSignatureBlocking(data)

    override fun seal(key: ByteArray, nonce: ByteArray, plaintext: ByteArray, aad: ByteArray): ByteArray =
        aes(key).encryptWithIvBlocking(nonce, plaintext, aad)

    override fun open(key: ByteArray, nonce: ByteArray, ciphertext: ByteArray, aad: ByteArray): ByteArray? =
        try { aes(key).decryptWithIvBlocking(nonce, ciphertext, aad) } catch (e: Exception) { null }

    private fun aes(key: ByteArray) = provider.get(AES.GCM).keyDecoder().decodeFromByteArrayBlocking(AES.Key.Format.RAW, key).cipher()

    private companion object {
        val P256_SPKI_PREFIX = "3059301306072a8648ce3d020106082a8648ce3d030107034200".chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    }
}

/**
 * The same wire protocol as the JVM's TcpTransport (one length-prefixed request/answer per TCP connection, UDP probe
 * "AURA-DISCOVER|1" on port+1), on ktor-network. The server listens only on the iPad's home-network address.
 * iPadOS lets apps send UDP broadcasts only with Apple's multicast entitlement; without it discovery finds nothing and
 * devices pair with the QR code / address instead, then reconnect by their saved address.
 */
internal class KtorTransport(private val port: Int, private val maxFrameBytes: () -> Int) : AuraConnect.ConnectTransport {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val selector by lazy { SelectorManager(Dispatchers.IO) }
    @Volatile private var handler: ((String, String, (String) -> Unit) -> Unit)? = null
    @Volatile private var server: ServerSocket? = null
    @Volatile private var boundAddress: String? = null
    @Volatile private var advertised: AuraConnect.DeviceIdentity? = null
    @Volatile private var responder: BoundDatagramSocket? = null
    @Volatile private var scanning = false
    private var acceptJob: Job? = null

    override fun localEndpoint(): Pair<String, Int>? {
        val a = boundAddress ?: return null
        server ?: return null
        return a to port
    }

    override fun open() = synchronized(this) {
        if (server != null) return@synchronized
        val addr = lanAddresses().firstOrNull()?.first ?: return@synchronized
        val s = try { kotlinx.coroutines.runBlocking { aSocket(selector).tcp().bind(addr, port) { reuseAddress = true } } } catch (e: Exception) { return@synchronized }
        server = s
        boundAddress = addr
        acceptJob = scope.launch {
            while (isActive) {
                val c = try { s.accept() } catch (e: Exception) { break }
                launch { serve(c) }
            }
        }
        if (advertised != null) startResponder()
    }

    override fun close() = synchronized(this) {
        scanning = false
        responder?.close(); responder = null
        server?.close(); server = null
        acceptJob?.cancel(); acceptJob = null
        boundAddress = null
    }

    override fun setIncomingHandler(handler: (String, String, (String) -> Unit) -> Unit) { this.handler = handler }

    private suspend fun serve(c: io.ktor.network.sockets.Socket) {
        try {
            withTimeout(REPLY_WAIT_MS + 20_000) {
                val input = c.openReadChannel()
                val output = c.openWriteChannel(autoFlush = false)
                val message = withTimeout(15_000) { readFrame(input) } ?: return@withTimeout
                val h = handler ?: return@withTimeout
                val from = (c.remoteAddress as? InetSocketAddress)?.hostname ?: return@withTimeout
                val answer = CompletableDeferred<String>()
                h(from, message) { r -> answer.complete(r) }
                val r = withTimeoutOrNull(REPLY_WAIT_MS) { answer.await() } ?: return@withTimeout
                writeFrame(output, r)
            }
        } catch (e: Exception) {
            // tilkoblingen ble brutt – ignorer
        } finally {
            runCatching { c.close() }
        }
    }

    override fun send(address: String, message: String, onReply: (String?) -> Unit) {
        scope.launch {
            val reply = try {
                val host = AuraGuard.hostOf(address)
                val p = AuraGuard.portOf(address) ?: port
                // Kun IP-adresser (aldri DNS-oppslag av vilkårlige navn).
                require(host.isNotEmpty() && host.all { it.isDigit() || it == '.' || it == ':' || it in 'a'..'f' })
                val s = withTimeout(4_000) { aSocket(selector).tcp().connect(host, p) }
                try {
                    withTimeout(REPLY_WAIT_MS + 5_000) {
                        writeFrame(s.openWriteChannel(autoFlush = false), message)
                        readFrame(s.openReadChannel())
                    }
                } finally { runCatching { s.close() } }
            } catch (e: Exception) {
                null
            }
            onReply(reply)
        }
    }

    private suspend fun readFrame(input: ByteReadChannel): String? {
        val len = input.readInt()
        if (len < 0 || len > maxFrameBytes()) return null
        return input.readByteArray(len).decodeToString()
    }

    private suspend fun writeFrame(out: ByteWriteChannel, text: String) {
        val b = text.encodeToByteArray()
        out.writeInt(b.size)
        out.writeByteArray(b)
        out.flush()
    }

    // --- Oppdagelse på lokalnettet ---
    override fun startAdvertising(identity: AuraConnect.DeviceIdentity) {
        advertised = identity
        startResponder()
    }

    override fun stopAdvertising() = synchronized(this) {
        advertised = null
        responder?.close()
        responder = null
    }

    private fun startResponder() = synchronized(this) {
        if (responder != null || server == null) return@synchronized
        val ds = try {
            kotlinx.coroutines.runBlocking { aSocket(selector).udp().bind(InetSocketAddress("0.0.0.0", port + 1)) { reuseAddress = true; broadcast = true } }
        } catch (e: Exception) {
            return@synchronized
        }
        responder = ds
        scope.launch {
            var windowStart = 0L
            var count = 0
            while (isActive) {
                val dg = try { ds.receive() } catch (e: Exception) { break }
                val text = dg.packet.readByteArray().decodeToString()
                if (text != PROBE) continue
                val sender = dg.address as? InetSocketAddress ?: continue
                if (!AuraGuard.isLocalAddress(AuraGuard.hostOf(sender.hostname))) continue
                val now = no.aura.compat.System.currentTimeMillis()
                if (now - windowStart > 1_000) { windowStart = now; count = 0 }
                if (++count > 20) continue
                val id = advertised ?: continue
                server ?: continue
                val reply = HERE + ConnectCodec.joinFields(listOf("1", id.deviceId, id.name, id.type.name, port.toString()))
                runCatching { ds.send(Datagram(Buffer().apply { write(reply.encodeToByteArray()) }, sender)) }
            }
        }
    }

    override fun startDiscovery(onFound: (AuraConnect.DiscoveredDevice) -> Unit) {
        if (scanning) return
        scanning = true
        scope.launch {
            try {
                val ds = aSocket(selector).udp().bind(InetSocketAddress("0.0.0.0", 0)) { broadcast = true }
                try {
                    val targets = lanAddresses().map { it.second } + "255.255.255.255"
                    val seen = HashSet<String>()
                    val deadline = no.aura.compat.System.currentTimeMillis() + SCAN_MS
                    var nextProbe = 0L
                    while (scanning && no.aura.compat.System.currentTimeMillis() < deadline) {
                        if (no.aura.compat.System.currentTimeMillis() >= nextProbe) {
                            targets.distinct().forEach { t ->
                                runCatching { ds.send(Datagram(Buffer().apply { write(PROBE.encodeToByteArray()) }, InetSocketAddress(t, port + 1))) }
                            }
                            nextProbe = no.aura.compat.System.currentTimeMillis() + 1_500
                        }
                        val dg = withTimeoutOrNull(400) { ds.receive() } ?: continue
                        val text = dg.packet.readByteArray().decodeToString()
                        if (!text.startsWith(HERE)) continue
                        val f = try { ConnectCodec.splitFields(text.removePrefix(HERE)) } catch (e: IllegalArgumentException) { continue }
                        if (f.size != 5 || f[0] != "1" || !SAFE_ID.matches(f[1])) continue
                        val type = AuraConnect.DeviceType.entries.firstOrNull { it.name == f[3] } ?: continue
                        val tcpPort = f[4].toIntOrNull()?.takeIf { it in 1..65535 } ?: continue
                        val host = (dg.address as? InetSocketAddress)?.hostname ?: continue
                        val addr = AuraGuard.withPort(host, tcpPort)
                        val name = f[2].filter { !it.isISOControl() }.take(48)
                        if (seen.add(f[1] + "@" + addr)) onFound(AuraConnect.DiscoveredDevice(f[1], name, addr, type))
                    }
                } finally { ds.close() }
            } catch (e: Exception) {
                // nettverk utilgjengelig eller kringkasting ikke tillatt
            } finally {
                scanning = false
            }
        }
    }

    override fun stopDiscovery() { scanning = false }

    companion object {
        private const val PROBE = "AURA-DISCOVER|1"
        private const val HERE = "AURA-HERE|"
        private const val SCAN_MS = 6_000L
        private const val REPLY_WAIT_MS = 95_000L
        private val SAFE_ID = Regex("^[A-Za-z0-9._:\\-]{1,128}$")
    }
}

/** The iPad's private (RFC 1918) IPv4 addresses on active interfaces, each with its broadcast address. */
internal fun lanAddresses(): List<Pair<String, String>> = memScoped {
    val out = mutableListOf<Pair<String, String>>()
    val list = alloc<CPointerVar<ifaddrs>>()
    if (getifaddrs(list.ptr) != 0) return@memScoped out
    try {
        var cur = list.value
        while (cur != null) {
            val ifa = cur.pointed
            val addr = ifa.ifa_addr
            val mask = ifa.ifa_netmask
            val flags = ifa.ifa_flags.toInt()
            if (addr != null && mask != null && addr.pointed.sa_family.toInt() == AF_INET && flags and IFF_UP != 0 && flags and IFF_LOOPBACK == 0) {
                val a = addr.reinterpret<sockaddr_in>().pointed.sin_addr.s_addr
                val m = mask.reinterpret<sockaddr_in>().pointed.sin_addr.s_addr
                val ip = ipv4(a)
                if (AuraGuard.isLocalAddress(ip) && !ip.startsWith("169.254.")) out += ip to ipv4(a or m.inv())
            }
            cur = ifa.ifa_next
        }
    } finally { freeifaddrs(list.value) }
    // Wi-Fi (en0) is listed first on iPad; keep that order.
    out
}

/** s_addr is in network byte order: the first octet is the lowest byte. */
private fun ipv4(sAddr: UInt): String = (0 until 4).joinToString(".") { ((sAddr shr (8 * it)) and 0xFFu).toString() }

internal actual fun defaultGuardCrypto(): AuraGuard.GuardCrypto = OpensslGuardCrypto()
internal actual fun cortexTransport(port: Int, maxFrameBytes: () -> Int): AuraConnect.ConnectTransport = KtorTransport(port, maxFrameBytes)
