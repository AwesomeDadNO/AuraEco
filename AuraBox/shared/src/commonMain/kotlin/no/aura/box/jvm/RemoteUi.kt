package no.aura.box.jvm

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import no.aura.box.t
import no.aura.box.ui.FilterButton
import no.aura.box.ui.Orange
import no.aura.cortex.AuraRemoteKey
import no.aura.cortex.CallError

private val RemoteCard = Color(0xFF322D2A)
private val RemoteKey = Color(0xFF433C38)
private val RemoteText = Color(0xFFEEF3F5)

/**
 * The remote button in the corner (phone, tablet, desktop; never on the TV) and the remote it opens. It steers a paired
 * AuraBox TV over AuraConnect: arrows, OK, back, home, playback, volume and typing into the TV's search field.
 */
@Composable
internal fun AuraRemoteButton(amp: AmpConnections, bottomInset: androidx.compose.ui.unit.Dp) {
    val targets = amp.remoteTargets
    if (targets.isEmpty()) return
    var open by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(end = 20.dp, bottom = bottomInset + 20.dp),
        contentAlignment = Alignment.BottomEnd) {
        Box(Modifier.size(56.dp).shadow(10.dp, CircleShape).clip(CircleShape).background(RemoteCard)
            .border(2.dp, Orange, CircleShape).clickable { open = true }, contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.SettingsRemote, t("Remote"), Modifier.size(28.dp), tint = RemoteText)
        }
    }
    if (open) AuraRemoteDialog(amp, targets) { open = false }
}

@Composable
private fun AuraRemoteDialog(amp: AmpConnections, targets: List<no.aura.cortex.AuraConnect.PairedDevice>, close: () -> Unit) {
    var target by remember { mutableStateOf(targets.first().deviceId) }
    val name = targets.firstOrNull { it.deviceId == target }?.name ?: targets.first().name
    var canType by remember(target) { mutableStateOf(false) }
    var showing by remember(target) { mutableStateOf<String?>(null) }
    var problem by remember(target) { mutableStateOf<String?>(null) }
    var text by remember(target) { mutableStateOf("") }
    LaunchedEffect(target) {
        // Away from home the TV is reached over Tailscale, through AuraCore's list of addresses.
        amp.reach(target)
        amp.remoteControl.hello(target) { info ->
            if (info == null) problem = t("%s does not answer. Is it on and on the same network?", name)
            else { canType = info.text; showing = info.showing; problem = null }
        }
    }
    fun explain(error: CallError?) = when (error) {
        null -> null
        CallError.NOT_ALLOWED -> t("This device may not control %s. Allow it on the TV under AuraConnect.", name)
        CallError.UNKNOWN_OPERATION -> t("%s cannot be used with a remote yet. Update AuraBox on it.", name)
        else -> t("%s does not answer. Is it on and on the same network?", name)
    }
    fun press(key: String, hold: Boolean = false) = amp.remoteControl.press(target, key, hold) { problem = explain(it.error) }

    Dialog(onDismissRequest = close) {
        Column(Modifier.widthIn(max = 360.dp).clip(RoundedCornerShape(36.dp)).background(RemoteCard).padding(22.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Tv, null, Modifier.size(22.dp), tint = Orange)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(name, color = RemoteText, fontWeight = FontWeight.Bold, fontSize = 17.sp, maxLines = 1)
                    showing?.let { Text(t("Showing %s", it), color = RemoteText.copy(alpha = 0.6f), fontSize = 13.sp, maxLines = 1) }
                }
                RoundKey(Icons.Rounded.Close, t("Close"), size = 40) { close() }
            }
            if (targets.size > 1) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                targets.forEach { d -> FilterButton(d.name, d.deviceId == target, selectedColor = Orange) { target = d.deviceId } }
            }
            problem?.let { Text(it, color = Color(0xFFFFB4A0), fontSize = 13.sp) }

            // The power row: home, back, menu.
            Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                RoundKey(Icons.AutoMirrored.Rounded.ArrowBack, t("Back")) { press(AuraRemoteKey.BACK) }
                RoundKey(Icons.Rounded.Home, t("Home")) { press(AuraRemoteKey.HOME) }
                RoundKey(Icons.Rounded.Menu, t("Menu")) { press(AuraRemoteKey.MENU) }
            }
            DPad(onKey = { press(it) }, onHoldOk = { press(AuraRemoteKey.OK, hold = true) })
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                RoundKey(Icons.Rounded.FastRewind, t("Rewind")) { press(AuraRemoteKey.REWIND) }
                RoundKey(Icons.Rounded.PlayArrow, t("Play or pause"), size = 60, primary = true) { press(AuraRemoteKey.PLAY_PAUSE) }
                RoundKey(Icons.Rounded.FastForward, t("Fast forward")) { press(AuraRemoteKey.FORWARD) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                RoundKey(Icons.Rounded.VolumeDown, t("Volume down")) { press(AuraRemoteKey.VOLUME_DOWN) }
                RoundKey(Icons.Rounded.VolumeOff, t("Mute")) { press(AuraRemoteKey.MUTE) }
                RoundKey(Icons.Rounded.VolumeUp, t("Volume up")) { press(AuraRemoteKey.VOLUME_UP) }
            }
            if (canType) {
                fun send() {
                    val value = text.trim()
                    if (value.isNotEmpty()) amp.remoteControl.type(target, value) { problem = explain(it.error); if (it.ok) text = "" }
                }
                OutlinedTextField(text, { text = it.take(no.aura.cortex.AuraRemoteTarget.MAX_TEXT) }, Modifier.fillMaxWidth(),
                    placeholder = { Text(t("Type on the TV")) }, singleLine = true, shape = CircleShape,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send), keyboardActions = KeyboardActions(onSend = { send() }),
                    trailingIcon = { IconButton(onClick = ::send) { Icon(Icons.AutoMirrored.Rounded.Send, t("Send"), tint = Orange) } },
                    colors = OutlinedTextFieldDefaults.colors(focusedTextColor = RemoteText, unfocusedTextColor = RemoteText,
                        focusedBorderColor = Orange, cursorColor = Orange))
            }
        }
    }
}

