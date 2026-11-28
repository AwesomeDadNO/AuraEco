package no.aura.box

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import no.aura.compat.Sha256

data class AuraBackupProfile(val id: String, val name: String, val child: Boolean, val avatar: Int,
    val backupDevice: String? = null, val hasBackup: Boolean = false,
    val age: ProfileAge = if (child) ProfileAge.CHILD else ProfileAge.ADULT)

data class AuraManagedProfiles(val profiles: List<AuraBackupProfile>, val aliases: Map<String, String>)

sealed interface AuraProfileBackupResult {
    data class Loaded(val profiles: List<AuraBackupProfile>, val status: String) : AuraProfileBackupResult
    data class Failed(val message: String) : AuraProfileBackupResult
}

fun decodeAuraProfiles(value: Any?): List<AuraBackupProfile> = (value as? List<*>).orEmpty().mapNotNull { row ->
    val fields = row as? Map<*, *> ?: return@mapNotNull null
    val id = (fields["profile_id"] as? String)?.trim()?.takeIf { it.length in 1..128 } ?: return@mapNotNull null
    val name = (fields["name"] as? String)?.trim()?.take(28)?.takeIf(String::isNotEmpty) ?: return@mapNotNull null
    val avatar = fields["avatar"]?.toString()?.toIntOrNull()?.coerceIn(0, ProfileAvatarCount - 1) ?: 0
    val restricted = fields["is_kids"] == true
    val age = decodeProfileOptions((fields["age_group"] as? String)?.uppercase(), null,
        anime = false, settings = false, restricted = restricted).age
    AuraBackupProfile(id, name, restricted, avatar, fields["backup_device"] as? String, fields["has_backup"] == true, age)
}.distinctBy { it.id }

fun AuraBackupProfile.localId(): String = Sha256.hash("auracore:$id".encodeToByteArray()).take(12)
    .joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }

@Composable
fun AuraProfileRestore(
    serverId: String?,
    completed: (String) -> Boolean,
    markCompleted: (String) -> Unit,
    fetch: suspend () -> AuraProfileBackupResult,
    restore: (List<AuraBackupProfile>) -> Int,
    showSettingsButton: Boolean,
    backup: (suspend () -> AuraProfileBackupResult)? = null,
) {
    val scope = rememberCoroutineScope()
    var open by remember(serverId) { mutableStateOf(serverId != null && !completed(serverId)) }
    var busy by remember(serverId) { mutableStateOf(false) }
    var outcome by remember(serverId) { mutableStateOf<String?>(null) }
    if (showSettingsButton) TextButton(onClick = { outcome = null; open = true }) { Text("Sync with AuraCore") }
    if (open) AlertDialog(
        onDismissRequest = { if (!busy) open = false },
        title = { Text("Sync with AuraCore") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (serverId == null) t("Connect AuraCore in Settings first.")
                    else t("Restore profiles from AuraCore backup or start with the profiles on this device."))
                if (backup != null && serverId != null && showSettingsButton) TextButton(enabled = !busy, onClick = {
                    busy = true
                    scope.launch {
                        try {
                            outcome = when (val result = backup()) {
                                is AuraProfileBackupResult.Failed -> result.message
                                is AuraProfileBackupResult.Loaded -> t("%s profiles backed up.", result.profiles.size)
                            }
                        } finally { busy = false }
                    }
                }) { Text(t("Back up profiles")) }
                outcome?.let { Text(it) }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && serverId != null, onClick = {
                busy = true
                scope.launch {
                    try {
                        when (val result = fetch()) {
                            is AuraProfileBackupResult.Failed -> outcome = result.message
                            is AuraProfileBackupResult.Loaded -> {
                                val count = restore(result.profiles)
                                serverId?.let(markCompleted)
                                outcome = if (count == 0) t("AuraCore has no stored profiles to restore. %s", result.status)
                                    else t("%s profiles restored. %s", count, result.status)
                            }
                        }
                    } finally { busy = false }
                }
            }) { Text(t(if (busy) "Syncing …" else "Restore backup")) }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = {
                if (outcome == null) serverId?.let(markCompleted)
                open = false
            }) { Text(t(if (outcome != null || serverId == null) "Close" else "Start fresh")) }
        },
    )
}
