package no.aura.launcher

import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun AuraConnectSettings(amp: AmpConnections) {
    val scope = rememberCoroutineScope()
    var sendTo by remember { mutableStateOf<no.aura.cortex.AuraConnect.PairedDevice?>(null) }
    DisposableEffect(amp) {
        onDispose { if (amp.pairing != null) amp.closePairing() }
    }
    LaunchedEffect(amp.pairing) {
        if (amp.pairing != null) {
            delay(120_000)
            amp.closePairing()
        }
    }
    LaunchedEffect(Unit) {
        while (true) {
            amp.refreshDevices()
            amp.expireArlWindow()
            delay(1500)
        }
    }
    amp.request?.let { phone ->
        Text("Tillat at $phone sender spillelister?")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("Tillat") { amp.decide(true) }
            Pill("Tillat og motta Deezer ARL") { amp.decide(true, receiveArl = true) }
            Pill("Avslå") { amp.decide(false) }
        }
    } ?: amp.pairing?.let { pairing ->
        val link = Uri.parse(pairing.qrData)
        val host = link.getQueryParameter("host")
        val port = link.getQueryParameter("port")
        Text("Åpne AuraConnect på telefonen og velg AuraOS TV. Tast inn ${pairing.code}.")
        if (host != null && port != null) Text("Manuell adresse  $host:$port", color = Color.LightGray)
        amp.sas?.let { Text("Kontrolltall  $it") }
        Pill("Avbryt paring") { amp.closePairing() }
    } ?: Pill("Koble til telefon") { scope.launch { amp.start(showCode = true) } }
    amp.devices.forEach { phone ->
        Text(phone.name, color = Color.LightGray)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("Motta Deezer ARL", primary = amp.credentialDevice == phone.deviceId) { amp.allowArlFrom(phone) }
            if (amp.arlConfigured) Pill("Send Deezer ARL") { sendTo = phone }
            Pill("Fjern enhet") { amp.forget(phone.deviceId) }
        }
    }
    amp.message?.let { Text(it, color = Color.LightGray) }
    sendTo?.let { phone ->
        androidx.compose.material3.AlertDialog(onDismissRequest = { sendTo = null },
            title = { Text("Send Deezer ARL til ${phone.name}?") },
            text = { Text("Koden gir tilgang til Deezer-kontoen din.") },
            confirmButton = { Pill("Send") { amp.sendArlTo(phone); sendTo = null } },
            dismissButton = { Pill("Avbryt") { sendTo = null } })
    }
}

@Composable
internal fun DeezerArlSettings(amp: AmpConnections) {
    var editing by remember { mutableStateOf(false) }
    var token by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    Text(if (amp.arlConfigured) "ARL lagret · Eclipse" else "Ingen Deezer ARL lagret", color = Color.LightGray)
    if (editing) {
        SecretConnectionField("Deezer ARL", token, { token = it.take(256) })
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("Lagre") {
                if (amp.saveArl(token)) { token = ""; editing = false; message = null }
                else message = "Sjekk at ARL-koden er komplett."
            }
            Pill("Avbryt") { token = ""; editing = false; message = null }
        }
    } else {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill(if (amp.arlConfigured) "Bytt ARL" else "Legg inn ARL") { editing = true }
            if (amp.arlConfigured) Pill("Fjern ARL") { amp.clearArl(); message = null }
        }
    }
    message?.let { Text(it, color = Color.LightGray) }
}

@Composable
internal fun SecretConnectionField(label: String, value: String, change: (String) -> Unit) {
    TvSettingsField(label, value, change, secret = true)
}
