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
) {
    private data class Route(val process: Process, val home: String, val address: String, val api: String, val ports: Map<Int, String>)
    private val mutex = Mutex()
    @Volatile private var route: Route? = null
    private var lastJoin = 0L
    private var needsLogin = false
    private val _status = MutableStateFlow("Disconnected")
    val status = _status.asStateFlow()
    val available get() = binary() != null
    val configured get() = read("address") != null
    val enabled get() = read("enabled") != "false"
    val connectedAddress get() = route?.takeIf { it.process.isAlive }?.address

    suspend fun turnOff() = mutex.withLock {
        write("enabled", "false")
        stop()
        _status.value = "Tailscale is off."
    }

    data class Reply(val code: Int, val body: String) {
        fun payload(): JsonObject? = runCatching { Json.parseToJsonElement(body).jsonObject }.getOrNull()
        fun joinError(): String {
            val text = payload()?.get("error")?.let { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
            return when {
                code == 0 -> "Could not reach AuraCore. Trying again automatically."
                code == 429 -> "AuraCore asked to wait before another attempt."
                code == 502 && "tag:auraamp" in text && ("not permitted" in text || "invalid" in text) ->
                    "Tailscale rejected tag:auraamp. Allow this tag for AuraCore's OAuth client."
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
        if (!available || server.isBlank() || !home.startsWith("https://")) return
        if (manual) mutex.withLock { write("enabled", null) }
        if (!enabled) return
        resume(server, home)
        val info = security()
        mutex.withLock {
            if (!enabled) return@withLock
            if (info == null) {
                if (connectedAddress == null) _status.value = "Could not reach AuraCore. Trying again automatically."
                return@withLock
            }
            if (info["tailscale_blocked"]?.jsonPrimitive?.booleanOrNull == true) {
                stop()
                write("blocked", "true")
                _status.value = "Blocked by AuraCore"
                return@withLock
            }
            write("blocked", null)
            val address = address(info["tailscale_url"]?.jsonPrimitive?.contentOrNull)
            if (address == null) {
                if (connectedAddress == null) _status.value = "AuraCore is not advertising a Tailscale address."
                return@withLock
            }
            val guardPorts = setOfNotNull(
                info["guard_device_port"]?.jsonPrimitive?.intOrNull,
                info["guard_pairing_port"]?.jsonPrimitive?.intOrNull,
            ).filterTo(mutableSetOf()) { it in 1..65535 }
            if (read("server") != server || read("home") != home || needsLogin) {
                if (info["tailscale_available"]?.jsonPrimitive?.booleanOrNull != true) {
                    _status.value = "Built-in Tailscale is not configured in AuraCore."
                    return@withLock
                }
                val now = System.nanoTime()
                if (!manual && lastJoin != 0L && now - lastJoin < 30_000_000_000L) return@withLock
                _status.value = "Connecting"
                lastJoin = now
                val reply = join() ?: Reply(0, "")
                if (reply.code !in 200..299) {
                    _status.value = reply.joinError()
                    return@withLock
                }
                val offer = reply.payload() ?: run {
                    _status.value = "AuraCore sent an invalid Tailscale response."
                    return@withLock
                }
                val target = address(offer["address"]?.jsonPrimitive?.contentOrNull) ?: run {
                    _status.value = "AuraCore sent an invalid Tailscale address."
                    return@withLock
                }
                val key = offer["auth_key"]?.jsonPrimitive?.contentOrNull
                    ?.takeIf { it.matches(Regex("tskey-auth-[A-Za-z0-9_-]{8,240}")) }
                if (key == null || offer["tag"]?.jsonPrimitive?.contentOrNull != "tag:auraamp") {
                    _status.value = "AuraCore did not issue an AuraAmp Tailscale key."
                    return@withLock
                }
                val hostname = offer["hostname"]?.jsonPrimitive?.contentOrNull.orEmpty()
                write("server", server)
                write("home", home)
                write("address", target)
                write("ports", guardPorts.joinToString(","))
                write("hostname", hostname)
                start(home, target, guardPorts, key)
            } else {
                write("address", address)
                val desired = guardPorts + ports(read("ports"))
                write("ports", desired.joinToString(","))
                start(home, address, desired)
            }
        }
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
