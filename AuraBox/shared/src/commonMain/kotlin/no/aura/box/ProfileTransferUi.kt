package no.aura.box

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

@Composable
fun ProfileTransferActions(extension: AuraExtensions, profileId: String, backup: suspend () -> String?) {
    var devices by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var status by remember(profileId) { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    fun start(target: String?) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                status = backup() ?: when {
                    target == null -> t("Profile backed up to AuraCore.")
                    extension.sendProfileBackupOffer(target, profileId) -> t("Profile sent. Confirm on the other device.")
                    else -> t("Backup saved. The other device did not respond.")
                }
            } finally { busy = false }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        TextButton(enabled = !busy && extension.auraSyncServer != null, onClick = { start(null) }) {
            Text(t("Back up profile to AuraCore"))
        }
        TextButton(enabled = !busy && extension.auraSyncServer != null, onClick = { devices = true }) {
            Text(t("Sync profile to device"))
        }
        status?.let { Text(it) }
    }
    if (devices) AlertDialog(onDismissRequest = { devices = false },
        title = { Text(t("Sync profile to device")) },
        text = { Column {
            val targets = extension.profileSyncDevices
            if (targets.isEmpty()) Text(t("Pair another AuraBox device in AuraConnect first."))
            targets.forEach { device ->
                TextButton(onClick = { devices = false; start(device.id) }) { Text(device.name) }
            }
        } }, confirmButton = { TextButton(onClick = { devices = false }) { Text(t("Close")) } })
}

@Composable
fun ProfileBackupReceiver(extension: AuraExtensions, restore: (String, String) -> Boolean) {
    val offer = extension.incomingProfileBackup ?: return
    val scope = rememberCoroutineScope()
    var busy by remember(offer) { mutableStateOf(false) }
    var failure by remember(offer) { mutableStateOf(false) }
    AlertDialog(onDismissRequest = { if (!busy) extension.dismissProfileBackupOffer() },
        title = { Text(t("Incoming profile backup")) },
        text = { Text(if (failure) t("Could not restore this backup. Check that both devices use the same AuraCore server.")
            else t("%s wants to sync a profile to this device.", offer.sender)) },
        confirmButton = {
            TextButton(enabled = !busy, onClick = {
                busy = true
                scope.launch {
                    try {
                        val archive = if (extension.auraSyncServer == offer.serverId) extension.readProfileArchive(offer.profileId) else null
                        if (archive != null && restore(offer.profileId, archive)) extension.dismissProfileBackupOffer()
                        else failure = true
                    } finally { busy = false }
                }
            }) { Text(t("Restore backup")) }
        }, dismissButton = { TextButton(enabled = !busy, onClick = extension::dismissProfileBackupOffer) { Text(t("Cancel")) } })
}
