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
import kotlinx.coroutines.launch
import no.aura.box.t
import no.aura.box.ui.FilterButton
import no.aura.box.ui.Orange
import no.aura.connect.modules.remote.RemoteKey

private val RemoteCard = Color(0xFF322D2A)
private val RemoteKeyColor = Color(0xFF433C38)
private val RemoteText = Color(0xFFEEF3F5)

/**
 * The remote button in the corner (phone, tablet, desktop; never on the TV) and the remote it opens.
 * Steers a paired AuraBox TV over AuraConnect's [no.aura.connect.modules.remote.AuraRemoteModule].
 */
@Composable
internal fun AuraRemoteButton(amp: BoxConnections, bottomInset: androidx.compose.ui.unit.Dp) {
    val targets = amp.remoteTargets
    if (targets.isEmpty()) return
    var open by remember { mutableStateOf(false) }
    Box(
        Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(end = 20.dp, bottom = bottomInset + 20.dp),
        contentAlignment = Alignment.BottomEnd,
    ) {
        Box(
            Modifier.size(56.dp).shadow(10.dp, CircleShape).clip(CircleShape).background(RemoteCard)
                .border(2.dp, Orange, CircleShape).clickable { open = true },
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Rounded.SettingsRemote, t("Remote"), Modifier.size(28.dp), tint = RemoteText)
        }
    }
    if (open) AuraRemoteDialog(amp, targets) { open = false }
}

@Composable
private fun AuraRemoteDialog(amp: BoxConnections, targets: List<BoxPairedDevice>, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    var target by remember { mutableStateOf(targets.first().deviceId) }
    val name = targets.firstOrNull { it.deviceId == target }?.name ?: targets.first().name
    var problem by remember(target) { mutableStateOf<String?>(null) }
    var text by remember(target) { mutableStateOf("") }

    LaunchedEffect(target) {
        if (!amp.reach(target)) {
            problem = t("%s does not answer. Is it on and on the same network?", name)
        } else {
            problem = null
        }
    }

    fun press(key: RemoteKey, hold: Boolean = false) {
        scope.launch {
            val ok = amp.sendRemoteKey(target, key, hold)
            problem = if (ok) null else t("%s does not answer. Is it on and on the same network?", name)
        }
    }

    Dialog(onDismissRequest = close) {
        Column(
            Modifier.widthIn(max = 360.dp).clip(RoundedCornerShape(36.dp)).background(RemoteCard).padding(22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Tv, null, Modifier.size(22.dp), tint = Orange)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(name, color = RemoteText, fontWeight = FontWeight.Bold, fontSize = 17.sp, maxLines = 1)
                }
                RoundKey(Icons.Rounded.Close, t("Close"), size = 40) { close() }
            }
            if (targets.size > 1) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                targets.forEach { d -> FilterButton(d.name, d.deviceId == target, selectedColor = Orange) { target = d.deviceId } }
            }
            problem?.let { Text(it, color = Color(0xFFFFB4A0), fontSize = 13.sp) }

            Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                RoundKey(Icons.AutoMirrored.Rounded.ArrowBack, t("Back")) { press(RemoteKey.BACK) }
                RoundKey(Icons.Rounded.Home, t("Home")) { press(RemoteKey.HOME) }
                RoundKey(Icons.Rounded.Menu, t("Menu")) { press(RemoteKey.MENU) }
            }
            DPad(onKey = { press(it) }, onHoldOk = { press(RemoteKey.OK, hold = true) })
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                RoundKey(Icons.Rounded.FastRewind, t("Rewind")) { press(RemoteKey.REWIND) }
                RoundKey(Icons.Rounded.PlayArrow, t("Play or pause"), size = 60, primary = true) { press(RemoteKey.PLAY_PAUSE) }
                RoundKey(Icons.Rounded.FastForward, t("Fast forward")) { press(RemoteKey.FORWARD) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                RoundKey(Icons.Rounded.VolumeDown, t("Volume down")) { press(RemoteKey.VOLUME_DOWN) }
                RoundKey(Icons.Rounded.VolumeOff, t("Mute")) { press(RemoteKey.MUTE) }
                RoundKey(Icons.Rounded.VolumeUp, t("Volume up")) { press(RemoteKey.VOLUME_UP) }
            }
            fun sendText() {
                val value = text.trim()
                if (value.isNotEmpty()) {
                    scope.launch {
                        val ok = amp.sendRemoteText(target, value, submit = true)
                        if (ok) {
                            text = ""
                            problem = null
                        } else {
                            problem = t("%s does not answer. Is it on and on the same network?", name)
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it.take(120) },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    placeholder = { Text(t("Type on TV …")) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { sendText() }),
                )
                RoundKey(Icons.AutoMirrored.Rounded.Send, t("Send"), size = 44, primary = true) { sendText() }
            }
        }
    }
}

@Composable
private fun DPad(onKey: (RemoteKey) -> Unit, onHoldOk: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        RoundKey(Icons.Rounded.KeyboardArrowUp, t("Up")) { onKey(RemoteKey.UP) }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            RoundKey(Icons.Rounded.KeyboardArrowLeft, t("Left")) { onKey(RemoteKey.LEFT) }
            Box(
                Modifier.size(64.dp).clip(CircleShape).background(Orange)
                    .combinedClickable(onClick = { onKey(RemoteKey.OK) }, onLongClick = onHoldOk),
                contentAlignment = Alignment.Center,
            ) {
                Text("OK", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 16.sp)
            }
            RoundKey(Icons.Rounded.KeyboardArrowRight, t("Right")) { onKey(RemoteKey.RIGHT) }
        }
        RoundKey(Icons.Rounded.KeyboardArrowDown, t("Down")) { onKey(RemoteKey.DOWN) }
    }
}

@Composable
private fun RoundKey(
    icon: ImageVector,
    description: String,
    size: Int = 52,
    primary: Boolean = false,
    onClick: () -> Unit,
) {
    Box(
        Modifier.size(size.dp).clip(CircleShape)
            .background(if (primary) Orange else RemoteKeyColor)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, description, Modifier.size((size * 0.48f).dp), tint = RemoteText)
    }
}
