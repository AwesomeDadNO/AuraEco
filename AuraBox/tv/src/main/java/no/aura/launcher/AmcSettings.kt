package no.aura.launcher

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

@Composable
internal fun AmcConnectionSettings(amc: AmcConnection) {
    val scope = rememberCoroutineScope()
    var address by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var editing by remember(amc.connected) { mutableStateOf(!amc.connected) }

    if (amc.connected && !editing) {
        Text("Tilkoblet ${amc.serverName ?: "AuraMusic Companion"}", color = Color.LightGray)
        Text("${amc.tracks.size} spor tilgjengelig på serveren", color = Color.LightGray)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("Oppdater bibliotek") { scope.launch { amc.refresh() } }
            Pill("Bytt server") { editing = true }
            Pill("Koble fra") { amc.disconnect(); editing = true }
        }
    } else {
        Text("Finn AMC på hjemmenettet, eller skriv inn adressen som vises på AMC-siden.", color = Color.LightGray)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill(if (amc.busy) "Søker …" else "Finn server") { if (!amc.busy) scope.launch { amc.discover() } }
        }
        amc.servers.forEach { server ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Column(Modifier.weight(1f)) {
                    Text(server.name)
                    Text(server.baseUrl, color = Color.LightGray)
                }
                Pill("Velg") { address = server.baseUrl }
            }
        }
        TvSettingsField("AMC-adresse", address, { address = it.take(180) })
        TvSettingsField("Sekssifret koblingskode", code, { code = it.filter(Char::isDigit).take(6) }, secret = true)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill(if (amc.busy) "Kobler til …" else "Koble til AMC", primary = true) {
                if (!amc.busy) scope.launch { if (amc.pair(address, code)) editing = false }
            }
            if (amc.connected) Pill("Avbryt") { editing = false }
        }
    }
    amc.message?.let { Text(it, color = Color.LightGray) }
}
