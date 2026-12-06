package no.aura.box.jvm

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import no.aura.box.t
import no.aura.box.ui.Pill
import no.aura.compat.JSONObject
import no.aura.connect.storage.SecureStorage
import java.io.File
import java.net.URI

/**
 * Runs the built-in Tailscale helper ([binary]) as a child process. It reads one JSON line (address, one-time
 * key, state folder, device name, DNS servers) and answers with a loopback URL that forwards AuraCore's API
 * over the tailnet. The key is used once and then forgotten; the helper's state folder keeps the device's identity.
 */
class TailnetHelper(
    private val binary: () -> File?,
    private val stateDir: File,
    private val vault: SecureStorage,
    private val hostname: String,
    private val dns: () -> List<String> = { emptyList() },
) : TailnetLink {
    private val lock = Mutex()
    private val joining = Mutex()
    private var process: Process? = null
    private class Route(val address: String, val home: String?, val base: String, val tcp: Map<Int, String> = emptyMap())
    @Volatile private var connected: Route? = null
    private var connectedState by mutableStateOf<String?>(null)
    private var status by mutableStateOf("")

    private var needsLogin = false
    override val requiresEnrollment get() = !configured || needsLogin
    override val available get() = binary() != null
    override val connectedAddress get() = connectedState.takeIf { process?.isAlive == true }
    override val savedAddress get() = vault.get("address")
    override val connectionStatus get() = status
    override val configured get() = vault.get("address") != null

    private fun matched(base: String): Route? = connected?.takeIf {
        process?.isAlive == true && (base.trimEnd('/').equals(it.address, ignoreCase = true) || base.trimEnd('/').equals(it.home, ignoreCase = true))
    }
    override fun route(base: String): String? = matched(base)?.base
    override fun guardRoute(base: String, port: Int): String? {
        matched(base)?.let { return it.tcp[port] }
        val route=connected?.takeIf { process?.isAlive==true } ?: return null
        val origin=runCatching {URI(base)}.getOrNull() ?: return null
        val home=runCatching {URI(route.home ?: return null)}.getOrNull() ?: return null
        // Legacy home mappings used HTTP; TLS still authenticates the original HTTPS name and pin.
        return route.tcp[port].takeIf {origin.scheme=="https" && home.scheme=="http" && origin.host!=null && origin.host.equals(home.host,true)}
    }
    private fun guardPorts(): Set<Int> = vault.get("guard-ports").orEmpty().split(',').mapNotNull(String::toIntOrNull).toSet()
    override suspend fun setGuardPorts(ports: Set<Int>): Boolean {
        if (ports.size > 4 || ports.any { it !in 1..65535 || it == 80 || it == 443 }) return false
        if (ports == guardPorts()) return true
        vault.put("guard-ports", ports.sorted().joinToString(","))
        if (configured) { stop(); start() }
        return true
    }
    override suspend fun updateAddress(address: String): Boolean = lock.withLock {
        val previous=vault.get("address") ?: return@withLock false
        val next=address.trimEnd('/')
        if(previous.trimEnd('/')==next) return@withLock true
        val old=runCatching { URI(previous) }.getOrNull() ?: return@withLock false
        val uri=runCatching { URI(next) }.getOrNull() ?: return@withLock false
        if(uri.scheme !in setOf("http","https") || uri.host==null || !uri.host.equals(old.host,true) || uri.rawUserInfo!=null || uri.rawQuery!=null || uri.rawFragment!=null || uri.rawPath.orEmpty().isNotEmpty()) return@withLock false
        val child=process
        if(child?.isAlive==true) {
            try { withContext(Dispatchers.IO) {
                child.outputStream.write((JSONObject().put("Address",next).toString()+"\n").encodeToByteArray())
                child.outputStream.flush()
            } } catch(cancelled:kotlinx.coroutines.CancellationException) {throw cancelled} catch(_:Exception) {return@withLock false}
        }
        vault.put("address",next)
        connected?.let { connected=Route(next,it.home,it.base,it.tcp) }
        if(connectedState!=null) connectedState=next
        true
    }
    override suspend fun pause() { stop() }
    override suspend fun networkChanged() = joining.withLock {
        if (!configured || needsLogin) return@withLock
        println("AuraTailnet underlying network changed; reconnecting saved identity")
        stop()
        start()
    }

    override suspend fun start() = lock.withLock {
        if (process?.isAlive == true) return@withLock
        val exe = withContext(Dispatchers.IO) { binary() } ?: return@withLock
        val address = vault.get("address") ?: return@withLock
        val key = vault.get("auth-key").orEmpty()
        status = t("Connecting to Tailscale …")
        var candidate: Process? = null
        var startupError: String? = null
        val result: Pair<Process, Route>? = try { withContext(Dispatchers.IO) {
            runCatching<Pair<Process, Route>?> {
                stateDir.mkdirs()
                // Redirect.DISCARD is Java 9+, which Android does not have.
                val nowhere = File(if (File.separatorChar == '\\') "NUL" else "/dev/null")
                val child = ProcessBuilder(exe.absolutePath).redirectError(ProcessBuilder.Redirect.to(nowhere)).start()
                candidate=child
                val timeout=java.util.Timer(true)
                timeout.schedule(object:java.util.TimerTask(){override fun run(){child.destroy()}},65_000)
                try {
                val ports = guardPorts()
                val config = JSONObject().put("ProtocolVersion", 2).put("TCPPorts", no.aura.compat.JSONArray().apply { ports.forEach { put(it) } }).put("Address", address).put("AuthKey", key)
                    .put("StateDir", stateDir.absolutePath).put("Hostname", vault.get("hostname") ?: hostname)
                    .put("DNS", no.aura.compat.JSONArray().apply { dns().forEach { put(it) } })
                child.outputStream.write((config.toString() + "\n").encodeToByteArray())
                child.outputStream.flush()
                val answer = child.inputStream.bufferedReader().readLine()
                val document = answer?.takeIf { it.startsWith("{") }?.let { JSONObject(it) }
                if(document?.has("error")==true) {
                    val detail=document.optString("detail").take(500).replace(Regex("tskey-[A-Za-z0-9_-]+"),"[redacted]")
                    println("AuraTailnet startup ${document.optString("error")}: $detail")
                }
                needsLogin=document?.optString("error")=="needs_login"
                startupError=when(document?.optString("error")) {
                    "needs_login" -> t("Tailscale needs to register this device again through AuraCore.")
                    "approval_required" -> t("This device needs approval in the Tailscale admin console.")
                    "join_timeout" -> t("Tailscale timed out while joining. The saved connection will be retried.")
                    "join_failed" -> t("Tailscale could not authenticate or reach its network. The saved connection will be retried.")
                    else -> null
                }
                val base = (document?.optString("base") ?: answer)?.takeIf {
                    it.matches(Regex("http://127[.]0[.]0[.]1:[0-9]{1,5}/[a-f0-9]{48}"))
                }
                val tcp = mutableMapOf<Int,String>()
                var valid = document == null || document.optInt("version") == 2
                document?.optJSONObject("tcp_routes")?.let { routes ->
                    routes.keys().forEach { key ->
                        val port = key.toIntOrNull()
                        val target = routes.optString(key)
                        val localPort = target.substringAfterLast(':').toIntOrNull()
                        if (port !in ports || !target.matches(Regex("127[.]0[.]0[.]1:[0-9]{1,5}")) || localPort !in 1..65535) valid = false
                        else tcp[port!!] = target
                    }
                }
                if (document != null && tcp.keys != ports) valid = false
                if (base == null || !valid) { child.destroy(); null } else child to Route(address, vault.get("home"), base, tcp)
                } finally {timeout.cancel()}

            }.getOrNull()
        }
        } catch (cancelled: kotlinx.coroutines.CancellationException) { candidate?.destroy(); throw cancelled }
        if (result != null) {
            needsLogin=false
            process = result.first
            connected = result.second
            connectedState = address
            vault.remove("auth-key")
            status = ""
        } else {
            candidate?.destroy()
            connected=null;connectedState=null
            status = startupError ?: t("Tailscale could not connect. The saved connection will be retried.")
        }
    }

    private suspend fun stop() = lock.withLock {
        connected = null
        connectedState = null
        process?.destroy()
        process = null
    }

    override suspend fun join(address: String, authKey: String, homeBase: String?, hostname: String?): Boolean = joining.withLock {
        val clean = validAddress(address) ?: return@withLock false
        if (!authKey.matches(Regex("tskey-auth-[a-zA-Z0-9_-]{8,240}"))) return@withLock false
        if (matched(clean)!=null) return@withLock true
        stop()
        vault.put("address", clean)
        hostname?.takeIf { it.matches(Regex("[a-z0-9-]{1,63}")) }?.let { vault.put("hostname", it) }
        needsLogin=false
        vault.put("auth-key", authKey)
        if (homeBase != null) vault.put("home", homeBase.trimEnd('/')) else vault.remove("home")
        start()
        connected != null
    }

    override suspend fun forget() {
        stop()
        listOf("address", "auth-key", "home", "enrollment-key", "hostname", "guard-ports").forEach(vault::remove)
        withContext(Dispatchers.IO) { stateDir.deleteRecursively() }
        status = ""
    }

    override fun invite(): String? = vault.get("address")?.let { address ->
        JSONObject().put("address", address).put("enrollment", vault.get("enrollment-key")).toString()
    }

    override suspend fun acceptInvite(raw: String): Boolean {
        val invite = runCatching { JSONObject(raw) }.getOrNull() ?: return false
        val address = validAddress(invite.optString("address")) ?: return false
        val key = invite.optString("enrollment")
        if (route(address) != null) return true
        if (key.isEmpty()) return false
        return join(address, key, vault.get("home"))
    }

    /** AuraCore's tailnet address: https://….ts.net or a Tailscale IP, without path, query or credentials. */
    private fun validAddress(raw: String): String? {
        val clean = raw.trim().trimEnd('/')
        val url = runCatching { URI(clean) }.getOrNull() ?: return null
        val host = url.host ?: return null
        val tailnetHost = host.endsWith(".ts.net") || host.startsWith("100.")
        if (url.scheme !in setOf("https", "http") || !tailnetHost || !url.rawPath.isNullOrEmpty() ||
            url.rawUserInfo != null || url.rawQuery != null || url.rawFragment != null) return null
        return clean
    }

    @Composable
    override fun Settings(paired: Boolean, viaCore: suspend () -> String?) {
        if (!available) return
        val scope = rememberCoroutineScope()
        var busy by remember { mutableStateOf(false) }
        var message by remember { mutableStateOf<String?>(null) }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(t("Built-in Tailscale"), fontSize = 17.sp)
            val address = connectedState
            Text(
                when {
                    address != null -> t("Connected. AuraCore is reachable from anywhere through %s.", address.substringAfter("://"))
                    configured -> status.ifBlank { t("Not connected.") }
                    paired -> t("Reach AuraCore away from home without the Tailscale app.")
                    else -> t("Pair with AuraCore first.")
                }, color = Color.LightGray, fontSize = 14.sp,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (address == null && paired) Pill(t(if (busy) "Connecting …" else "Connect through AuraCore"), primary = !busy) {
                    if (busy) return@Pill
                    busy = true
                    message = null
                    scope.launch {
                        try { message = viaCore() } finally { busy = false }
                    }
                }
                if (address == null && configured && !busy) Pill(t("Try again")) { scope.launch { start() } }
                if (configured) Pill(t("Turn off")) { scope.launch { forget(); message = null } }
            }
            message?.let { Text(it, color = Color.LightGray, fontSize = 13.sp) }
        }
    }
}
