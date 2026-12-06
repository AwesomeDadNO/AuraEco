package no.aura.box.jvm

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.material3.Switch
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant
import no.aura.box.ui.Pill
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import no.aura.box.AuraBackupProfile
import no.aura.box.t

@Composable
internal fun LocalProfileSyncSettings(amp: BoxConnections) {
    val platform = no.aura.box.LocalPlatform.current
    if (!platform.hasLocalNetworkAccess) {
        SyncPanel {
            Text(t("AuraSync needs access to your local network to find nearby devices."), color = SyncMuted)
            Pill(t("Allow local network access"), onClick = platform::requestLocalNetworkAccess)
        }
        return
    }
    val sync = amp.localProfileSync
    val scope = rememberCoroutineScope()
    var selection by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var sharingConnections by remember { mutableStateOf(false) }
    var shareSimkl by remember { mutableStateOf<String?>(null) }
    var manualBusy by remember { mutableStateOf(false) }
    var showPairingTools by remember { mutableStateOf(false) }
    var expandedDevice by remember { mutableStateOf<String?>(null) }
    var disconnect by remember { mutableStateOf<Pair<String, AuraBackupProfile>?>(null) }
    var removeDevice by remember { mutableStateOf<Pair<String, String>?>(null) }
    var manual by remember { mutableStateOf(false) }
    var address by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    LaunchedEffect(amp) { amp.start(showCode = false) }
    DisposableEffect(amp) { onDispose { if (amp.pairing != null) amp.closePairing() } }
    LaunchedEffect(amp.pairing) {
        if (amp.pairing != null) {
            kotlinx.coroutines.delay(120_000)
            amp.closePairing()
        }
    }
    val rows = sync.profiles?.rows?.invoke().orEmpty()
    val devices = amp.localSyncDevices

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        SyncPanel {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(t("Local profile sync"), fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
                    Text(t("Shares profile changes over your local network."), color = SyncMuted, fontSize = 13.sp)
                }
                Switch(checked = sync.enabled, onCheckedChange = sync::enable)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SyncTime(t("Last automatic sync"), sync.lastAutomaticSync)
                SyncTime(t("Last manual sync"), sync.lastManualSync)
            }
            if (sync.enabled) Pill(t(if (manualBusy) "Syncing …" else "Sync now"), primary = true) {
                if (!manualBusy) scope.launch {
                    manualBusy = true
                    try { amp.start(showCode = false); amp.pollLocalProfiles(manual = true) } finally { manualBusy = false }
                }
            }
            sync.status?.let { Text(it, color = SyncMuted, fontSize = 13.sp) }
        }

        if (sync.enabled || devices.isNotEmpty()) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(t("Devices"), fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                if (sync.enabled) Pill(t(if (showPairingTools) "Close" else "Pair Device")) {
                    showPairingTools = !showPairingTools
                    if (showPairingTools) scope.launch { amp.start(showCode = true); amp.scanNearby() }
                    else amp.closePairing()
                }
            }
            if (sync.enabled && showPairingTools) SyncPanel {
                amp.pairing?.let { session ->
                    val uri = runCatching { no.aura.compat.URI(session.qrData) }.getOrNull()
                    val values = uri?.rawQuery.orEmpty().split('&').associate { it.substringBefore('=') to it.substringAfter('=', "") }
                    Text(session.code, fontSize = 26.sp, fontWeight = FontWeight.Bold, color = Color(0xFFFF7A26))
                    if (values["host"] != null && values["port"] != null) {
                        Text(t("Local address: %s", "${values["host"]}:${values["port"]}"), color = SyncMuted)
                    }
                }
                if (amp.nearby.isNotEmpty()) {
                    Text(t("Nearby devices"), fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                }
                amp.nearby.forEach { device ->
                    val isTarget = amp.requestedPairTarget?.deviceId == device.deviceId
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(device.name, fontWeight = FontWeight.SemiBold)
                            Text("${device.endpoint.host}:${device.endpoint.port}", color = SyncMuted, fontSize = 12.sp)
                        }
                        Pill(t(if (isTarget) "Send code again" else "Connect"), primary = !isTarget) {
                            code = ""
                            amp.requestPairingOn(device)
                        }
                    }
                    if (isTarget) {
                        Column(Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(t("Enter the 6-digit code shown on %s.", device.name), color = Color(0xFFFF7A26), fontSize = 13.sp)
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                OutlinedTextField(
                                    value = code,
                                    onValueChange = { code = it.filter { digit -> digit in '0'..'9' }.take(6) },
                                    label = { Text(t("Pairing code")) },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f),
                                )
                                Pill(t(if (amp.pairingWith != null) "Pairing …" else "Link"), primary = true) {
                                    if (code.length == 6 && amp.pairingWith == null) {
                                        amp.pairWith(device, code)
                                    }
                                }
                            }
                        }
                    }
                }
                Pill(t("Enter address and code")) { manual = true }
                amp.message?.let { Text(it, color = SyncMuted) }
            }
            if (devices.isEmpty()) Text(t("No paired devices yet."), color = SyncMuted)
            devices.forEach { device ->
                val linked = sync.linkedProfiles(device.deviceId, rows)
                val expanded = expandedDevice == device.deviceId
                SyncPanel {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(device.name, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                            Text(linked.joinToString(", ") { it.name }.ifBlank { t("Paired") }, color = SyncMuted, fontSize = 13.sp)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Pill(t("Transfer")) {
                                scope.launch {
                                    busy = true
                                    try {
                                        val snap = amp.syncModule.pullSnapshot(device.deviceId)
                                        if (snap != null) amp.syncModule.applySnapshotLocally(snap)
                                        amp.pollLocalProfiles(manual = true)
                                    } finally { busy = false }
                                }
                            }
                            TextButton(onClick = { removeDevice = device.deviceId to device.name }) { Text(t("Remove")) }
                        }
                    }
                }
            }
        }
    }

    removeDevice?.let { (id, name) ->
        AlertDialog(
            onDismissRequest = { removeDevice = null },
            title = { Text(t("Remove %s?", name)) },
            text = { Text(t("This removes the pairing and stops sync. Profiles stay on both devices.")) },
            confirmButton = { TextButton(onClick = {
                removeDevice = null
                if (expandedDevice == id) expandedDevice = null
                amp.forget(id)
            }) { Text(t("Remove device")) } },
            dismissButton = { TextButton(onClick = { removeDevice = null }) { Text(t("Cancel")) } },
        )
    }

    disconnect?.let { (device, profile) ->
        AlertDialog(onDismissRequest = { disconnect = null }, title = { Text(t("Stop syncing %s?", profile.name)) },
            text = { Text(t("The profile stays on both devices.")) },
            confirmButton = { TextButton(onClick = { sync.disconnect(device, profile.id); disconnect = null }) { Text(t("Stop syncing")) } },
            dismissButton = { TextButton(onClick = { disconnect = null }) { Text(t("Cancel")) } })
    }

    shareSimkl?.let { device ->
        AlertDialog(onDismissRequest = { shareSimkl = null }, title = { Text(t(if (sharingConnections) "Share account connections?" else "Share SIMKL connection?")) },
            text = { Text(t(if (sharingConnections) "Share configured provider accounts, UltraMax and any available AuraCore and Tailscale setup with this linked device." else "This allows the other device to use your SIMKL account after it accepts.")) },
            confirmButton = { TextButton(onClick = {
                shareSimkl = null
                scope.launch { if (sharingConnections) amp.shareLocalConnections(device) else amp.shareLocalSimkl(device) }
            }) { Text(t("Share")) } },
            dismissButton = { TextButton(onClick = { shareSimkl = null }) { Text(t("Cancel")) } })
    }
    if (manual) AlertDialog(onDismissRequest = { manual = false }, title = { Text(t("Pair over local network")) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(t("Enter the device IP (and optional :port), press Request code to show a code on that device, then enter the 6-digit code."))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(address, { address = it.take(64) }, label = { Text(t("Local address and port")) }, singleLine = true, modifier = Modifier.weight(1f))
                Pill(t("Request code")) {
                    if (address.isNotBlank()) amp.requestPairingOnAddress(address.trim())
                }
            }
            OutlinedTextField(code, { code = it.filter { digit -> digit in '0'..'9' }.take(6) },
                label = { Text(t("Pairing code")) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            amp.message?.let { Text(it, color = SyncMuted, fontSize = 12.5.sp) }
        } },
        confirmButton = { TextButton(enabled = code.length == 6 && address.isNotBlank(), onClick = {
            manual = false
            scope.launch { amp.start(showCode = false); amp.pairLocalAddress(address.trim(), code) }
        }) { Text(t("Pair")) } },
        dismissButton = { TextButton(onClick = { manual = false }) { Text(t("Cancel")) } })
    val target = selection
    if (target != null) ProfileOptions(t("Share a profile"), rows.filterNot { it in sync.linkedProfiles(target, rows) },
        close = { selection = null }) { row ->
        selection = null
        scope.launch {
            busy = true
            try { amp.shareLocalProfile(target, row.id) } finally { busy = false }
        }
    }
}

