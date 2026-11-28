package no.aura.box.jvm

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import no.aura.box.t
import no.aura.box.ui.Pill
import no.aura.cortex.AuraConnect

/**
 * AuraConnect prompts that must show wherever the user is (TV, desktop, pad):
 *  - another device asks to pair (one tap on the same network): compare the check number, allow or decline;
 *  - we asked to pair: confirm the check number this screen shows;
 *  - "Play on": this device, paired devices, and devices nearby (one-tap pairing).
 */
@Composable
internal fun AuraConnectPrompts(amp: AmpConnections) {
    // "Play on" first and hidden while a pairing prompt is up: the prompts must be on top, or they'd sit behind it.
    if (amp.showPlayOn && amp.outgoingSas == null && amp.requestName == null) PlayOnDialog(amp)

    amp.requestName?.let { name ->
        AlertDialog(
            onDismissRequest = { amp.decide(false) },
            title = { Text(t("%s wants to connect", name), fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(t("Check that %s shows the same number:", name))
                    Text(amp.requestSas.orEmpty(), fontSize = 34.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, color = Color(0xFFFE6800))
                    Text(t("Confirm the code to connect these devices. Profile sharing requires a separate approval."), color = Color.LightGray)
                }
            },
            confirmButton = { Pill(t("Allow"), primary = true) { amp.decide(true) } },
            dismissButton = { Pill(t("Decline")) { amp.decide(false) } },
        )
    }

    amp.outgoingSas?.let { sas ->
        AlertDialog(
            onDismissRequest = { amp.confirmOutgoing(false) },
            title = { Text(t("Does %s show this number?", amp.pairingWith.orEmpty()), fontWeight = FontWeight.Bold) },
            text = { Text(sas, fontSize = 34.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, color = Color(0xFFFE6800)) },
            confirmButton = { Pill(t("Yes, it matches"), primary = true) { amp.confirmOutgoing(true) } },
            dismissButton = { Pill(t("No")) { amp.confirmOutgoing(false) } },
        )
    }

}

@Composable
private fun PlayOnDialog(amp: AmpConnections) {
    val player = amp.player
    LaunchedEffect(Unit) { amp.refreshDevices(); amp.scanNearby() }
    val here = player?.remote == null
    val targets = amp.playTargets
    AlertDialog(
        onDismissRequest = { amp.showPlayOn = false },
        title = { Text(t("Play on"), fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill(if (here) t("This device · playing") else t("This device"), Icons.Rounded.Speaker, primary = here) {
                    amp.playHere(); amp.showPlayOn = false
                }
                targets.forEach { d ->
                    val on = !here && amp.remote.target == d.deviceId
                    Pill(if (on) t("%s · playing", d.name) else d.name, iconFor(d.type), primary = on) {
                        amp.playOn(d); amp.showPlayOn = false
                    }
                }
                if (amp.nearby.isNotEmpty()) {
                    Text(t("Nearby · tap to pair"), color = Color.LightGray, fontSize = 13.sp)
                    amp.nearby.forEach { d ->
                        Pill(d.name, Icons.Rounded.Add) { amp.pairWith(d) }
                    }
                }
                amp.pairingWith?.let { Text(t("Approve on %s …", it), color = Color.LightGray, fontSize = 13.sp) }
                amp.message?.let { Text(it, color = Color.LightGray, fontSize = 13.sp) }
            }
        },
        confirmButton = { Pill(t("Close")) { amp.showPlayOn = false } },
    )
}

private fun iconFor(type: AuraConnect.DeviceType) = when (type) {
    AuraConnect.DeviceType.TV -> Icons.Rounded.Tv
    AuraConnect.DeviceType.PHONE -> Icons.Rounded.PhoneAndroid
    else -> Icons.Rounded.Computer
}
