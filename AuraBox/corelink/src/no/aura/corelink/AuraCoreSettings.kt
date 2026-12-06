package no.aura.corelink

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Switch
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

internal data class CoreDiscovery(val name: String, val address: String)

internal fun coreDiscovery(packet: String, host: String): CoreDiscovery? {
    if (!packet.startsWith("AURA-HERE|1|")) return null
    val fields = packet.trim().split('|')
    if (fields.size != 6 || fields[4] != "CORE" || fields[2].isBlank()) return null
    val port = fields[5].toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
    val literal = if (':' in host) "[$host]" else host
    return CoreDiscovery(fields[3].ifBlank { "AuraCore" }, "http://$literal:$port")
}

@Composable
internal fun AuraCoreSettings(client: AuraCoreClient, discover: suspend () -> List<CoreDiscovery>, scanQr: (suspend () -> String?)? = null, tailnetAddress: String? = null) {
    val scope = rememberCoroutineScope()
    var address by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var found by remember { mutableStateOf<List<CoreDiscovery>>(emptyList()) }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var replacing by remember { mutableStateOf(false) }
    LaunchedEffect(client.musicSession,client.auraGuardEnabled) {
        if (client.server!=null) {
            if(client.canEnrollAuraGuard && client.auraGuardEnabled) client.ensureAuraGuard()
            val status=client.connectionSecurity()
            if(status is CoreResult.Error) message="Connection details: ${status.description}"
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val server = client.server
        if (message.isNotBlank()) Text(message)
        if (server != null && !replacing) {
            Text("Tilkoblet · ${server.name}")
            Text("Connection: ${client.activeConnection ?: "Checking…"}")
            Text("Local URL: ${client.localAddress ?: server.address}")
            Text("Tailscale URL: ${tailnetAddress ?: client.tailnetAddress ?: "Not configured"}")
            Row {
                TextButton(enabled = !busy, onClick = {
                    busy = true
                    scope.launch {
                        try {
                            val guarded = client.usesGuardedHello
                            message = when (val result = if (guarded) client.connectHello() else client.identity()) {
                                is CoreResult.Ok -> if (guarded) {
                                    "AuraGuard bekreftet tilkoblingen."
                                } else {
                                    val profiles = client.profiles() as? CoreResult.Ok
                                    val count = (profiles?.data?.get("profiles") as? List<*>)?.size
                                    if (count == null) "AuraCore bekreftet tilkoblingen."
                                    else "Tilkobling bekreftet · $count profiler"
                                }
                                is CoreResult.Error -> result.description
                            }
                        } finally { busy = false }
                    }
                }) { Text("Sjekk tilkobling") }
                TextButton(enabled = !busy, onClick = { replacing = true; address = server.address; message = "" }) { Text("Par på nytt") }
                TextButton(enabled = !busy, onClick = {
                    busy = true
                    scope.launch {
                        try {
                            val (localRemoved, serverRemoved) = client.disconnect()
                            message = when {
                                !localRemoved -> "Kunne ikke fjerne tilkoblingen."
                                !serverRemoved -> "Tilkoblingen er fjernet her. AuraCore kunne ikke bekrefte tilbakekalling."
                                else -> "Tilkoblingen er fjernet fra enheten og AuraCore."
                            }
                        } finally { busy = false }
                    }
                }) { Text("Glem tilkobling") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("AuraGuard")
                Switch(checked=client.auraGuardEnabled,enabled=client.canEnrollAuraGuard && !busy && !client.auraGuardBusy,
                    onCheckedChange={ enabled ->
                        busy=true
                        scope.launch {
                            try {
                                message=when(val result=client.setAuraGuardEnabled(enabled)) {
                                    is CoreResult.Error -> result.description
                                    is CoreResult.Ok -> if (enabled) "AuraGuard er aktiv." else "AuraGuard er slått av for denne tilkoblingen."
                                }
                            } finally {busy=false}
                        }
                    })
            }
            Text(when {
                client.auraGuardBusy -> "Aktiverer AuraGuard automatisk …"
                client.auraGuardError != null -> client.auraGuardError!!
                client.auraGuardActive -> "Beskyttet med AuraGuard."
                !client.auraGuardEnabled -> "AuraGuard er av. Tilkoblingen bruker fortsatt HTTPS eller Tailscale."
                !client.canEnrollAuraGuard -> "AuraGuard er ikke tilgjengelig på denne enheten."
                else -> "AuraGuard venter på aktivering."
            })
        } else {
            Text("Opprett en sekssifret paringskode i AuraCore-panelet.")
            if (scanQr != null) TextButton(enabled = !busy, onClick = {
                busy = true
                scope.launch {
                    try {
                        message = "Åpner QR-skanneren …"
                        val raw = scanQr()
                        if (raw == null) message = "Skanning avbrutt."
                        if (raw != null) {
                            val offer = parsePairingQr(raw, kotlin.time.Clock.System.now().toEpochMilliseconds())
                            message = if (offer == null) "QR-koden er ugyldig eller utløpt. Lag en ny i AuraCore."
                            else when (val result = client.pair(offer.address, offer.code, expectedFingerprint = offer.pin, replaceExisting = replacing)) {
                                is CoreResult.Error -> result.description
                                is CoreResult.Ok -> if (client.server?.id == offer.serverId) {
                                    code = ""; replacing = false
                                    "AuraCore er tilkoblet."
                                } else {
                                    client.disconnect()
                                    "Serveridentiteten stemmer ikke med QR-koden."
                                }
                            }
                        }
                    } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                    catch (_: QrCameraPermissionRequired) { message = "Tillat AuraBox å bruke kameraet for å skanne QR-koden." }
                    catch (_: Exception) { message = "Kunne ikke åpne QR-skanneren. Prøv igjen." }
                    finally { busy = false }
                }
            }) { Text("Skann AuraCore QR-kode") }
            TextButton(enabled = !busy, onClick = {
                busy = true
                scope.launch {
                    try {
                        found = discover()
                        message = if (found.isEmpty()) "Fant ingen AuraCore-server. Du kan skrive inn adressen." else ""
                    } finally { busy = false }
                }
            }) { Text("Finn AuraCore") }
            found.forEach { item ->
                TextButton(enabled = !busy, onClick = { address = item.address }) { Text("${item.name} · ${item.address}") }
            }
            OutlinedTextField(address, { address = it.take(512) }, Modifier.fillMaxWidth(), enabled = !busy, singleLine = true,
                label = { Text("AuraCore-adresse") }, placeholder = { Text("http://192.168.1.10:8989") })
            OutlinedTextField(code, { code = it.filter { c -> c in '0'..'9' }.take(6) }, enabled = !busy, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                label = { Text("Sekssifret kode") })
            Row {
                TextButton(enabled = !busy && address.isNotBlank() && code.length == 6, onClick = {
                    busy = true
                    scope.launch {
                        try {
                            message = when (val result = client.pair(address, code, expectedFingerprint = null, replaceExisting = replacing)) {
                                is CoreResult.Ok -> { code = ""; replacing = false; "AuraCore er tilkoblet." }
                                is CoreResult.Error -> result.description
                            }
                        } finally { busy = false }
                    }
                }) { Text(if (busy) "Venter …" else "Par med AuraCore") }
                if (replacing) TextButton(enabled = !busy, onClick = { replacing = false; code = ""; message = "" }) { Text("Avbryt") }
            }
        }
    }
}
