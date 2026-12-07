package no.aura.connect.pairing

import java.io.BufferedReader
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.READ
import java.nio.file.attribute.AclEntry
import java.nio.file.attribute.AclEntryPermission
import java.nio.file.attribute.AclEntryType
import java.nio.file.attribute.AclFileAttributeView
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.security.SecureRandom
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** A same-user broker for running desktop apps. Only the recipient's new credentials cross loopback. */
class DesktopCoreBroker(
    private val app: AuraApp,
    private val directory: Path = Path.of(System.getProperty("user.home"), ".aura", "connections"),
) : AutoCloseable {
    @Serializable private data class Endpoint(val port: Int, val capability: String)
    @Serializable private data class Request(
        val capability: String, val deviceId: String? = null, val base: String? = null, val port: Int? = null,
    )
    private val loopback = InetAddress.getByName("127.0.0.1")
    private val ownerPermissions = PosixFilePermissions.fromString("rw-------")
    private var listener: ServerSocket? = null
    private var published: Endpoint? = null

    @Synchronized
    fun start(
        register: suspend (AuraApp, String) -> SiblingRegistration?,
        route: (String, Int) -> String?,
    ): Boolean {
        if (listener?.isClosed == false) return true
        val server = ServerSocket()
        return runCatching {
            server.bind(InetSocketAddress(loopback, 0), 4)
            val secret = ByteArray(32).also(SecureRandom()::nextBytes).joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
            val endpoint = Endpoint(server.localPort, secret)
            publish(endpoint)
            listener = server
            published = endpoint
            Thread({
                while (!server.isClosed) {
                    val socket = runCatching { server.accept() }.getOrNull() ?: break
                    socket.use { client ->
                        runCatching {
                            client.soTimeout = 2_000
                            val request = readLine(client.getInputStream().bufferedReader(), 2_048)
                                ?.let { Json.decodeFromString<Request>(it) } ?: return@runCatching
                            if (!MessageDigest.isEqual(secret.encodeToByteArray(), request.capability.encodeToByteArray())) return@runCatching
                            val response = when {
                                request.deviceId?.matches(Regex("[A-Za-z0-9_-]{1,128}")) == true ->
                                    runBlocking { register(app.peer, request.deviceId) }?.let { Json.encodeToString(it) }
                                request.base != null && request.port in 1..65535 ->
                                    route(request.base, requireNotNull(request.port))
                                else -> null
                            }
                            if (response != null) {
                                client.getOutputStream().write((response + "\n").encodeToByteArray())
                            }
                        }
                    }
                }
            }, "aura-local-core-broker").apply { isDaemon = true; start() }
            true
        }.getOrElse { server.close(); false }
    }

    suspend fun registerFromPeer(id: String): SiblingRegistration? = withContext(Dispatchers.IO) {
        val result = callPeer { Request(it, deviceId = id) } ?: return@withContext null
        runCatching { Json.decodeFromString<SiblingRegistration>(result) }.getOrNull()?.takeIf { it.profile.isValid() }
    }

    fun peerGuardRoute(base: String, port: Int): String? = callPeer { Request(it, base = base, port = port) }
        ?.takeIf { it.matches(Regex("127[.]0[.]0[.]1:[0-9]{1,5}")) && it.substringAfter(':').toIntOrNull() in 1..65535 }

    private fun callPeer(request: (String) -> Request): String? = runCatching {
        val endpoint = readEndpoint(app.peer) ?: return null
        Socket().use { socket ->
            socket.connect(InetSocketAddress(loopback, endpoint.port), 600)
            socket.soTimeout = 18_000
            socket.getOutputStream().write((Json.encodeToString(request(endpoint.capability)) + "\n").encodeToByteArray())
            readLine(socket.getInputStream().bufferedReader(), 24_000)
        }
    }.getOrNull()

    private fun file(owner: AuraApp) = directory.resolve("${owner.application}.broker")

    private fun publish(endpoint: Endpoint) {
        Files.createDirectories(directory)
        require(Files.isDirectory(directory, NOFOLLOW_LINKS))
        val posix = "posix" in directory.fileSystem.supportedFileAttributeViews()
        val staged = if (posix) Files.createTempFile(directory, ".broker-", ".tmp", PosixFilePermissions.asFileAttribute(ownerPermissions))
            else Files.createTempFile(directory, ".broker-", ".tmp")
        try {
            if (!posix) {
                val view = Files.getFileAttributeView(staged, AclFileAttributeView::class.java, NOFOLLOW_LINKS)
                requireNotNull(view)
                view.acl = listOf(AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(view.owner)
                    .setPermissions(AclEntryPermission.values().toSet()).build())
            }
            Files.writeString(staged, Json.encodeToString(endpoint))
            Files.move(staged, file(app), ATOMIC_MOVE, REPLACE_EXISTING)
        } finally { Files.deleteIfExists(staged) }
    }

    private fun readEndpoint(owner: AuraApp): Endpoint? = runCatching {
        val path = file(owner)
        if (!Files.isDirectory(directory, NOFOLLOW_LINKS) || !Files.isRegularFile(path, NOFOLLOW_LINKS) || Files.size(path) > 512) return null
        val posix = "posix" in path.fileSystem.supportedFileAttributeViews()
        if (posix) {
            if (Files.getPosixFilePermissions(path, NOFOLLOW_LINKS) != ownerPermissions) return null
        } else {
            val acl = Files.getFileAttributeView(path, AclFileAttributeView::class.java, NOFOLLOW_LINKS) ?: return null
            if (acl.acl.any { it.type() == AclEntryType.ALLOW && it.principal() != acl.owner }) return null
        }
        val raw = Files.newInputStream(path, READ, NOFOLLOW_LINKS).use { it.readNBytes(513) }
        if (raw.size > 512) return null
        Json.decodeFromString<Endpoint>(raw.decodeToString()).takeIf {
            it.port in 1..65535 && it.capability.matches(Regex("[a-f0-9]{64}"))
        }
    }.getOrNull()

    @Synchronized
    override fun close() {
        listener?.close()
        listener = null
        if (published != null && readEndpoint(app) == published) runCatching { Files.deleteIfExists(file(app)) }
        published = null
    }

    private fun readLine(reader: BufferedReader, limit: Int): String? {
        val text = StringBuilder()
        repeat(limit) {
            val ch = reader.read()
            if (ch == -1) return null
            if (ch == '\n'.code) return text.toString()
            text.append(ch.toChar())
        }
        return null
    }
}