private val SyncMuted = Color(0xFF959CA3)

@Composable
private fun SyncPanel(content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().background(Color(0xFF232C30), RoundedCornerShape(18.dp)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) { content() }
}

@Composable
private fun SyncTime(label: String, time: Long?) {
    val date = time?.let { Instant.fromEpochMilliseconds(it).toLocalDateTime(TimeZone.currentSystemDefault()) }
    val formatted = date?.let {
        "${it.date} · ${it.hour.toString().padStart(2, '0')}:${it.minute.toString().padStart(2, '0')}:${it.second.toString().padStart(2, '0')}"
    }
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(label, color = SyncMuted, fontSize = 12.sp)
        Text(formatted ?: t("Not yet"), fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
internal fun LocalProfileSyncConsent(amp: BoxConnections, parentalPin: no.aura.box.ParentalPinAccess?) {
    val sync = amp.localProfileSync
    val scope = rememberCoroutineScope()
    val offer = sync.offer ?: return
    var replace by remember(offer) { mutableStateOf<AuraBackupProfile?>(null) }
    var pinSetup by remember(offer) { mutableStateOf(false) }
    var ready by remember(offer) { mutableStateOf(false) }
    val hasPin = parentalPin?.read?.invoke() != null
    val needsPin = offer.restricted && !ready && !hasPin
    val canReceivePin = offer.parentalPin != null && !hasPin && parentalPin != null
    if (pinSetup && parentalPin != null) {
        no.aura.box.ParentPinDialog(setup = true, dismiss = { pinSetup = false }) { pin ->
            val saved = parentalPin.read() != null || parentalPin.set(pin)
            if (saved) {
                ready = true
                pinSetup = false
            }
            saved
        }
        return
    }
    val rows = sync.profiles?.rows?.invoke().orEmpty().filter { it.child == offer.restricted }
    val linked = rows.firstOrNull { it.id == sync.receivingProfile(offer, null) }
    if (replace == null) {
        AlertDialog(onDismissRequest = sync::decline, title = { Text(t("Incoming profile")) }, text = {
            Column(Modifier.heightIn(max = 340.dp).verticalScroll(rememberScrollState())) {
                Text(t("%s wants to share %s on the local network.", offer.sender, offer.profileName))
                offer.age?.let { Text(t("Profile type") + " · " + t(it.label)) }
                if (canReceivePin) Text(t(if (sync.receivingProfile(offer, null) == "p_admin")
                    "Accepting also imports the parental PIN for this device."
                else "Link to the main profile on this device to import its parental PIN."))
                if (needsPin) Text(t("Set a parental PIN on this device before adding a kids or teen profile."))
                else if (linked == null) rows.forEach { profile ->
                    TextButton(onClick = { replace = profile }) { Text(t("Link to %s on this device", profile.name)) }
                }
                sync.receiveError?.let { Text(it, color = androidx.compose.material3.MaterialTheme.colorScheme.error) }
            }
        }, confirmButton = {
            if (needsPin) {
                if (parentalPin != null) TextButton(onClick = { pinSetup = true }) { Text(t("Set parental PIN")) }
            } else TextButton(onClick = { scope.launch { amp.acceptLocalProfile(null) } }) { Text(t(if (linked == null) "Add as a new profile" else "Update linked profile")) }
        }, dismissButton = { TextButton(onClick = sync::decline) { Text(t("Decline")) } })
    } else {
        val target = replace ?: return
        AlertDialog(onDismissRequest = { replace = null }, title = { Text(t("Link profiles?")) },
            text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(t("The shared profile supplies the initial data for %s on this device.", target.name))
                if (canReceivePin && sync.receivingProfile(offer, target.id) == "p_admin") {
                    Text(t("Accepting also imports the parental PIN for this device."))
                }
            } },
            confirmButton = { TextButton(onClick = {
                replace = null
                scope.launch { amp.acceptLocalProfile(target.id) }
            }) { Text(t("Link")) } },
            dismissButton = { TextButton(onClick = { replace = null }) { Text(t("Cancel")) } })
    }
}

