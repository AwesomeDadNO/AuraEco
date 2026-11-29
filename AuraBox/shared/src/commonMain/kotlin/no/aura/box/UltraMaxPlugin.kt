package no.aura.box

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import no.aura.box.ui.Orange
import no.aura.box.ui.Pill
import no.aura.box.ui.SurfaceColor

class UltraMaxPluginState(initial: Boolean?, private var save: (Boolean) -> Boolean) {
    private var setting by mutableStateOf(initial)
    var configured by mutableStateOf(false)
    val enabled get() = setting ?: configured
    val connected get() = enabled && configured

    internal fun restore(enabled: Boolean?, hasCode: Boolean, write: (Boolean) -> Boolean) {
        save = write
        setting = enabled
        configured = hasCode
    }

    fun setEnabled(enabled: Boolean): Boolean {
        if (!save(enabled)) return false
        setting = enabled
        return true
    }
}

@Composable
fun UltraMaxPluginCard(
    state: UltraMaxPluginState,
    codeField: @Composable (String, (String) -> Unit) -> Unit,
    connect: suspend (String) -> String,
    disconnect: suspend () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var code by remember { mutableStateOf("") }
    var note by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(14.dp)
    Column(Modifier.fillMaxWidth().background(SurfaceColor, shape).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp)) {
        Row(Modifier.fillMaxWidth().clip(shape).border(2.dp, if (focused) Orange else Color.Transparent, shape)
            .onFocusChanged { focused = it.isFocused }
            .toggleable(state.enabled, enabled = !busy, role = Role.Switch) { on ->
                if (state.setEnabled(on)) {
                    code = ""
                    note = null
                } else note = t("Could not save plugin changes.")
            }.padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("UltraMax", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Text(t("Playback fallback"), color = Color.LightGray, fontSize = 13.sp)
            }
            Switch(state.enabled, onCheckedChange = null, colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White, checkedTrackColor = Orange))
        }
        if (state.enabled) {
            if (state.configured) {
                Text(t("Connected"), color = Color.LightGray)
                Pill(t("Remove code")) {
                    if (!busy) scope.launch {
                        busy = true
                        try { disconnect(); note = null } finally { busy = false }
                    }
                }
            } else {
                codeField(code) { code = it }
                Pill(t(if (busy) "Connecting …" else "Confirm code"), primary = !busy) {
                    if (!busy) scope.launch {
                        busy = true
                        try {
                            note = connect(code)
                            if (state.configured) code = ""
                        } finally { busy = false }
                    }
                }
            }
        }
        note?.let { Text(it, color = Color.LightGray) }
    }
}
