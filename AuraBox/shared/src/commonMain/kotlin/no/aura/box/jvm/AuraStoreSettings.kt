package no.aura.box.jvm

import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import no.aura.box.t
import no.aura.os.v2.tmdb.obj
import no.aura.box.ui.FilterButton
import no.aura.box.ui.Orange
import no.aura.box.ui.Pill

/**
 * Settings a plugin describes itself (AuraStore settings extension) and AuraBox draws natively:
 * `GET <settings path>` → `{ "schemaVersion": 1, "notice"?: text, "sections": [ { "id", "title", "description"?, "fields": [ … ] } ] }`.
 * Field types: `toggle` (value: bool), `select` (value + options [{value, label}]), `text` (value) and `secret`
 * (never returned; `set` tells whether one is stored). `PUT` sends `{ "values": { id: value } }`; a secret is
 * cleared with null. The answer is `{ "ok": true, "settings": … }` or `{ "ok": false, "error": text }`.
 */
internal class PluginSettings(val sections: List<PluginSection>, val notice: String?)
internal class PluginSection(val id: String, val title: String, val description: String?, val fields: List<PluginField>)
internal class PluginField(
    val id: String, val type: String, val label: String, val description: String?, val placeholder: String?,
    val value: Any?, val set: Boolean, val options: List<Pair<String, String>>,
)

private val fieldTypes = setOf("toggle", "select", "text", "secret")
private val fieldId = Regex("[A-Za-z0-9_.:-]{1,80}")

private fun Map<String, Any?>.plain(key: String, max: Int): String? =
    (get(key) as? String)?.trim()?.takeIf { it.isNotEmpty() && it.none(Char::isISOControl) }?.take(max)

internal fun parsePluginSettings(root: Map<String, Any?>?): PluginSettings? {
    val schema = (root?.get("schemaVersion") as? Number)?.toDouble() ?: (if (root?.get("schemaVersion") == 1.0) 1.0 else null)
    if (root == null || schema != 1.0) return null
    val sections = (root["sections"] as? List<*>).orEmpty().take(8).mapNotNull { raw ->
        val section = raw.obj() ?: return@mapNotNull null
        val fields = (section["fields"] as? List<*>).orEmpty().take(40).mapNotNull field@{ item ->
            val f = item.obj() ?: return@field null
            val id = f.plain("id", 80)?.takeIf(fieldId::matches) ?: return@field null
            val type = (f["type"] as? String)?.takeIf { it in fieldTypes } ?: return@field null
            val options = (f["options"] as? List<*>).orEmpty().take(20).mapNotNull { o ->
                val row = o.obj() ?: return@mapNotNull null
                (row.plain("value", 80) ?: return@mapNotNull null) to (row.plain("label", 60) ?: return@mapNotNull null)
            }
            if (type == "select" && options.isEmpty()) return@field null
            val value = when (type) {
                "toggle" -> f["value"] as? Boolean ?: false
                "secret" -> null
                else -> (f["value"] as? String)?.take(300)
            }
            PluginField(id, type, f.plain("label", 80) ?: return@field null, f.plain("description", 200),
                f.plain("placeholder", 60), value, f["set"] == true, options)
        }
        PluginSection(section.plain("id", 40) ?: "", section.plain("title", 60) ?: return@mapNotNull null,
            section.plain("description", 300), fields).takeIf { fields.isNotEmpty() }
    }
    return PluginSettings(sections, root.plain("notice", 300))
}

@Composable
internal fun PluginSettingsContent(
    id: String,
    origin: String,
    load: suspend () -> PluginSettings?,
    persist: suspend (Map<String, Any?>) -> Pair<PluginSettings?, String?>,
) {
    var settings by remember(id, origin) { mutableStateOf<PluginSettings?>(null) }
    var failed by remember(id, origin) { mutableStateOf(false) }
    var status by remember(id, origin) { mutableStateOf<String?>(null) }
    var busy by remember(id, origin) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(id, origin) {
        settings = load()
        failed = settings == null
    }
    fun save(values: Map<String, Any?>) {
        if (busy) return
        busy = true
        status = t("Saving …")
        scope.launch {
            val (next, error) = persist(values)
            if (next != null) settings = next
            status = when {
                next != null -> t("Saved")
                error != null -> error
                else -> t("Could not save the plugin settings.")
            }
            busy = false
        }
    }

    val current = settings
    if (current == null) {
        Text(if (failed) t("Could not load the plugin settings.") else t("Loading …"), color = Color.LightGray)
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        current.notice?.let { Text(it, color = Orange, fontSize = 14.sp) }
        current.sections.forEach { section ->
            key(section.id, section.title) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(t(section.title), color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    section.description?.let { Text(t(it), color = Color.LightGray, fontSize = 13.sp) }
                    section.fields.forEach { field -> key(field.id) { PluginFieldRow(field, busy, ::save) } }
                }
            }
        }
        status?.let { Text(it, color = Color.LightGray, fontSize = 13.sp) }
    }
}

