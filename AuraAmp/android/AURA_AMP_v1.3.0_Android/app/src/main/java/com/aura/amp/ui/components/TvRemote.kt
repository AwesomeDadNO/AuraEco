package com.aura.amp.ui.components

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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.aura.amp.AuraConnectManager
import com.aura.amp.i18n.tr
import com.aura.amp.ui.theme.AuraOrange
import kotlinx.coroutines.launch
import no.aura.connect.model.NodeEndpoint
import no.aura.connect.model.Platform
import no.aura.connect.modules.remote.RemoteKey
import no.aura.connect.transport.DiscoveryProvider

private val RemoteCard = Color(0xFF322D2A)
private val RemoteKeyColor = Color(0xFF433C38)
private val RemoteText = Color(0xFFEEF3F5)
private const val MAX_REMOTE_TEXT = 240

/** A device's tailnet addresses from AuraCore (empty without AuraCore or Tailscale). */
internal suspend fun tailnetAddresses(context: android.content.Context, name: String, type: String): List<String> =
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        runCatching {
            val base = com.aura.amp.data.UserPreferences.getAuraCoreServerUrl(context).trim().trimEnd('/')
            val token = com.aura.amp.data.UserPreferences.getAuraCoreAccessToken(context)
            if (base.isBlank() || token.isBlank()) return@runCatching emptyList()
            val conn = com.aura.amp.repository.AuraCoreTls.openProtected(java.net.URL("$base/api/v1/link/devices")).apply {
                connectTimeout = 4_000; readTimeout = 8_000
                setRequestProperty("Authorization", "Bearer $token")
            }
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            conn.disconnect()
            val devices = org.json.JSONObject(body).optJSONArray("devices") ?: return@runCatching emptyList()
            (0 until devices.length()).mapNotNull { devices.optJSONObject(it) }
                .filter { it.optString("name").equals(name, ignoreCase = true) && it.optString("type").equals(type, ignoreCase = true) }
                .flatMap { d -> d.optJSONArray("addresses")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty() }
        }.getOrDefault(emptyList())
    }

data class RemoteTvTarget(
    val deviceId: String,
    val name: String,
    val platform: Platform,
)

private fun remoteTvs(paired: List<AuraConnectManager.PairedTv>): List<RemoteTvTarget> =
    paired.filter {
        it.device.platform == Platform.ANDROID_TV ||
            it.device.platform == Platform.DESKTOP_MACOS ||
            it.device.platform == Platform.DESKTOP_LINUX ||
            it.device.platform == Platform.DESKTOP_WINDOWS
    }.map { RemoteTvTarget(it.deviceId, it.name, it.device.platform) }

/**
 * The remote button in the corner: shown when this phone is paired with a TV over AuraConnect.
 * Sends `remote.key` and `remote.text` commands over the single encrypted AuraConnect channel.
 */
@Composable
fun TvRemoteButton(bottomInset: Dp) {
    val paired by AuraConnectManager.pairedTvs.collectAsState()
    val tvs = remember(paired) { remoteTvs(paired) }
    if (tvs.isEmpty()) return
    var open by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize().padding(end = 18.dp, bottom = bottomInset), contentAlignment = Alignment.BottomEnd) {
        Box(
            Modifier.size(52.dp).shadow(10.dp, CircleShape).clip(CircleShape).background(RemoteCard)
                .border(2.dp, AuraOrange, CircleShape).clickable { open = true },
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Filled.SettingsRemote, "TV remote", Modifier.size(26.dp), tint = RemoteText)
        }
    }
    if (open) TvRemoteSheet(tvs) { open = false }
}

