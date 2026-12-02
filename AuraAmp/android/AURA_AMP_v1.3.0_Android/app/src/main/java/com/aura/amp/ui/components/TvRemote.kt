package com.aura.amp.ui.components

import com.aura.amp.i18n.tr

import androidx.compose.foundation.ExperimentalFoundationApi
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
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.aura.amp.AuraConnectManager
import com.aura.amp.ui.theme.AuraOrange
import no.aura.cortex.AuraConnect
import no.aura.cortex.AuraCortex
import no.aura.cortex.AuraRemoteControl
import no.aura.cortex.AuraRemoteKey
import no.aura.cortex.AuraRemoteTarget
import no.aura.cortex.CallError

private val RemoteCard = Color(0xFF322D2A)
private val RemoteKey = Color(0xFF433C38)
private val RemoteText = Color(0xFFEEF3F5)

/** A device's tailnet addresses from AuraCore (empty without AuraCore or Tailscale). Matched by name and type; the
 *  device still has to prove who it is at the address, so a wrong match only fails. */
internal suspend fun tailnetAddresses(context: android.content.Context, name: String, type: String): List<String> =
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        runCatching {
            val base = com.aura.amp.data.UserPreferences.getAuraCoreServerUrl(context).trim().trimEnd('/')
            val token = com.aura.amp.data.UserPreferences.getAuraCoreAccessToken(context)
            if (base.isBlank() || token.isBlank()) return@runCatching emptyList()
            val conn = (java.net.URL("$base/api/v1/link/devices").openConnection() as java.net.HttpURLConnection).apply {
                connectTimeout = 4_000; readTimeout = 8_000
                setRequestProperty("Authorization", "Bearer $token")
            }
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            conn.disconnect()
            val devices = org.json.JSONObject(body).optJSONArray("devices") ?: return@runCatching emptyList()
            (0 until devices.length()).mapNotNull { devices.optJSONObject(it) }
                .filter { it.optString("name").equals(name, ignoreCase = true) && it.optString("type") == type }
                .flatMap { d -> d.optJSONArray("addresses")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty() }
        }.getOrDefault(emptyList())
    }

/** Paired AuraBox TVs this phone can steer (an empty list until AuraConnect has started). */
private fun remoteTvs(): List<AuraRemoteControl.Target> = runCatching {
    AuraRemoteControl(AuraCortex.connect).targets().filter { it.type == AuraConnect.DeviceType.TV }
}.getOrDefault(emptyList())

/**
 * The remote button in the corner: shown when this phone is paired with an AuraBox TV. It opens a TV remote
 * (arrows, OK, back, home, playback, volume, typing) that works over AuraConnect, the same pairing AuraPlay uses.
 */
@Composable
fun TvRemoteButton(bottomInset: Dp) {
    val paired by AuraConnectManager.pairedTvs.collectAsState()
    val tvs = remember(paired) { remoteTvs() }
    if (tvs.isEmpty()) return
    var open by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize().padding(end = 18.dp, bottom = bottomInset), contentAlignment = Alignment.BottomEnd) {
        Box(Modifier.size(52.dp).shadow(10.dp, CircleShape).clip(CircleShape).background(RemoteCard)
            .border(2.dp, AuraOrange, CircleShape).clickable { open = true }, contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.SettingsRemote, "TV remote", Modifier.size(26.dp), tint = RemoteText)
        }
    }
    if (open) TvRemoteSheet(tvs) { open = false }
}

