package no.aura.launcher

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import no.aura.box.t
import no.aura.corelink.AuraCoreClient
import no.aura.corelink.CoreResult

@Composable
internal fun AuraCoreMaintenance(core: AuraCoreClient) {
    val scope = rememberCoroutineScope()
    var state by remember(core.server) { mutableStateOf<CoreResult?>(null) }
    var notice by remember(core.server) { mutableStateOf<String?>(null) }
    var busy by remember(core.server) { mutableStateOf(false) }
    var confirmRestart by remember(core.server) { mutableStateOf(false) }
    var errors by remember(core.server) { mutableStateOf<List<String>?>(null) }

    suspend fun refresh() { state = core.maintenanceStatus() }
    LaunchedEffect(core.server) { refresh() }
    val status = (state as? CoreResult.Ok)?.data
    val backingUp = status?.get("backup_running") == true
    LaunchedEffect(backingUp) {
        while (backingUp) {
            delay(2_000)
            refresh()
            if ((state as? CoreResult.Ok)?.data?.get("backup_running") != true) break
        }
    }

    when (val current = state) {
        null -> Text(t("Loading …"))
        is CoreResult.Error -> Text(t(when (current.status) {
            403 -> "Allow TV maintenance for this device in AuraCore → Devices."
            404 -> "Update AuraCore to use TV maintenance."
            else -> "Could not reach AuraCore."
        }))
        is CoreResult.Ok -> {
            if (status?.get("backup_configured") != true) Text(t("Set a backup password in AuraCore before making a backup."))
            val at = (status?.get("last_backup_at") as? String).orEmpty()
            if (at.isNotBlank()) Text(t("Last backup attempt: %s", at))
            if (status?.get("last_backup_failed") == true) Text(t("The last server backup failed."), color = Orange)
            if (backingUp) Text(t("AuraCore is creating a backup …"))
            if (status?.get("backup_configured") == true && !backingUp) {
                Pill(t("Make server backup")) {
                    if (!busy) scope.launch {
                        busy = true
                        val result = core.maintenanceBackup()
                        notice = if (result is CoreResult.Ok) t("Backup requested.") else t("Could not start the AuraCore backup.")
                        refresh()
                        busy = false
                    }
                }
            }
            Pill(t("View recent errors")) {
                if (!busy) scope.launch {
                    busy = true
                    val result = core.maintenanceErrors() as? CoreResult.Ok
                    if (result == null) notice = t("Could not read the AuraCore log.")
                    else errors = (result.data["lines"] as? List<*>).orEmpty().filterIsInstance<String>()
                    busy = false
                }
            }
            if (status?.get("restart_available") == true) Pill(t("Restart AuraCore")) { if (!busy) confirmRestart = true }
        }
    }
    Pill(t("Refresh")) { if (!busy) scope.launch { refresh() } }
    notice?.let { Text(it, color = Color.LightGray) }

    if (confirmRestart) AlertDialog(
        onDismissRequest = { confirmRestart = false },
        title = { Text(t("Restart AuraCore?")) },
        text = { Text(t("Services and streams from AuraCore will be interrupted briefly.")) },
        confirmButton = {
            Pill(t("Restart"), primary = true) {
                confirmRestart = false
                if (!busy) scope.launch {
                    busy = true
                    val result = core.maintenanceRestart()
                    notice = if (result is CoreResult.Ok) t("Restart requested.") else t("Could not restart AuraCore.")
                    busy = false
                }
            }
        },
        dismissButton = { Pill(t("Cancel")) { confirmRestart = false } },
    )
    errors?.let { lines ->
        AlertDialog(onDismissRequest = { errors = null },
            title = { Text(t("Recent AuraCore errors")) },
            text = {
                Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (lines.isEmpty()) Text(t("No recent errors."))
                    else for (line in lines) Text(line, color = Color.LightGray)
                }
            },
            confirmButton = { Pill(t("Close")) { errors = null } })
    }
}