@Composable
fun TvRemoteSheet(tvs: List<RemoteTvTarget>, onDismiss: () -> Unit) {
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var target by remember { mutableStateOf(tvs.first()) }
    var problem by remember(target) { mutableStateOf<String?>(null) }
    var text by remember(target) { mutableStateOf("") }
    val name = target.name

    LaunchedEffect(target) {
        val node = AuraConnectManager.node ?: return@LaunchedEffect
        var connected = node.connectToPairedPeer(target.deviceId).isSuccess
        if (!connected) {
            val addrs = tailnetAddresses(context, target.name, target.platform.name)
            for (addr in addrs) {
                val host = addr.substringBefore(":")
                val port = addr.substringAfter(":", "").toIntOrNull() ?: NodeEndpoint.DEFAULT_PORT
                val ep = NodeEndpoint(host, port, DiscoveryProvider.isTailscaleHost(host))
                if (node.connectToPairedPeer(target.deviceId, ep).isSuccess) {
                    connected = true
                    break
                }
            }
        }
        problem = if (connected) null else tr("%s does not answer. Is it on and on the same network?", name)
    }

    fun press(key: RemoteKey, hold: Boolean = false) {
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        scope.launch {
            val ok = AuraConnectManager.remoteModule?.sendKey(target.deviceId, key, hold) == true
            problem = if (ok) null else tr("%s does not answer. Is it on and on the same network?", name)
        }
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().clickable(onClick = onDismiss), contentAlignment = Alignment.BottomCenter) {
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp)).background(RemoteCard)
                    .clickable(enabled = false) {}.navigationBarsPadding().imePadding().padding(22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Tv, null, Modifier.size(22.dp), tint = AuraOrange)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(name, color = RemoteText, fontWeight = FontWeight.Bold, fontSize = 17.sp, maxLines = 1)
                    }
                    RoundKey(Icons.Filled.Close, "Close", size = 40) { onDismiss() }
                }
                if (tvs.size > 1) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    tvs.forEach { tv ->
                        val chosen = tv.deviceId == target.deviceId
                        Text(
                            tv.name,
                            color = RemoteText,
                            fontSize = 14.sp,
                            modifier = Modifier.clip(CircleShape)
                                .background(if (chosen) AuraOrange else RemoteKeyColor)
                                .clickable { target = tv }
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                    }
                }
                problem?.let { Text(it, color = Color(0xFFFFB4A0), fontSize = 13.sp) }
                Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                    RoundKey(Icons.AutoMirrored.Filled.ArrowBack, "Back") { press(RemoteKey.BACK) }
                    RoundKey(Icons.Filled.Home, "Home") { press(RemoteKey.HOME) }
                    RoundKey(Icons.Filled.Menu, "Menu") { press(RemoteKey.MENU) }
                }
                DPad(onKey = { press(it) }, onHoldOk = { press(RemoteKey.OK, hold = true) })
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    RoundKey(Icons.Filled.FastRewind, "Rewind") { press(RemoteKey.REWIND) }
                    RoundKey(Icons.Filled.PlayArrow, "Play or pause", size = 60, primary = true) { press(RemoteKey.PLAY_PAUSE) }
                    RoundKey(Icons.Filled.FastForward, "Fast forward") { press(RemoteKey.FORWARD) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    RoundKey(Icons.AutoMirrored.Filled.VolumeDown, "Volume down") { press(RemoteKey.VOLUME_DOWN) }
                    RoundKey(Icons.AutoMirrored.Filled.VolumeOff, "Mute") { press(RemoteKey.MUTE) }
                    RoundKey(Icons.AutoMirrored.Filled.VolumeUp, "Volume up") { press(RemoteKey.VOLUME_UP) }
                }
                fun sendText() {
                    val value = text.trim()
                    if (value.isNotEmpty()) {
                        scope.launch {
                            val ok = AuraConnectManager.remoteModule?.sendText(target.deviceId, value, submit = true) == true
                            if (ok) {
                                text = ""
                                problem = null
                            } else {
                                problem = tr("%s does not answer. Is it on and on the same network?", name)
                            }
                        }
                    }
                }
                OutlinedTextField(
                    text,
                    { text = it.take(MAX_REMOTE_TEXT) },
                    Modifier.fillMaxWidth(),
                    placeholder = { Text(tr("Type on the TV")) },
                    singleLine = true,
                    shape = CircleShape,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { sendText() }),
                    trailingIcon = { IconButton(onClick = ::sendText) { Icon(Icons.AutoMirrored.Filled.Send, "Send", tint = AuraOrange) } },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = RemoteText,
                        unfocusedTextColor = RemoteText,
                        focusedBorderColor = AuraOrange,
                        cursorColor = AuraOrange,
                    ),
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DPad(onKey: (RemoteKey) -> Unit, onHoldOk: () -> Unit) {
    Box(Modifier.size(220.dp).clip(CircleShape).background(RemoteKeyColor), contentAlignment = Alignment.Center) {
        @Composable
        fun Arrow(icon: ImageVector, label: String, key: RemoteKey, align: Alignment) =
            Box(Modifier.fillMaxSize(), contentAlignment = align) {
                Box(Modifier.size(68.dp).clip(CircleShape).clickable { onKey(key) }, contentAlignment = Alignment.Center) {
                    Icon(icon, label, Modifier.size(36.dp), tint = RemoteText)
                }
            }
        Arrow(Icons.Filled.KeyboardArrowUp, "Up", RemoteKey.UP, Alignment.TopCenter)
        Arrow(Icons.Filled.KeyboardArrowDown, "Down", RemoteKey.DOWN, Alignment.BottomCenter)
        Arrow(Icons.Filled.KeyboardArrowLeft, "Left", RemoteKey.LEFT, Alignment.CenterStart)
        Arrow(Icons.Filled.KeyboardArrowRight, "Right", RemoteKey.RIGHT, Alignment.CenterEnd)
        Box(
            Modifier.size(88.dp).clip(CircleShape).background(AuraOrange)
                .combinedClickable(onClick = { onKey(RemoteKey.OK) }, onLongClick = onHoldOk),
            contentAlignment = Alignment.Center,
        ) {
            Text(tr("OK"), color = RemoteText, fontWeight = FontWeight.Bold, fontSize = 20.sp)
        }
    }
}

@Composable
private fun RoundKey(icon: ImageVector, label: String, size: Int = 50, primary: Boolean = false, onClick: () -> Unit) {
    Box(
        Modifier.size(size.dp).clip(CircleShape).background(if (primary) Color.White else RemoteKeyColor).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, label, Modifier.size((size * 0.48f).dp), tint = if (primary) Color(0xFF0D0D0F) else RemoteText)
    }
}
