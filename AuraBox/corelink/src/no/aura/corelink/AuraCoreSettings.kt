package no.aura.corelink

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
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
internal fun AuraCoreSettings(client: AuraCoreClient, discover: suspend () -> List<CoreDiscovery>) {
    val scope = rememberCoroutineScope()
    var address by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var found by remember { mutableStateOf<List<CoreDiscovery>>(emptyList()) }
    var message by remember { mutableStateOf("") }
    var fingerprint by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var replacing by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val server = client.server
        if (server != null && !replacing) {
            Text("Tilkoblet · ${server.name}")
            Text(server.address)
            Row {
                TextButton(enabled = !busy, onClick = {
                    busy = true
                    scope.launch {
                        try {
                            message = when (val result = client.identity()) {
                                is CoreResult.Ok -> {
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
                    message = if (client.forget()) "Tilkoblingen er fjernet fra denne enheten." else "Kunne ikke fjerne tilkoblingen."
                }) { Text("Glem tilkobling") }
            }
        } else {
            Text("Opprett en sekssifret paringskode i AuraCore-panelet.")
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
            if (client.supportsServerFingerprint) {
                OutlinedTextField(fingerprint, { fingerprint = it.trim().take(44) }, Modifier.fillMaxWidth(),
                    enabled = !busy, singleLine = true,
                    label = { Text("AuraCores nøkkel") },
                    supportingText = { Text("Kopier nøkkelen fra AuraCore-panelet for en lokal server med eget sertifikat.") })
            }
            Row {
                TextButton(enabled = !busy && address.isNotBlank() && code.length == 6, onClick = {
                    busy = true
                    scope.launch {
                        try {
                            message = when (val result = client.pair(address, code, expectedFingerprint = fingerprint.takeIf { it.isNotEmpty() })) {
                                is CoreResult.Ok -> { code = ""; fingerprint = ""; replacing = false; "AuraCore er tilkoblet." }
                                is CoreResult.Error -> result.description
                            }
                        } finally { busy = false }
                    }
                }) { Text(if (busy) "Venter …" else "Par med AuraCore") }
                if (replacing) TextButton(enabled = !busy, onClick = { replacing = false; code = ""; fingerprint = ""; message = "" }) { Text("Avbryt") }
            }
        }
        if (message.isNotBlank()) Text(message)
    }
}
