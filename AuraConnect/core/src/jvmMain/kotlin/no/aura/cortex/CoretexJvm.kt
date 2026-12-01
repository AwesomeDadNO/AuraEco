package no.aura.cortex

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.net.BindException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Properties
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.concurrent.thread

// ---------------------------------------------------------
// Innebygd plattform: krypto, lagring og nettverk (Java-standardbibliotek, virker på Android 8+ og JVM)
// ---------------------------------------------------------

/** P-256 ECDH + AES-256-GCM + SHA-256/HMAC fra Java Cryptography Architecture. */
class JcaGuardCrypto : AuraGuard.GuardCrypto {
    private val rnd = SecureRandom()
    private val reference: ECPublicKey by lazy {
        KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1"), rnd) }.generateKeyPair().public as ECPublicKey
    }

    override fun randomBytes(size: Int) = ByteArray(size).also { rnd.nextBytes(it) }

    override fun generateKeyPair(): Pair<ByteArray, ByteArray> {
        val kp = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1"), rnd) }.generateKeyPair()
        return kp.private.encoded to kp.public.encoded
    }

    override fun agree(privateKey: ByteArray, peerPublicKey: ByteArray): ByteArray {
        val keyFactory = KeyFactory.getInstance("EC")
        val priv = keyFactory.generatePrivate(PKCS8EncodedKeySpec(privateKey))
        val pub = keyFactory.generatePublic(X509EncodedKeySpec(peerPublicKey)) as? ECPublicKey
            ?: throw IllegalArgumentException("Ikke en EC-nøkkel")
        // Kun P-256 godtas (hindrer nøkler på andre/svake kurver).
        require(pub.params.curve == reference.params.curve && pub.params.generator == reference.params.generator &&
            pub.params.order == reference.params.order) { "Feil kurve" }
        return KeyAgreement.getInstance("ECDH").run { init(priv); doPhase(pub, true); generateSecret() }
    }

    override fun sha256(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)

    override fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); doFinal(data) }

    override fun seal(key: ByteArray, nonce: ByteArray, plaintext: ByteArray, aad: ByteArray): ByteArray =
        Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce)); updateAAD(aad); doFinal(plaintext)
        }

    override fun open(key: ByteArray, nonce: ByteArray, ciphertext: ByteArray, aad: ByteArray): ByteArray? = try {
        Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce)); updateAAD(aad); doFinal(ciphertext)
        }
    } catch (e: AEADBadTagException) {
        null
    }
}

/**
 * Lagrer nøkler og parede enheter i appens private mappe (kun lesbar for appen; Android-sandkassen beskytter den).
 * For maskinvarebeskyttede nøkler kan appen gi inn egen SecureStorage (Android Keystore) via AuraCortex.Config.storage.
 */
class FileSecureStorage(private val dir: File) : AuraGuard.SecureStorage {
    private val file = File(dir, "store.properties")
    private val props = Properties()

    init {
        dir.mkdirs()
        ownerOnly(dir, isDir = true)
        if (file.exists()) file.inputStream().use { props.load(it) }
    }

    @Synchronized override fun get(key: String): String? = props.getProperty(key)
    @Synchronized override fun put(key: String, value: String) { props.setProperty(key, value); save() }
    @Synchronized override fun remove(key: String) { if (props.remove(key) != null) save() }

    private fun save() {
        val tmp = File(dir, "store.properties.tmp")
        tmp.outputStream().use { props.store(it, null) }
        ownerOnly(tmp, isDir = false)
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
    }

    private fun ownerOnly(f: File, isDir: Boolean) {
        f.setReadable(false, false); f.setReadable(true, true)
        f.setWritable(false, false); f.setWritable(true, true)
        if (isDir) { f.setExecutable(false, false); f.setExecutable(true, true) }
    }
}

/**
 * Nettverk: TCP (én forespørsel/svar per tilkobling, lengdeprefiks) + UDP-kringkasting for å finne enheter.
 * Serveren lytter kun på hjemmenett-adressen. Kringkastingen inneholder bare id, navn, type og port – aldri hemmeligheter.
 * Android: krever INTERNET-tillatelse. Noen Wi-Fi-drivere filtrerer kringkasting i strømsparing; da finnes enheter
 * likevel via lagret adresse eller QR-koden.
 */
