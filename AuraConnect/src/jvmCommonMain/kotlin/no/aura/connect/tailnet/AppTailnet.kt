package no.aura.connect.tailnet

import java.io.File
import java.net.URI
import java.net.URL
import java.util.Timer
import kotlin.concurrent.timerTask
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*

/** Controls the same userspace node and loopback protocol as AuraBox's Tailscale helper. */
class AppTailnet(
    private val binary: () -> File?,
    private val directory: File,
    private val read: (String) -> String?,
    private val write: (String, String?) -> Unit,
    private val dns: () -> List<String> = { emptyList() },
    private val deviceType: TailnetDeviceType = TailnetDeviceType.Desktop,
) {
    private data class Route(val process: Process, val home: String, val address: String, val api: String, val ports: Map<Int, String>)
    private val mutex = Mutex()
    @Volatile private var route: Route? = null
    private var lastJoin = 0L
    private var needsLogin = false
    private val _status = MutableStateFlow("Disconnected")
    val status = _status.asStateFlow()
    val available get() = false // Disabled embedded Tailscale in client apps
    val configured get() = false
    val enabled get() = false
    val connectedAddress: String? get() = null

    suspend fun turnOff() = mutex.withLock {
        write("enabled", "false")
        stop()
        _status.value = "Tailscale is disabled."
    }

    data class Reply(val code: Int, val body: String) {
        fun payload(): JsonObject? = runCatching { Json.parseToJsonElement(body).jsonObject }.getOrNull()
        fun joinError(expectedTag: String): String {
            val text = payload()?.get("error")?.let { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
            return when {
                code == 0 -> "Could not reach AuraCore. Trying again automatically."
                code == 429 -> "AuraCore asked to wait before another attempt."
                code == 502 && expectedTag in text && ("not permitted" in text || "invalid" in text) ->
                    "Tailscale rejected $expectedTag. Allow this tag for AuraCore's OAuth client."
                code == 403 -> "AuraCore does not allow this device to join Tailscale."
                code == 409 -> "AuraCore has not enabled built-in Tailscale for this device."
                else -> "AuraCore could not issue a Tailscale key (HTTP $code). Trying again automatically."
            }
        }
    }

    fun dial(home: String, port: Int): String? =
        route?.takeIf { it.home == home.trimEnd('/') && it.process.isAlive }?.ports?.get(port)

    fun api(url: URL): URL? {
        val current = route?.takeIf { it.process.isAlive } ?: return null
        val origin = runCatching { URI(current.home) }.getOrNull() ?: return null
        if (url.protocol != origin.scheme || !url.host.equals(origin.host, true) ||
            (if (url.port < 0) url.defaultPort else url.port) != (if (origin.port < 0) 443 else origin.port) ||
            url.userInfo != null || !url.path.startsWith("/api/")) return null
        return URL(current.api + url.file)
    }

    suspend fun pause() = mutex.withLock {
        stop()
        _status.value = "Disconnected"
    }

    suspend fun networkChanged() = mutex.withLock {
        val current = route ?: return@withLock
        stop()
        start(current.home, current.address, current.ports.keys)
    }

    suspend fun resume(server: String, home: String) = mutex.withLock {
        if (!enabled || read("server") != server || read("home") != home || read("blocked") == "true" || needsLogin) return@withLock
        val address = read("address") ?: return@withLock
        start(home, address, ports(read("ports")))
    }

    suspend fun prepareGuard(home: String, requested: Set<Int>) = mutex.withLock {
        val current = route?.takeIf { it.home == home.trimEnd('/') } ?: return@withLock
        val desired = current.ports.keys + requested.filter { it in 1..65535 }
        if (desired == current.ports.keys) return@withLock
        write("ports", desired.joinToString(","))
        start(current.home, current.address, desired)
    }

    suspend fun refresh(
        server: String,
        home: String,
        security: suspend () -> JsonObject?,
        join: suspend () -> Reply?,
        manual: Boolean = false,
    ) {
        _status.value = "Tailscale is disabled."
    }

    private fun ports(raw: String?) = raw.orEmpty().split(',').mapNotNull(String::toIntOrNull).filter { it in 1..65535 }.toSet()

    private fun stop() {
        route?.process?.destroy()
        route = null
    }

    private suspend fun start(home: String, address: String, ports: Set<Int>, authKey: String = "") {
        val current = route
        if (current != null && current.home == home && current.address == address && current.ports.keys == ports && current.process.isAlive) return
        val executable = binary() ?: return
        stop()
        _status.value = "Connecting"
        var child: Process? = null
        var failure: String? = null
        try {
            route = withContext(Dispatchers.IO) {
                check(directory.mkdirs() || directory.isDirectory)
                val state = File(directory, java.security.MessageDigest.getInstance("SHA-256")
                    .digest(read("server").orEmpty().encodeToByteArray()).joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') })
                check(state.mkdirs() || state.isDirectory)
                val sink = File(if (File.separatorChar == '\\') "NUL" else "/dev/null")
                val process = ProcessBuilder(executable.absolutePath).redirectError(sink).start()
                child = process
                val timeout = Timer(true)
                timeout.schedule(timerTask { process.destroy() }, 65_000)
                try {
                    val config = buildJsonObject {
                        put("ProtocolVersion", 2)
                        put("Address", address)
                        put("AuthKey", authKey)
                        put("StateDir", state.absolutePath)
                        put("Hostname", read("hostname")?.takeIf { it.matches(Regex("[a-z0-9-]{1,63}")) } ?: "auraamp")
                        put("DNS", JsonArray(dns().map(::JsonPrimitive)))
                        put("TCPPorts", JsonArray(ports.map(::JsonPrimitive)))
                    }
                    process.outputStream.write((config.toString() + "\n").encodeToByteArray())
                    process.outputStream.flush()
                    val answer = Json.parseToJsonElement(process.inputStream.bufferedReader().readLine() ?: "{}").jsonObject
                    failure = answer["error"]?.jsonPrimitive?.contentOrNull
                    if (failure == "needs_login") needsLogin = true
                    val reply = parseRoute(answer, ports) ?: return@withContext null
                    Route(process, home, address, reply.first, reply.second)
                } finally {
                    timeout.cancel()
                }
            }
        } catch (cancelled: CancellationException) {
            child?.destroy()
            throw cancelled
        } catch (_: Exception) {
            route = null
        }
        if (route != null) {
            needsLogin = false
            _status.value = "Connected"
        } else {
            child?.destroy()
            if (authKey.isNotBlank() && failure != "approval_required") needsLogin = true
            _status.value = when (failure) {
                "approval_required" -> "Approve this device in the Tailscale admin console."
                "needs_login" -> "Tailscale needs to register this device again."
                else -> "Tailscale could not connect. Trying again automatically."
            }
        }
    }

    companion object {
        internal fun address(raw: String?): String? = runCatching {
            val uri = URI(raw ?: return null)
            val host = uri.host?.lowercase()?.trim('[', ']') ?: return null
            val octets = host.split('.').map { it.toIntOrNull() }
            val permitted = host.endsWith(".ts.net") || host.startsWith("fd7a:115c:a1e0:") ||
                (octets.size == 4 && octets[0] == 100 && octets[1] in 64..127 && octets.all { it in 0..255 })
            raw.takeIf { permitted && uri.scheme in setOf("http", "https") && uri.rawUserInfo == null &&
                uri.rawQuery == null && uri.rawFragment == null && uri.rawPath in listOf("", "/") &&
                (uri.port == -1 || uri.port in 1..65535) }?.trimEnd('/')
        }.getOrNull()

        internal fun parseRoute(answer: JsonObject, expected: Set<Int>): Pair<String, Map<Int, String>>? = runCatching {
            if (answer["version"]?.jsonPrimitive?.intOrNull != 2) return null
            val base = answer["base"]?.jsonPrimitive?.contentOrNull ?: return null
            if (!base.matches(Regex("http://127[.]0[.]0[.]1:[0-9]{1,5}/[a-f0-9]{48}")) || URI(base).port !in 1..65535) return null
            val tcp = answer["tcp_routes"]?.jsonObject.orEmpty().map { (key, value) ->
                val endpoint = value.jsonPrimitive.content
                if (!endpoint.matches(Regex("127[.]0[.]0[.]1:[0-9]{1,5}")) || endpoint.substringAfter(':').toInt() !in 1..65535) return null
                key.toInt() to endpoint
            }.toMap()
            if (tcp.keys != expected) return null
            base to tcp
        }.getOrNull()
    }
}