@Composable
private fun PluginFieldRow(field: PluginField, busy: Boolean, save: (Map<String, Any?>) -> Unit) {
    when (field.type) {
        "toggle" -> {
            val on = field.value == true
            Row(Modifier.widthIn(max = 620.dp).fillMaxWidth()
                .toggleable(on, enabled = !busy, role = Role.Switch) { save(mapOf(field.id to it)) },
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(t(field.label), color = Color.White, fontSize = 15.sp)
                    field.description?.let { Text(t(it), color = Color.LightGray, fontSize = 12.sp, maxLines = 2) }
                }
                Switch(on, onCheckedChange = null, colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = Orange))
            }
        }
        "select" -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(t(field.label), color = Color.White, fontSize = 15.sp)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                field.options.forEach { (value, label) ->
                    FilterButton(t(label), selected = field.value == value, selectedColor = Orange) {
                        if (!busy && field.value != value) save(mapOf(field.id to value))
                    }
                }
            }
        }
        else -> {
            val secret = field.type == "secret"
            var text by remember(field.id, field.set, field.value) { mutableStateOf(if (secret) "" else field.value as? String ?: "") }
            // Field and buttons on one line, so a list of keys stays compact.
            Row(Modifier.widthIn(max = 760.dp).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    text, { text = it.take(300) }, Modifier.weight(1f),
                    label = { Text(t(field.label) + if (secret && field.set) " · " + t("Key saved") else "") }, singleLine = true,
                    placeholder = { Text(field.placeholder ?: "") },
                    visualTransformation = if (secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
                )
                if (text.isNotBlank()) Pill(t("Save"), primary = true) { save(mapOf(field.id to text.trim())) }
                if (secret && field.set) Pill(t("Remove key")) { save(mapOf(field.id to null)) }
            }
        }
    }
}

@Composable
internal fun PluginTabs(names: Map<String, String>, content: @Composable (String) -> Unit) {
    var selected by remember { mutableStateOf<String?>(null) }
    val active = selected?.takeIf(names::containsKey) ?: names.keys.firstOrNull()
    if (active == null) {
        Text(t("No plugins installed."), color = Color.LightGray)
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            names.forEach { (id, title) ->
                FilterButton(title, selected = active == id, selectedColor = Orange) { selected = id }
            }
        }
        key(active) { content(active) }
    }
}

@Composable
internal fun UltraMaxStoreListing(plugin: no.aura.box.AuraStoreBuiltInPlugin) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("UltraMax", fontWeight = FontWeight.Bold, fontSize = 18.sp)
        Text(t("Playback fallback"), color = Color.LightGray)
        Pill(t(if (plugin.enabled) "Disable" else "Enable")) { plugin.setEnabled(!plugin.enabled) }
        SharePluginButton("UltraMax", ultraMax = true)
    }
}

internal data class PluginSharing(
    val profiles: List<no.aura.box.AuraBackupProfile>,
    val share: (String, String?, String?) -> Boolean,
    val shareUltraMax: ((String) -> Boolean)?,
)

internal val LocalPluginSharing = androidx.compose.runtime.staticCompositionLocalOf<PluginSharing?> { null }

@Composable
internal fun SharePluginButton(title: String, url: String? = null, manifest: String? = null, ultraMax: Boolean = false) {
    val sharing = LocalPluginSharing.current ?: return
    val share = if (ultraMax) sharing.shareUltraMax ?: return else { id: String -> sharing.share(id, url, manifest) }
    var open by remember(url, title) { mutableStateOf(false) }
    var error by remember(url, title) { mutableStateOf(false) }
    var recipient by remember(url, title) { mutableStateOf<String?>(null) }
    Pill(recipient?.let { t("Shared with %s", it) } ?: t("Share plugin")) { error = false; open = true }
    if (!open) return
    androidx.compose.material3.AlertDialog(
        onDismissRequest = { open = false },
        title = { Text(t("Share plugin") + " · " + title) },
        text = {
            Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (sharing.profiles.isEmpty()) {
                    Text(t("Create another profile under Settings → Users to share this plugin."))
                } else {
                    Text(t("Shares access and configuration for this plugin only."))
                }
                sharing.profiles.forEach { profile ->
                    Pill(profile.name + if (profile.age != no.aura.box.ProfileAge.ADULT) " · " + t(profile.age.label) else "") {
                        error = !share(profile.id)
                        if (!error) {
                            recipient = profile.name
                            open = false
                        }
                    }
                }
                if (error) Text(t("Could not share the plugin. Check the target profile’s installed plugin limit."))
            }
        },
        confirmButton = { Pill(t("Close")) { open = false } }
    )
}

@Composable
internal fun PluginSwitchList(content: @Composable () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Pill(t("Plugins")) { expanded = !expanded }
    if (expanded) Column(Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        content()
    }
}

@Composable
internal fun ProfilePluginSwitch(title: String, enabled: Boolean, change: (Boolean) -> Boolean) {
    var failed by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().toggleable(enabled, role = Role.Switch) { failed = !change(it) },
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), color = Color.White)
        Switch(enabled, onCheckedChange = null)
    }
    if (failed) Text(t("Could not save plugin changes."))
}