@Composable
fun TvRemoteSheet(tvs: List<AuraRemoteControl.Target>, onDismiss: () -> Unit) {
    val control = remember { AuraRemoteControl(AuraCortex.connect) }
    val haptic = LocalHapticFeedback.current
    val context = androidx.compose.ui.platform.LocalContext.current
    var target by remember { mutableStateOf(tvs.first()) }
    var canType by remember(target) { mutableStateOf(false) }
    var showing by remember(target) { mutableStateOf<String?>(null) }
    var problem by remember(target) { mutableStateOf<String?>(null) }
    var text by remember(target) { mutableStateOf("") }
    val name = target.name
    LaunchedEffect(target) {
        // Reach the TV first: at home directly, away from home over Tailscale at the addresses AuraCore knows for it.
        val addresses = tailnetAddresses(context, target.name, target.type.name)
        AuraCortex.connect.connectVia(target.deviceId, addresses) {
            control.hello(target.deviceId) { info ->
                if (info == null) problem = "$name does not answer. Is it on and on the same network?"
                else { canType = info.text; showing = info.showing; problem = null }
            }
        }
    }
    fun explain(error: CallError?) = when (error) {
        null -> null
        CallError.NOT_ALLOWED -> tr("This phone may not control %s. Allow it on the TV under AuraConnect.", name)
        CallError.UNKNOWN_OPERATION -> tr("%s cannot be used with a remote yet. Update AuraBox on it.", name)
        else -> tr("%s does not answer. Is it on and on the same network?", name)
    }
    fun press(key: String, hold: Boolean = false) {
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        control.press(target.deviceId, key, hold) { problem = explain(it.error) }
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().clickable(onClick = onDismiss), contentAlignment = Alignment.BottomCenter) {
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp)).background(RemoteCard)
                .clickable(enabled = false) {}.navigationBarsPadding().imePadding().padding(22.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Tv, null, Modifier.size(22.dp), tint = AuraOrange)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(name, color = RemoteText, fontWeight = FontWeight.Bold, fontSize = 17.sp, maxLines = 1)
                        showing?.let { Text(tr("Showing %s", it), color = RemoteText.copy(alpha = 0.6f), fontSize = 13.sp, maxLines = 1) }
                    }
                    RoundKey(Icons.Filled.Close, "Close", size = 40) { onDismiss() }
                }
                if (tvs.size > 1) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    tvs.forEach { tv ->
                        val chosen = tv.deviceId == target.deviceId
                        Text(tv.name, color = RemoteText, fontSize = 14.sp, modifier = Modifier.clip(CircleShape)
                            .background(if (chosen) AuraOrange else RemoteKey).clickable { target = tv }
                            .padding(horizontal = 16.dp, vertical = 8.dp))
                    }
                }
                problem?.let { Text(it, color = Color(0xFFFFB4A0), fontSize = 13.sp) }
                Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                    RoundKey(Icons.AutoMirrored.Filled.ArrowBack, "Back") { press(AuraRemoteKey.BACK) }
                    RoundKey(Icons.Filled.Home, "Home") { press(AuraRemoteKey.HOME) }
                    RoundKey(Icons.Filled.Menu, "Menu") { press(AuraRemoteKey.MENU) }
                }
                DPad(onKey = { press(it) }, onHoldOk = { press(AuraRemoteKey.OK, hold = true) })
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    RoundKey(Icons.Filled.FastRewind, "Rewind") { press(AuraRemoteKey.REWIND) }
                    RoundKey(Icons.Filled.PlayArrow, "Play or pause", size = 60, primary = true) { press(AuraRemoteKey.PLAY_PAUSE) }
                    RoundKey(Icons.Filled.FastForward, "Fast forward") { press(AuraRemoteKey.FORWARD) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    RoundKey(Icons.AutoMirrored.Filled.VolumeDown, "Volume down") { press(AuraRemoteKey.VOLUME_DOWN) }
                    RoundKey(Icons.AutoMirrored.Filled.VolumeOff, "Mute") { press(AuraRemoteKey.MUTE) }
                    RoundKey(Icons.AutoMirrored.Filled.VolumeUp, "Volume up") { press(AuraRemoteKey.VOLUME_UP) }
                }
                if (canType) {
                    fun send() {
                        val value = text.trim()
                        if (value.isNotEmpty()) control.type(target.deviceId, value) { problem = explain(it.error); if (it.ok) text = "" }
                    }
                    OutlinedTextField(text, { text = it.take(AuraRemoteTarget.MAX_TEXT) }, Modifier.fillMaxWidth(),
                        placeholder = { Text(tr("Type on the TV")) }, singleLine = true, shape = CircleShape,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send), keyboardActions = KeyboardActions(onSend = { send() }),
                        trailingIcon = { IconButton(onClick = ::send) { Icon(Icons.AutoMirrored.Filled.Send, "Send", tint = AuraOrange) } },
                        colors = OutlinedTextFieldDefaults.colors(focusedTextColor = RemoteText, unfocusedTextColor = RemoteText,
                            focusedBorderColor = AuraOrange, cursorColor = AuraOrange))
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DPad(onKey: (String) -> Unit, onHoldOk: () -> Unit) {
    Box(Modifier.size(220.dp).clip(CircleShape).background(RemoteKey), contentAlignment = Alignment.Center) {
        @Composable fun Arrow(icon: ImageVector, label: String, key: String, align: Alignment) =
            Box(Modifier.fillMaxSize(), contentAlignment = align) {
                Box(Modifier.size(68.dp).clip(CircleShape).clickable { onKey(key) }, contentAlignment = Alignment.Center) {
                    Icon(icon, label, Modifier.size(36.dp), tint = RemoteText)
                }
            }
        Arrow(Icons.Filled.KeyboardArrowUp, "Up", AuraRemoteKey.UP, Alignment.TopCenter)
        Arrow(Icons.Filled.KeyboardArrowDown, "Down", AuraRemoteKey.DOWN, Alignment.BottomCenter)
        Arrow(Icons.Filled.KeyboardArrowLeft, "Left", AuraRemoteKey.LEFT, Alignment.CenterStart)
        Arrow(Icons.Filled.KeyboardArrowRight, "Right", AuraRemoteKey.RIGHT, Alignment.CenterEnd)
        // OK: Aura orange with light text. A long press is a held OK.
        Box(Modifier.size(88.dp).clip(CircleShape).background(AuraOrange)
            .combinedClickable(onClick = { onKey(AuraRemoteKey.OK) }, onLongClick = onHoldOk), contentAlignment = Alignment.Center) {
            Text(tr("OK"), color = RemoteText, fontWeight = FontWeight.Bold, fontSize = 20.sp)
        }
    }
}

@Composable
private fun RoundKey(icon: ImageVector, label: String, size: Int = 50, primary: Boolean = false, onClick: () -> Unit) {
    Box(Modifier.size(size.dp).clip(CircleShape).background(if (primary) Color.White else RemoteKey).clickable(onClick = onClick),
        contentAlignment = Alignment.Center) {
        Icon(icon, label, Modifier.size((size * 0.48f).dp), tint = if (primary) Color(0xFF0D0D0F) else RemoteText)
    }
}