@Composable
private fun DPad(onKey: (String) -> Unit, onHoldOk: () -> Unit) {
    Box(Modifier.size(210.dp).clip(CircleShape).background(RemoteKey), contentAlignment = Alignment.Center) {
        @Composable fun Arrow(icon: ImageVector, label: String, key: String, align: Alignment) =
            Box(Modifier.fillMaxSize(), contentAlignment = align) {
                Box(Modifier.size(64.dp).clip(CircleShape).clickable { onKey(key) }, contentAlignment = Alignment.Center) {
                    Icon(icon, label, Modifier.size(34.dp), tint = RemoteText)
                }
            }
        Arrow(Icons.Rounded.KeyboardArrowUp, t("Up"), AuraRemoteKey.UP, Alignment.TopCenter)
        Arrow(Icons.Rounded.KeyboardArrowDown, t("Down"), AuraRemoteKey.DOWN, Alignment.BottomCenter)
        Arrow(Icons.Rounded.KeyboardArrowLeft, t("Left"), AuraRemoteKey.LEFT, Alignment.CenterStart)
        Arrow(Icons.Rounded.KeyboardArrowRight, t("Right"), AuraRemoteKey.RIGHT, Alignment.CenterEnd)
        // OK: Aura orange with light text (colour spec). A long press is a held OK (the TV's long-press menus).
        Box(Modifier.size(84.dp).clip(CircleShape).background(Orange)
            .combinedClickableCompat(onClick = { onKey(AuraRemoteKey.OK) }, onLongClick = onHoldOk), contentAlignment = Alignment.Center) {
            Text(t("OK"), color = RemoteText, fontWeight = FontWeight.Bold, fontSize = 20.sp)
        }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
private fun Modifier.combinedClickableCompat(onClick: () -> Unit, onLongClick: () -> Unit) =
    this.then(Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick))

@Composable
private fun RoundKey(icon: ImageVector, label: String, size: Int = 50, primary: Boolean = false, onClick: () -> Unit) {
    Box(Modifier.size(size.dp).clip(CircleShape).background(if (primary) Color.White else RemoteKey).clickable(onClick = onClick),
        contentAlignment = Alignment.Center) {
        Icon(icon, label, Modifier.size((size * 0.48f).dp), tint = if (primary) Color(0xFF0D0D0F) else RemoteText)
    }
}
