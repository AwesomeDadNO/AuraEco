package no.aura.box.desktop

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.OutlinedTextField
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import no.aura.compat.JSONObject
import no.aura.cortex.AuraGuard
import java.io.File
import java.net.URI

internal class DesktopTailnet(dataDir: File, private val vault: AuraGuard.SecureStorage) {
    private val lock = Mutex()
    private val state = File(dataDir, "tailscale")
    private val helper = System.getProperty("compose.application.resources.dir")?.let { File(it, "aurabox-tailscale") }
    private var process: Process? = null
    private data class Route(val address: String, val base: String)
    @Volatile private var connected: Route? = null
    private var status by mutableStateOf("")

    fun route(base: String): String? = connected?.takeIf { it.address.equals(base.trimEnd('/'), ignoreCase = true) }?.base

    suspend fun start() = lock.withLock {
        val resource = helper?.takeIf(File::isFile) ?: return@withLock
        if (process?.isAlive == true) return@withLock
        val address = vault.get("address") ?: return@withLock
        val key = vault.get("auth-key").orEmpty()
        status = "Connecting to Tailscale …"
        val result = withContext(Dispatchers.IO) {
            runCatching {
                state.mkdirs()
                // jpackage stores application resources without their executable bit.
                val binary = File(state, "aurabox-tailscale")
                val staged = File.createTempFile("aurabox-tailscale-", ".tmp", state)
                try {
                    resource.copyTo(staged, overwrite = true)
                    check(staged.setExecutable(true, true))
                    java.nio.file.Files.move(staged.toPath(), binary.toPath(),
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                } finally { staged.delete() }
                val child = ProcessBuilder(binary.absolutePath).redirectError(ProcessBuilder.Redirect.DISCARD).start()
                child.outputStream.write(JSONObject().put("Address", address).put("AuthKey", key)
                    .put("StateDir", state.absolutePath).toString().plus("\n").encodeToByteArray())
                child.outputStream.flush()
                val base = child.inputStream.bufferedReader().readLine()?.takeIf {
                    it.matches(Regex("http://127[.]0[.]0[.]1:[0-9]{1,5}/[a-f0-9]{48}"))
                }
                if (base == null) { child.destroy(); null } else child to Route(address, base)
            }.getOrNull()
        }
        if (result != null) {
            process = result.first
            connected = result.second
            vault.remove("auth-key")
            status = "Connected to Tailscale. Pair AuraCore using $address."
        } else status = "Tailscale could not connect. Check the auth key and tailnet address."
    }

    private suspend fun stop() = lock.withLock {
        connected = null
        process?.destroy()
        process = null
    }

    fun invite(): String? = vault.get("address")?.let { address ->
        JSONObject().put("address", address).put("enrollment", vault.get("enrollment-key")).toString()
    }

    suspend fun acceptInvite(raw: String): Boolean {
        val invite = runCatching { JSONObject(raw) }.getOrNull() ?: return false
        val address = invite.optString("address").trimEnd('/')
        val url = runCatching { URI(address) }.getOrNull() ?: return false
        val key = invite.optString("enrollment")
        if (url.scheme != "https" || url.host.isNullOrBlank() || !url.rawPath.isNullOrEmpty() ||
            url.rawUserInfo != null || url.rawQuery != null || url.rawFragment != null ||
            (key.isNotEmpty() && !key.matches(Regex("tskey-auth-[a-zA-Z0-9_-]{8,240}")))) return false
        if (route(address) != null) return true
        stop()
        vault.put("address", address)
        if (key.isNotEmpty()) vault.put("auth-key", key)
        start()
        if (route(address) == null) vault.remove("auth-key")
        return route(address) != null
    }

    @Composable
    fun Settings() {
        if (helper?.isFile != true) return
        val scope = rememberCoroutineScope()
        var address by remember { mutableStateOf(vault.get("address").orEmpty()) }
        var key by remember { mutableStateOf("") }
        var busy by remember { mutableStateOf(false) }
        var allowEnrollment by remember { mutableStateOf(vault.get("enrollment-key") != null) }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Tailscale")
            OutlinedTextField(address, { address = it.take(255) }, singleLine = true,
                label = { Text("AuraCore tailnet HTTPS address") })
            OutlinedTextField(key, { key = it.take(255) }, singleLine = true,
                visualTransformation = PasswordVisualTransformation(), label = { Text("Tailscale device registration key") },
                placeholder = { Text("tskey-auth-…") },
                supportingText = { Text("Tailscale Admin Console → Settings → Keys → Generate auth key. Use a tskey-auth- key.") })
            Row {
                Checkbox(checked = allowEnrollment, onCheckedChange = {
                    allowEnrollment = it
                    if (!it) vault.remove("enrollment-key")
                })
                Text("Use this reusable key for approved device setup")
            }
            TextButton(enabled = !busy, onClick = {
                val clean = address.trim().trimEnd('/')
                val url = runCatching { URI(clean) }.getOrNull()
                if (url?.scheme != "https" || url.host.isNullOrBlank() || !url.rawPath.isNullOrEmpty() ||
                    url.rawUserInfo != null || url.rawQuery != null || url.rawFragment != null ||
                    (key.isNotBlank() && !key.startsWith("tskey-auth-"))) {
                    status = "Enter the AuraCore HTTPS address and a device registration key starting with tskey-auth-."
                    return@TextButton
                }
                busy = true
                scope.launch {
                    try {
                        stop()
                        vault.put("address", clean)
                        if (key.isNotBlank()) {
                            vault.put("auth-key", key.trim())
                            if (allowEnrollment) vault.put("enrollment-key", key.trim())
                        }
                        key = ""
                        start()
                    } finally { busy = false }
                }
            }) { Text("Connect Tailscale") }
            if (status.isNotBlank()) Text(status)
        }
    }
}