class TcpTransport(
    private val port: Int,
    private val bindAddress: InetAddress?,
    private val discoveryPort: Int,
    private val maxFrameBytes: () -> Int,
) : AuraConnect.ConnectTransport {
    constructor(port: Int, bindAddress: InetAddress?, maxFrameBytes: () -> Int) : this(port, bindAddress, port + 1, maxFrameBytes)

    @Volatile private var handler: ((String, String, (String) -> Unit) -> Unit)? = null
    @Volatile private var server: ServerSocket? = null
    @Volatile private var boundAddress: InetAddress? = null
    @Volatile private var advertised: AuraConnect.DeviceIdentity? = null
    @Volatile private var responder: DatagramSocket? = null
    @Volatile private var scanning = false
    private val workers = ThreadPoolExecutor(0, 8, 30, TimeUnit.SECONDS, SynchronousQueue(), daemonThreads("aura-cortex-conn"))
    private val io = Executors.newCachedThreadPool(daemonThreads("aura-cortex-io"))

    override fun localEndpoint(): Pair<String, Int>? {
        val s = server ?: return null
        val a = boundAddress ?: return null
        return (a.hostAddress ?: return null) to s.localPort
    }

    @Synchronized
    override fun open() {
        if (server != null) return
        val addr = bindAddress ?: pickLanAddress() ?: return // ikke på hjemmenett: ingen server (utgående virker fortsatt)
        fun bindTo(localPort: Int): ServerSocket {
            val socket = ServerSocket()
            try {
                socket.reuseAddress = true
                socket.bind(InetSocketAddress(addr, localPort), 16)
                return socket
            } catch (error: IOException) {
                runCatching { socket.close() }
                throw error
            }
        }
        val s = try {
            try { bindTo(port) } catch (_: BindException) { bindTo(0) }
        } catch (_: IOException) {
            return
        }
        server = s
        boundAddress = addr
        thread(isDaemon = true, name = "aura-cortex-accept") { acceptLoop(s) }
        if (advertised != null) startResponder()
    }

    @Synchronized
    override fun close() {
        scanning = false
        responder?.close(); responder = null
        server?.close(); server = null
        boundAddress = null
    }

    override fun setIncomingHandler(handler: (String, String, (String) -> Unit) -> Unit) { this.handler = handler }

    private fun acceptLoop(s: ServerSocket) {
        try {
            while (!s.isClosed) {
                val c = try { s.accept() } catch (e: IOException) { break }
                try { workers.execute { serve(c) } } catch (e: RejectedExecutionException) { closeQuietly(c) }
            }
        } finally {
            synchronized(this) { if (server === s) server = null }
        }
    }

    private fun serve(c: Socket) {
        try {
            c.tcpNoDelay = true
            c.keepAlive = true
            c.soTimeout = 15_000
            val input = DataInputStream(BufferedInputStream(c.getInputStream()))
            val output = DataOutputStream(BufferedOutputStream(c.getOutputStream()))
            val message = readFrame(input) ?: return
            val h = handler ?: return
            val from = c.inetAddress.hostAddress ?: return
            val answer = CompletableFuture<String>()
            h(from, message) { r -> answer.complete(r) }
            val r = try { answer.get(REPLY_WAIT_MS, TimeUnit.MILLISECONDS) } catch (e: Exception) { return }
            writeFrame(output, r)
        } catch (e: IOException) {
            // tilkoblingen ble brutt – ignorer
        } finally {
            closeQuietly(c)
        }
    }

    override fun send(address: String, message: String, onReply: (String?) -> Unit) {
        io.execute {
            val reply = try {
                val host = AuraGuard.hostOf(address)
                val p = AuraGuard.portOf(address) ?: port
                // Kun IP-adresser (aldri DNS-oppslag av vilkårlige navn).
                require(host.isNotEmpty() && host.all { it.isDigit() || it == '.' || it == ':' || it in 'a'..'f' })
                Socket().use { s ->
                    s.tcpNoDelay = true
                    s.keepAlive = true
                    s.connect(InetSocketAddress(InetAddress.getByName(host), p), 6_000)
                    s.soTimeout = (REPLY_WAIT_MS + 5_000).toInt()
                    val out = DataOutputStream(BufferedOutputStream(s.getOutputStream()))
                    writeFrame(out, message)
                    readFrame(DataInputStream(BufferedInputStream(s.getInputStream())))
                }
            } catch (e: Exception) {
                null
            }
            onReply(reply)
        }
    }

    private fun readFrame(input: DataInputStream): String? {
        val len = input.readInt()
        if (len < 0 || len > maxFrameBytes()) return null
        val b = ByteArray(len)
        input.readFully(b)
        return String(b, Charsets.UTF_8)
    }

    private fun writeFrame(out: DataOutputStream, text: String) {
        val b = text.toByteArray(Charsets.UTF_8)
        out.writeInt(b.size)
        out.write(b)
        out.flush()
    }

    // --- Oppdagelse på lokalnettet ---
    override fun startAdvertising(identity: AuraConnect.DeviceIdentity) {
        advertised = identity
        startResponder()
    }

    @Synchronized
    override fun stopAdvertising() {
        advertised = null
        responder?.close()
        responder = null
    }

    @Synchronized
    private fun startResponder() {
        if (responder != null || server == null) return
        val ds = try {
            DatagramSocket(null).apply { reuseAddress = true; bind(InetSocketAddress(discoveryPort)) }
        } catch (e: IOException) {
            return
        }
        responder = ds
        thread(isDaemon = true, name = "aura-cortex-discovery") {
            val buf = ByteArray(256)
            var windowStart = 0L
            var count = 0
            while (!ds.isClosed) {
                val packet = DatagramPacket(buf, buf.size)
                try { ds.receive(packet) } catch (e: IOException) { break }
                if (String(packet.data, 0, packet.length, Charsets.UTF_8) != PROBE) continue
                if (!AuraGuard.isLocalAddress(AuraGuard.hostOf(packet.address.hostAddress ?: continue))) continue
                val now = System.currentTimeMillis()
                if (now - windowStart > 1_000) { windowStart = now; count = 0 }
                if (++count > 20) continue
                val id = advertised ?: continue
                val tcpPort = server?.localPort ?: continue
                val reply = (HERE + ConnectCodec.joinFields(listOf("1", id.deviceId, id.name, id.type.name, tcpPort.toString()))).toByteArray(Charsets.UTF_8)
                try { ds.send(DatagramPacket(reply, reply.size, packet.address, packet.port)) } catch (e: IOException) { }
            }
        }
    }

    override fun startDiscovery(onFound: (AuraConnect.DiscoveredDevice) -> Unit) {
        if (scanning) return
        scanning = true
        thread(isDaemon = true, name = "aura-cortex-scan") {
            try {
                DatagramSocket().use { ds ->
                    ds.broadcast = true
                    ds.soTimeout = 400
                    val probe = PROBE.toByteArray(Charsets.UTF_8)
                    val targets = broadcastAddresses() + InetAddress.getByName("255.255.255.255")
                    val seen = HashSet<String>()
                    val deadline = System.currentTimeMillis() + SCAN_MS
                    var nextProbe = 0L
                    val buf = ByteArray(1024)
                    while (scanning && System.currentTimeMillis() < deadline) {
                        if (System.currentTimeMillis() >= nextProbe) {
                            targets.forEach { t -> try { ds.send(DatagramPacket(probe, probe.size, t, discoveryPort)) } catch (e: IOException) { } }
                            nextProbe = System.currentTimeMillis() + 1_500
                        }
                        val packet = DatagramPacket(buf, buf.size)
                        try { ds.receive(packet) } catch (e: SocketTimeoutException) { continue }
                        val text = String(packet.data, 0, packet.length, Charsets.UTF_8)
                        if (!text.startsWith(HERE)) continue
                        val f = try { ConnectCodec.splitFields(text.removePrefix(HERE)) } catch (e: IllegalArgumentException) { continue }
                        if (f.size != 5 || f[0] != "1" || !SAFE_ID.matches(f[1])) continue
                        val type = AuraConnect.DeviceType.values().firstOrNull { it.name == f[3] } ?: continue
                        val tcpPort = f[4].toIntOrNull()?.takeIf { it in 1..65535 } ?: continue
                        val host = packet.address.hostAddress ?: continue
                        val addr = AuraGuard.withPort(host, tcpPort)
                        val name = f[2].filter { !it.isISOControl() }.take(48)
                        if (seen.add(f[1] + "@" + addr)) onFound(AuraConnect.DiscoveredDevice(f[1], name, addr, type))
                    }
                }
            } catch (e: IOException) {
                // nettverk utilgjengelig
            } finally {
                scanning = false
            }
        }
    }

    override fun stopDiscovery() { scanning = false }

    private fun broadcastAddresses(): List<InetAddress> = try {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.interfaceAddresses.mapNotNull { a -> a.broadcast } }
    } catch (e: Exception) {
        emptyList()
    }

    companion object {
        private const val PROBE = "AURA-DISCOVER|1"
        private const val HERE = "AURA-HERE|"
        private const val SCAN_MS = 6_000L
        /** Lengste ventetid på svar (godkjenning på skjermen kan ta opptil 60 s). */
        private const val REPLY_WAIT_MS = 95_000L
        private val SAFE_ID = Regex("^[A-Za-z0-9._:\\-]{1,128}$")

        /** Enhetens private (RFC 1918) IPv4-adresse på et aktivt grensesnitt, eller null. */
        fun pickLanAddress(): InetAddress? = try {
            NetworkInterface.getNetworkInterfaces().toList().asSequence()
                .filter { it.isUp && !it.isLoopback && !it.isVirtual && !it.isPointToPoint }
                .flatMap { it.inetAddresses.toList().asSequence() }
                .firstOrNull { it is Inet4Address && !it.isLoopbackAddress && !it.isLinkLocalAddress && AuraGuard.isLocalAddress(it.hostAddress ?: "") }
        } catch (e: Exception) {
            null
        }
    }
}


private fun daemonThreads(name: String) = ThreadFactory { r -> Thread(r, name).apply { isDaemon = true } }

private fun closeQuietly(c: Socket) { try { c.close() } catch (e: IOException) { } }

internal actual fun defaultGuardCrypto(): AuraGuard.GuardCrypto = JcaGuardCrypto()
internal actual fun cortexTransport(port: Int, maxFrameBytes: () -> Int): AuraConnect.ConnectTransport = TcpTransport(port, null, maxFrameBytes)
