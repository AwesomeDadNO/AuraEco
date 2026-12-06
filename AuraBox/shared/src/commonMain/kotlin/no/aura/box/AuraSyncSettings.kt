package no.aura.box

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import no.aura.os.v2.mediaserver.JsonOut
import no.aura.os.v2.tmdb.Json
import no.aura.os.v2.tmdb.obj

@Composable
fun AuraSyncSettings(
    extension: AuraExtensions,
    localProfiles: List<AuraBackupProfile>,
    archive: (String) -> String?,
    restore: (String, String) -> Boolean,
    removeLocal: (String) -> Unit = {},
    onRestored: () -> Unit = {},
    syncNow: (suspend () -> Boolean)? = null,
    settings: () -> String,
    applySettings: (String) -> Boolean,
) {
    val scope = rememberCoroutineScope()
    val server = extension.auraSyncServer
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var options by remember(server) { mutableStateOf<List<AuraBackupProfile>?>(null) }
    var management by remember(server) { mutableStateOf<AuraManagedProfiles?>(null) }
    var confirm by remember(server) { mutableStateOf<List<AuraBackupProfile>?>(null) }

    fun run(action: suspend () -> String) {
        if (busy || server == null) return
        busy = true
        scope.launch {
            try {
                message = if (server == extension.auraSyncServer) action() else t("AuraCore connection changed.")
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                message = t("AuraSync could not complete the operation.")
            } finally {
                busy = false
            }
        }
    }

    fun upload(rows: List<AuraBackupProfile>) = run {
        var count = 0
        val failures = mutableListOf<String>()
        for (row in rows) {
            if (extension.auraSyncServer != server) {
                failures += t("AuraCore connection changed.")
                break
            }
            val data = archive(row.id)
            val error = if (data == null) t("Could not read the local profile.") else extension.backupAuraProfile(row, data)
            if (error == null) count++ else failures += "${row.name} · $error"
        }
        val catalog = extension.managedAuraProfiles()
        if (catalog != null && (rows.any { it.id in catalog.aliases } ||
                catalog.profiles.any { profile -> catalog.profiles.any { duplicateOf(profile, it) } })) {
            management = catalog
        }
        (listOf(t("%s of %s profiles backed up to AuraCore.", count, rows.size)) + failures).joinToString("\n")
    }

    val isAdmin = LocalProfileSettingsAccess.current
    val jvmExt = extension as? no.aura.box.jvm.JvmExtensions
    var localApps by remember { mutableStateOf<List<no.aura.connect.handoff.InstalledAuraApp>>(emptyList()) }
    LaunchedEffect(jvmExt) {
        if (jvmExt != null) {
            localApps = runCatching { jvmExt.amp.node.handoff.discoverLocalApps() }.getOrDefault(emptyList())
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(t("One-time pairing for encrypted sync, casting, and remote control."))

        // Manual Sync (all users): syncs profile state with AuraCore & paired devices
        no.aura.box.ui.Pill(t(if (busy) "Syncing …" else "Sync now"), primary = true) {
            if (busy) return@Pill
            run {
                if (syncNow != null) {
                    if (syncNow()) {
                        onRestored()
                        t("Profile synced.")
                    } else t("AuraSync could not complete the operation.")
                } else when (val result = extension.fetchAuraProfileBackup()) {
                    is AuraProfileBackupResult.Failed -> result.message
                    is AuraProfileBackupResult.Loaded -> result.status
                }
            }
        }

        // Manual System Backup (Admin only): backs up all profiles + system settings to AuraCore
        if (isAdmin) {
            no.aura.box.ui.Pill(t("System Backup")) {
                if (busy || server == null) return@Pill
                run {
                    var count = 0
                    for (row in localProfiles) {
                        val data = archive(row.id) ?: continue
                        if (extension.backupAuraProfile(row, data) == null) count++
                    }
                    extension.writeAuraSettings(settings())
                    t("System backup saved.") + " ($count/${localProfiles.size})"
                }
            }
        }

        // Transfer from… (for users who started fresh and want to import from AuraCore or another Aura app)
        Text(t("Transfer from…"))
        if (server != null) {
            TextButton(enabled = !busy, onClick = {
                run {
                    val data = extension.readAuraSettings()
                    if (data != null && extension.auraSyncServer == server) applySettings(data)
                    when (val result = extension.fetchAuraProfileBackup()) {
                        is AuraProfileBackupResult.Failed -> result.message
                        is AuraProfileBackupResult.Loaded -> {
                            options = result.profiles.takeIf { it.isNotEmpty() }
                            if (options == null) t("Transfer complete!") else ""
                        }
                    }
                }
            }) { Text(t("Transfer from %s", "AuraCore")) }
        }
        localApps.forEach { app ->
            TextButton(enabled = !busy, onClick = {
                scope.launch {
                    busy = true
                    try {
                        val snap = jvmExt?.amp?.node?.handoff?.importFromApp(app.packageId)?.getOrNull()
                        if (snap != null) {
                            jvmExt.amp.applyImportedHandoffSnapshot(snap)
                            onRestored()
                            message = t("Transfer complete!")
                        } else {
                            message = t("AuraSync could not complete the operation.")
                        }
                    } finally {
                        busy = false
                    }
                }
            }) { Text(t("Transfer from %s", app.displayName)) }
        }
        if (server == null && localApps.isEmpty()) Text(t("Connect AuraCore in Settings first."))
        if (busy) Text(t("Syncing …"))
        message?.takeIf { it.isNotBlank() }?.let { Text(it) }
    }
    management?.let { catalog ->
        AuraProfileManagement(catalog, localProfiles, busy, message, close = { if (!busy) management = null },
            delete = { id, backupOnly ->
                run {
                    if (!extension.removeAuraProfile(id, backupOnly)) return@run t("AuraCore could not remove the selected item.")
                    if (!backupOnly) removeLocal(id)
                    management = extension.managedAuraProfiles()
                    t(if (backupOnly) "Backup deleted." else "Profile deleted.")
                }
            },
            merge = { keep, remove ->
                run {
                    val canonical = extension.mergeAuraProfiles(keep, remove) ?: return@run t("AuraCore could not merge these profiles.")
                    management = extension.managedAuraProfiles()
                    val loser = if (canonical == keep) remove else keep
                    val backup = extension.readProfileArchive(canonical)
                    if (backup != null && restore(canonical, backup)) {
                        removeLocal(loser)
                        onRestored()
                        t("Profiles merged and restored on this device.")
                    } else t("Profiles merged on AuraCore. Restore the retained profile on this device.")
                }
            },
            recover = { profile ->
                run {
                    val data = archive(profile.id) ?: return@run t("Could not read the local profile.")
                    extension.restoreDeletedAuraProfile(profile)?.let { return@run it }
                    if (extension.auraSyncServer != server) return@run t("AuraCore connection changed.")
                    val error = extension.backupAuraProfile(profile, data)
                    management = extension.managedAuraProfiles()
                    error ?: t("Profile backed up to AuraCore.")
                }
            },
            reconcile = {
                run {
                    var restored = false
                    for ((retired, canonical) in catalog.aliases) {
                        if (localProfiles.none { it.id == retired }) continue
                        if (canonical.isEmpty()) removeLocal(retired) else {
                            val backup = extension.readProfileArchive(canonical) ?: continue
                            if (restore(canonical, backup)) {
                                removeLocal(retired)
                                restored = true
                            }
                        }
                    }
                    if (restored) onRestored()
                    t(if (restored) "Profile changes applied." else "No profile backups restored.")
                }
            })
    }
    options?.let { rows ->
        ProfileSyncChoice(t("Restore profiles"), rows, { options = null; confirm = rows }, { options = null }) {
            options = null
            confirm = listOf(it)
        }
    }
    confirm?.let { rows ->
        AlertDialog(onDismissRequest = { confirm = null },
            title = { Text(t("Restore profiles on this device?")) },
            text = { Text(t("Data from AuraCore can replace existing profile details and viewing history.")) },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text(t("Cancel")) } },
            confirmButton = { TextButton(onClick = {
                confirm = null
                run {
                    var count = 0
                    for (row in rows) {
                        if (extension.auraSyncServer != server) break
                        val data = extension.readProfileArchive(row.id) ?: continue
                        if (extension.auraSyncServer == server && restore(row.id, data)) count++
                    }
                    if (count > 0) onRestored()
                    t("%s of %s profiles restored.", count, rows.size)
                }
            }) { Text(t("Restore")) } })
    }
}

