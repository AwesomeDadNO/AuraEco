package no.aura.launcher

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import java.util.UUID

internal val LocalProfiles = staticCompositionLocalOf<Profiles?> { null }

internal class Profiles(private val context: Context) {
    private val prefs = context.getSharedPreferences("aura_profiles", 0)
    var users by mutableStateOf(load())
        private set
    var active by mutableStateOf(prefs.getString("active", "main").orEmpty().takeIf { it in users } ?: "main")
        private set

    private fun load(): Map<String, String> {
        val stored = runCatching { JSONObject(prefs.getString("users", "{}").orEmpty()) }.getOrElse { JSONObject() }
        return linkedMapOf("main" to "AwesomeDad").apply {
            stored.keys().forEach { id -> if (id != "main") put(id, stored.getString(id)) }
        }
    }

    fun select(id: String) {
        if (id in users) {
            active = id
            prefs.edit().putString("active", id).apply()
        }
    }

    fun add(name: String) {
        val cleaned = name.trim()
        if (active != "main" || cleaned.isEmpty() || users.values.any { it.equals(cleaned, true) }) return
        users = users + (UUID.randomUUID().toString() to cleaned)
        save()
    }

    fun remove(id: String) {
        if (active != "main" || id == "main") return
        users = users - id
        save()
        listOf("aura", "aura_viewing", "aura_watched", "aura_love").forEach { base ->
            context.deleteSharedPreferences("${base}_$id")
        }
    }

    fun preferencesName(base: String) = if (active == "main") base else "${base}_$active"

    private fun save() {
        prefs.edit().putString("users", JSONObject(users).toString()).apply()
    }
}

@Composable
internal fun ProfileControls(profiles: Profiles, manage: Boolean) {
    var adding by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var deleting by remember { mutableStateOf<String?>(null) }
    profiles.users.forEach { (id, label) ->
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Pill(if (id == "main") "$label · Hovedbruker" else label, primary = profiles.active == id) {
                profiles.select(id)
            }
            if (manage && profiles.active == "main" && id != "main") Pill("Slett") { deleting = id }
        }
    }
    if (manage && profiles.active == "main") Pill("Legg til bruker") { name = ""; adding = true }
    if (adding) AlertDialog(onDismissRequest = { adding = false }, title = { Text("Legg til bruker") },
        text = { OutlinedTextField(name, { name = it.take(28) }, label = { Text("Navn") }, singleLine = true) },
        confirmButton = {
            Pill("Legg til") {
                if (name.isNotBlank() && profiles.users.values.none { it.equals(name.trim(), true) }) {
                    profiles.add(name)
                    adding = false
                }
            }
        }, dismissButton = { Pill("Avbryt") { adding = false } })
    deleting?.let { id ->
        AlertDialog(onDismissRequest = { deleting = null }, title = { Text("Slett ${profiles.users[id]}?") },
            confirmButton = { Pill("Slett bruker") { profiles.remove(id); deleting = null } },
            dismissButton = { Pill("Avbryt") { deleting = null } })
    }
}
