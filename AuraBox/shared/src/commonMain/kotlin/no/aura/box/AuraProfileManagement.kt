package no.aura.box

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

internal fun duplicateOf(first: AuraBackupProfile, second: AuraBackupProfile) =
    first.id != second.id && first.age == second.age && first.name.trim().equals(second.name.trim(), ignoreCase = true)

private fun AuraBackupProfile.source() = "${backupDevice ?: t("Unknown device")} · ${id.takeLast(8)}"

@Composable
internal fun AuraProfileManagement(
    catalog: AuraManagedProfiles,
    local: List<AuraBackupProfile>,
    busy: Boolean,
    status: String?,
    close: () -> Unit,
    delete: (String, Boolean) -> Unit,
    merge: (String, String) -> Unit,
    reconcile: () -> Unit,
    recover: (AuraBackupProfile) -> Unit,
) {
    var deletion by remember { mutableStateOf<Pair<AuraBackupProfile, Boolean>?>(null) }
    var duplicates by remember { mutableStateOf<List<AuraBackupProfile>?>(null) }
    var primary by remember { mutableStateOf<AuraBackupProfile?>(null) }
    var recovery by remember { mutableStateOf<AuraBackupProfile?>(null) }
    if (deletion == null && duplicates == null && recovery == null) AlertDialog(
        onDismissRequest = close,
        title = { Text(t("Manage backups and profiles")) },
        text = {
            Column(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (catalog.profiles.isEmpty()) Text(t("No profiles found on AuraCore."))
                if (catalog.profiles.any { profile -> catalog.profiles.any { duplicateOf(profile, it) } }) {
                    Text(t("AuraCore found profiles with the same name. Choose a primary profile to merge them."))
                }
                if (local.any { it.id in catalog.aliases }) TextButton(enabled = !busy, onClick = reconcile) {
                    Text(t("Apply profile changes on this device"))
                }
                local.filter { catalog.aliases[it.id] == "" }.forEach { profile ->
                    Text(t("%s was deleted on AuraCore. Its data is still on this device.", profile.name))
                    TextButton(enabled = !busy, onClick = { recovery = profile }) {
                        Text(t("Back up %s again", profile.name))
                    }
                }
                catalog.profiles.forEach { profile ->
                    Text(if (profile.child) "${profile.name} · ${t(profile.age.label)}" else profile.name)
                    Text(profile.source())
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (profile.hasBackup) TextButton(enabled = !busy, onClick = { deletion = profile to true }) { Text(t("Delete backup")) }
                        if (profile.id !in setOf("p_admin", "main", "default")) {
                            TextButton(enabled = !busy, onClick = { deletion = profile to false }) { Text(t("Delete profile")) }
                        }
                        val matches = catalog.profiles.filter { duplicateOf(profile, it) }
                        if (matches.isNotEmpty()) TextButton(enabled = !busy, onClick = { duplicates = listOf(profile) + matches }) {
                            Text(t("Merge duplicates"))
                        }
                    }
                    HorizontalDivider()
                }
                status?.takeIf { it.isNotBlank() }?.let { Text(it) }
            }
        },
        confirmButton = { TextButton(enabled = !busy, onClick = close) { Text(t("Close")) } },
    )
    recovery?.let { profile ->
        AlertDialog(onDismissRequest = { recovery = null },
            title = { Text(t("Back up %s again?", profile.name)) },
            text = { Text(t("This restores the profile on AuraCore using its data from this device.")) },
            confirmButton = { TextButton(onClick = { recovery = null; recover(profile) }) { Text(t("Back up profile")) } },
            dismissButton = { TextButton(onClick = { recovery = null }) { Text(t("Cancel")) } })
    }
    deletion?.let { (profile, backupOnly) ->
        AlertDialog(onDismissRequest = { deletion = null },
            title = { Text(t(if (backupOnly) "Delete backup for %s?" else "Delete profile %s?", profile.name)) },
            text = { Text(t(if (backupOnly) "The profile and live sync data stay available on AuraCore."
                else "This removes the profile, its backup and its live sync data from AuraCore.")) },
            dismissButton = { TextButton(onClick = { deletion = null }) { Text(t("Cancel")) } },
            confirmButton = { TextButton(onClick = { deletion = null; delete(profile.id, backupOnly) }) { Text(t("Delete")) } })
    }
    duplicates?.let { rows ->
        val keep = primary
        AlertDialog(onDismissRequest = { duplicates = null; primary = null },
            title = { Text(t(if (keep == null) "Choose the primary profile" else "Choose the duplicate to merge")) },
            text = { Column(Modifier.heightIn(max = 340.dp).verticalScroll(rememberScrollState())) {
                Text(t("The primary profile supplies the watchlist, likes, playback progress and playlists."))
                rows.filter { it.id != keep?.id }.forEach { row ->
                    TextButton(onClick = {
                        if (keep == null) primary = row else {
                            duplicates = null
                            primary = null
                            merge(keep.id, row.id)
                        }
                    }) { Text(row.source()) }
                }
            } },
            confirmButton = { TextButton(onClick = { duplicates = null; primary = null }) { Text(t("Cancel")) } })
    }
}
