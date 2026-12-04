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
 */
@Composable
internal fun AuraConnectPrompts(amp: BoxConnections) {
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
