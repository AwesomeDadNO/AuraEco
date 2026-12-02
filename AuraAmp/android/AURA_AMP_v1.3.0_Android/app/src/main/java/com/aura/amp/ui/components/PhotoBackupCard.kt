package com.aura.amp.ui.components

import com.aura.amp.i18n.tr

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aura.amp.repository.PhotoBackup
import com.aura.amp.ui.theme.*

/** Settings → AuraCore: back up this phone's photos and videos to the profile on AuraCore (viewable on the TV). */
@Composable
fun PhotoBackupCard() {
    val context = LocalContext.current
    val status by PhotoBackup.status.collectAsState()
    var enabled by remember { mutableStateOf(PhotoBackup.isEnabled(context)) }
    var wifiOnly by remember { mutableStateOf(PhotoBackup.wifiOnly(context)) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (PhotoBackup.hasPermission(context)) { enabled = true; PhotoBackup.setEnabled(context, true) }
    }
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(AuraSurfaceVariant).padding(12.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("🖼️", fontSize = 16.sp)
                    Text(tr("Photo backup"), fontWeight = FontWeight.Bold, fontSize = 13.sp, color = AuraTextPrimary)
                }
                Switch(checked = enabled, onCheckedChange = { on ->
                    if (on && !PhotoBackup.hasPermission(context)) ask.launch(PhotoBackup.permissions)
                    else { enabled = on; PhotoBackup.setEnabled(context, on) }
                }, colors = SwitchDefaults.colors(checkedTrackColor = AuraOrange, checkedThumbColor = AuraOnAccent))
            }
            Text(tr("Photos and videos from this phone are kept encrypted on AuraCore in your profile, and can be shown on the TV."),
                fontSize = 11.sp, color = AuraTextSecondary)
            if (enabled) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(tr("Only on Wi-Fi"), fontSize = 12.sp, color = AuraTextPrimary)
                    Switch(checked = wifiOnly, onCheckedChange = { wifiOnly = it; PhotoBackup.setWifiOnly(context, it) },
                        colors = SwitchDefaults.colors(checkedTrackColor = AuraOrange, checkedThumbColor = AuraOnAccent))
                }
                val line = when {
                    status.running -> tr("Sending … %s sent, %s left", status.sent, status.pending)
                    else -> listOfNotNull("${PhotoBackup.totalSent(context)} backed up", status.message).joinToString(" • ")
                }
                Text(line, fontSize = 11.sp, color = AuraOrangeAccent)
                Button(onClick = { PhotoBackup.runNow(context) }, enabled = !status.running,
                    colors = ButtonDefaults.buttonColors(containerColor = AuraPill), shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()) {
                    Text(if (status.running) tr("Sending …") else tr("Back up now"), fontSize = 12.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary)
                }
            }
        }
    }
}