@Composable
private fun ProfileOptions(title: String, rows: List<AuraBackupProfile>, close: () -> Unit, choose: (AuraBackupProfile) -> Unit) {
    AlertDialog(onDismissRequest = close, title = { Text(title) }, text = {
        Column(Modifier.heightIn(max = 340.dp).verticalScroll(rememberScrollState())) {
            if (rows.isEmpty()) Text(t("All profiles are already shared with this device."))
            rows.forEach { row -> TextButton(onClick = { choose(row) }) { Text(row.name) } }
        }
    }, confirmButton = { TextButton(onClick = close) { Text(t("Close")) } })
}

@Composable
internal fun LocalSimklConsent(amp: BoxConnections) {
    val sync = amp.localProfileSync
    val request = sync.simklOffer ?: return
    val scope = rememberCoroutineScope()
    var saving by remember(request) { mutableStateOf(false) }
    LaunchedEffect(request, saving) { if (!saving) { kotlinx.coroutines.delay(120_000); sync.declineSimkl() } }
    AlertDialog(onDismissRequest = { if (!saving) sync.declineSimkl() }, title = { Text(t(if (request.connections) "Use shared account connections?" else "Use shared SIMKL connection?")) },
        text = { Text(t(if (request.connections) "%s wants to share account connections. Accepting can replace matching sign-ins on this device." else "%s wants to share its SIMKL account. Accepting replaces the SIMKL connection on this device.", request.sender)) },
        confirmButton = { TextButton(enabled = !saving, onClick = {
            saving = true
            scope.launch { try { sync.acceptSimkl() } finally { saving = false } }
        }) { Text(t("Accept")) } },
        dismissButton = { TextButton(enabled = !saving, onClick = sync::declineSimkl) { Text(t("Decline")) } })
}