@Composable
private fun ProfileSyncChoice(title: String, rows: List<AuraBackupProfile>, all: (() -> Unit)?,
    close: () -> Unit, select: (AuraBackupProfile) -> Unit) {
    AlertDialog(onDismissRequest = close, title = { Text(title) },
        text = { Column(Modifier.heightIn(max = 340.dp).verticalScroll(rememberScrollState())) {
            if (all != null) TextButton(onClick = all) { Text(t("All profiles")) }
            rows.forEach { row -> TextButton(onClick = { select(row) }) { Text(row.name) } }
        } }, confirmButton = { TextButton(onClick = close) { Text(t("Close")) } })
}

data class AuraPortableSettings(val language: Language, val amp: Boolean, val sports: Boolean, val anime: Boolean, val auraHome: Boolean = true, val auraLibrary: Boolean? = null) {
    fun encode(): String = JsonOut.write(buildMap {
        put("language", language.code)
        put("amp", amp)
        put("sports", sports)
        put("anime", anime)
        put("auraHome", auraHome)
        auraLibrary?.let { put("auraLibrary", it) }
    })

    companion object {
        fun decode(value: String): AuraPortableSettings? {
            val json = Json.parse(value).obj() ?: return null
            val language = Language.entries.firstOrNull { it.code == json["language"] } ?: return null
            val amp = json["amp"] as? Boolean ?: return null
            val sports = json["sports"] as? Boolean ?: return null
            val anime = json["anime"] as? Boolean ?: return null
            val auraHome = when (val setting = json["auraHome"]) {
                is Boolean -> setting
                is String -> !setting.equals("false", ignoreCase = true)
                else -> true
            }
            return AuraPortableSettings(language, amp, sports, anime, auraHome, json["auraLibrary"] as? Boolean)
        }
    }
}
