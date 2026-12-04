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
    private var process: Process? = null
    private class Route(val address: String, val home: String?, val base: String)
    @Volatile private var connected: Route? = null
    private var connectedState by mutableStateOf<String?>(null)
    private var status by mutableStateOf("")

    override val available get() = binary() != null
    override val connectedAddress get() = connectedState
    override val configured get() = vault.get("address") != null

    override fun route(base: String): String? = connected?.takeIf {
        val b = base.trimEnd('/')
        b.equals(it.address, ignoreCase = true) || (it.home != null && b.equals(it.home, ignoreCase = true))
    }?.base

    override suspend fun start() = lock.withLock {
        if (process?.isAlive == true) return@withLock
        val exe = withContext(Dispatchers.IO) { binary() } ?: return@withLock
        val address = vault.get("address") ?: return@withLock
        val key = vault.get("auth-key").orEmpty()
        status = t("Connecting to Tailscale …")
        val result: Pair<Process, Route>? = withContext(Dispatchers.IO) {
            runCatching<Pair<Process, Route>?> {
                stateDir.mkdirs()
                // Redirect.DISCARD is Java 9+, which Android does not have.
                val nowhere = File(if (File.separatorChar == '\\') "NUL" else "/dev/null")
                val child = ProcessBuilder(exe.absolutePath).redirectError(ProcessBuilder.Redirect.to(nowhere)).start()
                val config = JSONObject().put("Address", address).put("AuthKey", key)
                    .put("StateDir", stateDir.absolutePath).put("Hostname", vault.get("hostname") ?: hostname)
                    .put("DNS", no.aura.compat.JSONArray().apply { dns().forEach { put(it) } })
                child.outputStream.write((config.toString() + "\n").encodeToByteArray())
                child.outputStream.flush()
                val base = child.inputStream.bufferedReader().readLine()?.takeIf {
                    it.matches(Regex("http://127[.]0[.]0[.]1:[0-9]{1,5}/[a-f0-9]{48}"))
                }
                if (base == null) { child.destroy(); null } else child to Route(address, vault.get("home"), base)
            }.getOrNull()
        }
        if (result != null) {
            process = result.first
            connected = result.second
            connectedState = address
            vault.remove("auth-key")
            status = ""
        } else {
            status = t("Tailscale could not connect.")
        }
    }

    private suspend fun stop() = lock.withLock {
        connected = null
        connectedState = null
        process?.destroy()
        process = null
    }

    override suspend fun join(address: String, authKey: String, homeBase: String?, hostname: String?): Boolean {
        val clean = validAddress(address) ?: return false
        if (!authKey.matches(Regex("tskey-auth-[a-zA-Z0-9_-]{8,240}"))) return false
        stop()
        vault.put("address", clean)
        hostname?.takeIf { it.matches(Regex("[a-z0-9-]{1,63}")) }?.let { vault.put("hostname", it) }
        vault.put("auth-key", authKey)
        if (homeBase != null) vault.put("home", homeBase.trimEnd('/')) else vault.remove("home")
        start()
        if (connected == null) vault.remove("auth-key")
        return connected != null
    }

    override suspend fun forget() {
        stop()
        listOf("address", "auth-key", "home", "enrollment-key", "hostname").forEach(vault::remove)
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
