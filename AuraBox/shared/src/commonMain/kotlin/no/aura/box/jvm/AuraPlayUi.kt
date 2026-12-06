package no.aura.box.jvm

import androidx.compose.foundation.layout.*
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import no.aura.box.t
import no.aura.box.ui.Pill

/**
 * AuraConnect pairing prompts displayed globally across AuraBox (TV, desktop, pad, mobile).
 */
@Composable
internal fun AuraConnectPrompts(amp: BoxConnections) {
    amp.incomingPairPrompt?.let { prompt ->
        val formattedPin = if (prompt.pin.length == 6) "${prompt.pin.take(3)} ${prompt.pin.drop(3)}" else prompt.pin
        AlertDialog(
            onDismissRequest = { amp.dismissIncomingPairPrompt() },
            title = { Text(t("%s wants to connect", prompt.requesterName), fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(t("Enter this pairing code on %s:", prompt.requesterName))
                    Text(
                        formattedPin,
                        fontSize = 36.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.ExtraBold,
                        color = Color(0xFFFE6800),
                        letterSpacing = 2.sp,
                    )
                    Text(
                        t("Once linked, AuraSync synchronizes automatically across AuraCore or directly between devices."),
                        color = Color.LightGray,
                        fontSize = 13.sp,
                    )
                }
            },
            confirmButton = { Pill(t("Close")) { amp.dismissIncomingPairPrompt() } },
        )
    }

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
