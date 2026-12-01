package com.aura.amp.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.aura.amp.AuraConnectManager
import com.aura.amp.AuraConnectManager.Phase
import com.aura.amp.player.RepeatMode
import com.aura.amp.ui.theme.*
import kotlinx.coroutines.delay

/**
 * AURA Connect (v1, canonical `feat/aura-connect-protocol`): finds AuraAmp TVs on the Wi-Fi by itself, connects with the 6-digit code the
 * TV shows (approve on the TV), then works as a live remote for the TV — and everything you play in AuraAmp goes to the TV.
 */
@Composable
fun AuraConnectRemoteSheet(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val connectedTo by AuraConnectManager.connectedTo.collectAsState()
    LaunchedEffect(Unit) { AuraConnectManager.init(context) }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().clickable(onClick = onDismiss), contentAlignment = Alignment.BottomCenter) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(0.88f)
                    .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                    .border(1.dp, AuraBorderGlass, RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                    .clickable(enabled = false) {},
                color = AuraCard
            ) {
                Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(22.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Box(Modifier.width(40.dp).height(4.dp).clip(CircleShape).background(AuraTextSecondary).align(Alignment.CenterHorizontally))
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Cast, contentDescription = null, tint = AuraOrangeAccent)
                        Spacer(Modifier.width(10.dp))
                        Text("AURA Connect", style = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary), modifier = Modifier.weight(1f))
                        IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, contentDescription = "Close", tint = AuraTextSecondary) }
                    }
                    DeviceSwitcher()
                    val tv = connectedTo
                    val paired by AuraConnectManager.pairedTvs.collectAsState()
                    var pairNew by remember { mutableStateOf(false) }
                    when {
                        tv != null -> RemotePanel(tv)
                        paired.isEmpty() || pairNew -> ConnectPanel()
                        else -> Text("Pair another TV", style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Bold, color = AuraOrangeAccent),
                            modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { pairNew = true }.padding(6.dp))
                    }
                }
            }
        }
    }
}

/**
 * "Play on": this phone or any paired TV. One tap moves the music (queue + position) — no code, the pairing stays.
 * Forgetting a TV is separate, so switching never undoes a pairing by accident.
 */
@Composable
private fun DeviceSwitcher() {
    val tvs by AuraConnectManager.pairedTvs.collectAsState()
    val active by AuraConnectManager.connectedTo.collectAsState()
    var confirmForget by remember { mutableStateOf<AuraConnectManager.PairedTv?>(null) }
    if (tvs.isEmpty()) return

    Text("Play on", style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary))
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SwitchRow(Icons.Default.PhoneAndroid, "This phone", if (active == null) "Playing here" else "Tap to move the music here",
            selected = active == null, onClick = { AuraConnectManager.playOnPhone() }, onForget = null)
        tvs.forEach { tv ->
            val on = active != null && active?.host == tv.device.host
            SwitchRow(Icons.Default.Tv, tv.name, if (on) "Playing on the TV" else "Paired · tap to play here",
                selected = on, onClick = { AuraConnectManager.playOn(tv) }, onForget = { confirmForget = tv })
        }
    }
    confirmForget?.let { tv ->
        AlertDialog(
            onDismissRequest = { confirmForget = null },
            containerColor = AuraCard,
            title = { Text("Forget ${tv.name}?", color = AuraTextPrimary, fontWeight = FontWeight.Bold) },
            text = { Text("You'll need the 6-digit code from the TV to pair again.", color = AuraTextSecondary) },
            confirmButton = { TextButton(onClick = { AuraConnectManager.forget(tv); confirmForget = null }) { Text("Forget", color = Color(0xFFE74C3C)) } },
            dismissButton = { TextButton(onClick = { confirmForget = null }) { Text("Cancel", color = AuraTextSecondary) } },
        )
    }
}

@Composable
private fun SwitchRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, subtitle: String,
    selected: Boolean, onClick: () -> Unit, onForget: (() -> Unit)?,
) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
            .background(if (selected) AuraSurfaceVariant else Color.Transparent)
            .border(1.dp, if (selected) AuraOrangeAccent else AuraBorderGlass, RoundedCornerShape(16.dp))
            .clickable(enabled = !selected, onClick = onClick).padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(icon, contentDescription = null, tint = if (selected) AuraOrangeAccent else Color.White)
        Column(Modifier.weight(1f)) {
            Text(title, style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, style = TextStyle(fontSize = 11.sp, color = if (selected) AuraOrangeAccent else AuraTextSecondary))
        }
        if (selected) Icon(Icons.Default.CheckCircle, contentDescription = "Active", tint = AuraOrangeAccent)
        else if (onForget != null) Text("Forget", style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary),
            modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onForget).padding(6.dp))
    }
}

@Composable
private fun RemotePanel(tv: AuraConnectManager.Device) {
    val remote by AuraConnectManager.remote.collectAsState()
    val message by AuraConnectManager.message.collectAsState()
    // Smooth progress between the TV's status updates (~every 2.5 s).
    var tick by remember { mutableLongStateOf(0L) }
    LaunchedEffect(remote) { tick = 0; while (remote?.playing == true) { delay(500); tick += 500 } }
    val r = remote
    val duration = r?.durationMs ?: 0
    val position = ((r?.positionMs ?: 0) + tick).coerceAtMost(duration.coerceAtLeast(0))

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(DownloadedGreen))
            Spacer(Modifier.width(8.dp))
            Text("Now playing on ${tv.name}", style = TextStyle(fontSize = 13.sp, color = AuraTextSecondary), modifier = Modifier.weight(1f))
        }

        // Now playing on the TV
        Box(
            Modifier.fillMaxWidth().aspectRatio(1.6f).clip(RoundedCornerShape(20.dp)).background(AuraSurfaceVariant),
            contentAlignment = Alignment.Center
        ) {
            if (!r?.artwork.isNullOrBlank()) {
                AsyncImage(model = r!!.artwork, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            } else Icon(Icons.Default.Tv, contentDescription = null, tint = AuraTextSecondary, modifier = Modifier.size(56.dp))
        }
        Text(r?.title?.ifBlank { null } ?: if (r == null) "Connecting…" else "Nothing playing on the TV",
            style = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary), maxLines = 1, overflow = TextOverflow.Ellipsis)
        r?.artist?.ifBlank { null }?.let { Text(it, style = TextStyle(fontSize = 14.sp, color = AuraTextSecondary), maxLines = 1) }

        if (duration > 0) {
            LinearProgressIndicator(
                progress = { position.toFloat() / duration },
                modifier = Modifier.fillMaxWidth().height(4.dp).clip(CircleShape),
                color = AuraOrangeAccent, trackColor = AuraBorderGlass
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(fmt(position), style = TextStyle(fontSize = 11.sp, color = AuraTextSecondary))
                Text(fmt(duration), style = TextStyle(fontSize = 11.sp, color = AuraTextSecondary))
            }
        }

        val shuffleOn = r?.shuffle == true
        val repeatMode = r?.repeatMode ?: RepeatMode.OFF
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { AuraConnectManager.setShuffle(!shuffleOn) }, modifier = Modifier.size(48.dp)) {
                Icon(
                    Icons.Default.Shuffle,
                    contentDescription = if (shuffleOn) "Shuffle on" else "Shuffle off",
                    tint = if (shuffleOn) AuraOrangeAccent else AuraTextSecondary,
                    modifier = Modifier.size(24.dp),
                )
            }
            IconButton(onClick = { AuraConnectManager.previous() }, modifier = Modifier.size(56.dp)) {
                Icon(Icons.Default.SkipPrevious, contentDescription = "Previous", tint = AuraTextPrimary, modifier = Modifier.size(36.dp))
            }
            Box(
                Modifier.size(68.dp).clip(CircleShape).background(AuraOrangeAccent).clickable { AuraConnectManager.togglePlay() },
                contentAlignment = Alignment.Center
            ) {
                Icon(if (r?.playing == true) Icons.Default.Pause else Icons.Default.PlayArrow, contentDescription = "Play/Pause",
                    tint = AuraOnAccent, modifier = Modifier.size(36.dp))
            }
            IconButton(onClick = { AuraConnectManager.next() }, modifier = Modifier.size(56.dp)) {
                Icon(Icons.Default.SkipNext, contentDescription = "Next", tint = AuraTextPrimary, modifier = Modifier.size(36.dp))
            }
            IconButton(onClick = { AuraConnectManager.cycleRepeat() }, modifier = Modifier.size(48.dp)) {
                Icon(
                    imageVector = if (repeatMode == RepeatMode.ONE) Icons.Default.RepeatOne else Icons.Default.Repeat,
                    contentDescription = when (repeatMode) {
                        RepeatMode.OFF -> "Repeat off"
                        RepeatMode.ALL -> "Repeat playlist"
                        RepeatMode.ONE -> "Repeat 1"
                    },
                    tint = if (repeatMode == RepeatMode.OFF) AuraTextSecondary else AuraOrangeAccent,
                    modifier = Modifier.size(24.dp),
                )
            }
        }
        val modeBadges = buildList {
            if (shuffleOn) add("Shuffle")
            when (repeatMode) {
                RepeatMode.ALL -> add("Repeat playlist")
                RepeatMode.ONE -> add("Repeat 1 song")
                RepeatMode.OFF -> Unit
            }
        }
        if (modeBadges.isNotEmpty()) {
            Text(
                modeBadges.joinToString(" · "),
                style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = AuraOrangeAccent),
                modifier = Modifier.align(Alignment.CenterHorizontally),
            )
        }

        SendPlaylistsSection(tv)

        // The TV's queue
        val queue = r?.queue.orEmpty()
        Text("Up next on the TV (${queue.size}/${AuraConnectManager.TV_QUEUE_LIMIT})",
            style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary))
        if (queue.isEmpty()) {
            Text("Play something in AuraAmp — it's sent to the TV.", style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary))
        } else {
            queue.take(20).forEachIndexed { i, (title, artist) ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${i + 1}", style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary, fontWeight = FontWeight.Bold), modifier = Modifier.width(26.dp))
                    Column(Modifier.weight(1f)) {
                        Text(title, style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (artist.isNotBlank()) Text(artist, style = TextStyle(fontSize = 11.sp, color = AuraTextSecondary), maxLines = 1)
                    }
                }
            }
            if (queue.size > 20) Text("+ ${queue.size - 20} more", style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary))
        }
        message?.takeIf { it != "Connected" }?.let { Text(it, style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary)) }
    }
}

/** Pick Liked Songs / playlists and copy them to the TV's active profile (local network only, metadata only). */
@Composable
private fun SendPlaylistsSection(tv: AuraConnectManager.Device) {
    val liked by com.aura.amp.data.PlaylistManager.likedTracks.collectAsState()
    val playlists by com.aura.amp.data.PlaylistManager.userPlaylists.collectAsState()
    val songsByList by com.aura.amp.data.PlaylistManager.playlistTracks.collectAsState()
    val progress by AuraConnectManager.sendProgress.collectAsState()
    val remote by AuraConnectManager.remote.collectAsState() // recomposes with the session, so canSendPlaylists stays fresh
    var open by remember { mutableStateOf(false) }
    var withLiked by remember { mutableStateOf(true) }
    var chosen by remember { mutableStateOf(setOf<String>()) }

    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(AuraSurfaceVariant)
            .border(1.dp, AuraBorderGlass, RoundedCornerShape(18.dp)).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(Modifier.fillMaxWidth().clickable { open = !open }, verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.PlaylistAdd, contentDescription = null, tint = AuraOrangeAccent)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text("Send playlists to ${tv.name}", style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary))
                Text("Copies them into the TV's current profile. Nothing on the TV is deleted.",
                    style = TextStyle(fontSize = 11.sp, color = AuraTextSecondary))
            }
            Icon(if (open) Icons.Default.ExpandLess else Icons.Default.ExpandMore, contentDescription = null, tint = AuraTextPrimary)
        }
        if (!open) return@Column
        if (remote != null && !AuraConnectManager.canSendPlaylists) {
            Text("This TV can't receive playlists yet — update AuraAmp on the TV.", style = TextStyle(fontSize = 12.sp, color = Color(0xFFE74C3C)))
            return@Column
        }
        @Composable
        fun pick(label: String, sub: String, checked: Boolean, onChange: (Boolean) -> Unit) {
            Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }, verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = checked, onCheckedChange = onChange, colors = CheckboxDefaults.colors(checkedColor = AuraOrangeAccent))
                Column(Modifier.weight(1f)) {
                    Text(label, style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(sub, style = TextStyle(fontSize = 11.sp, color = AuraTextSecondary))
                }
            }
        }
        if (liked.isNotEmpty()) pick("Liked Songs", "${liked.size} songs", withLiked) { withLiked = it }
        playlists.forEach { pl ->
            val n = songsByList[pl.id]?.size ?: 0
            if (n > 0) pick(pl.name, "$n songs", pl.id in chosen) { on -> chosen = if (on) chosen + pl.id else chosen - pl.id }
        }
        if (liked.isEmpty() && playlists.none { (songsByList[it.id]?.size ?: 0) > 0 }) {
            Text("You have no playlists or liked songs yet.", style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary))
        }
        val p = progress
        if (p != null) {
            LinearProgressIndicator(progress = { if (p.second == 0) 0f else p.first.toFloat() / p.second },
                modifier = Modifier.fillMaxWidth().height(4.dp).clip(CircleShape), color = AuraOrangeAccent, trackColor = AuraBorderGlass)
        }
        val count = chosen.size + if (withLiked && liked.isNotEmpty()) 1 else 0
        Button(
            onClick = {
                val lists = playlists.filter { it.id in chosen }.map { Triple(it.id, it.name, songsByList[it.id].orEmpty()) }
                AuraConnectManager.sendPlaylists(lists, if (withLiked) liked else null)
            },
            enabled = p == null && count > 0,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = AuraOrangeAccent),
            shape = RoundedCornerShape(14.dp)
        ) { Text(if (p != null) "Sending… ${p.first}/${p.second}" else "Send $count to the TV", fontWeight = FontWeight.Bold, color = AuraOnAccent) }
    }
}

@Composable
private fun ConnectPanel() {
    val devices by AuraConnectManager.devices.collectAsState()
    val selected by AuraConnectManager.selected.collectAsState()
    val phase by AuraConnectManager.phase.collectAsState()
    val message by AuraConnectManager.message.collectAsState()
    var code by remember { mutableStateOf("") }
    var sendArl by remember { mutableStateOf(false) }
    var manual by remember { mutableStateOf("") }
    var showManual by remember { mutableStateOf(false) }
    val hasArl = remember { AuraConnectManager.savedArl() != null }
    val sasCode by AuraConnectManager.sas.collectAsState()
    val busy = phase == Phase.CONNECTING || phase == Phase.AWAITING_APPROVAL || phase == Phase.CONFIRM_SAS
    DisposableEffect(Unit) {
        AuraConnectManager.setConnectScreenVisible(true)
        onDispose { AuraConnectManager.setConnectScreenVisible(false) }
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Pick a TV, desktop or pad on this Wi-Fi and tap Connect. Both screens show the same number — check it, then allow on the other device.",
            style = TextStyle(fontSize = 13.sp, color = AuraTextSecondary))

        // TVs found automatically
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("TVs on this Wi-Fi", style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary), modifier = Modifier.weight(1f))
            if (phase == Phase.SCANNING) CircularProgressIndicator(Modifier.size(16.dp), color = AuraOrangeAccent, strokeWidth = 2.dp)
            else Text("Search again", style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Bold, color = AuraOrangeAccent),
                modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { AuraConnectManager.scan() }.padding(6.dp))
        }
        if (devices.isEmpty()) {
            Text(if (phase == Phase.SCANNING) "Searching…" else "No TV found. Make sure AuraAmp is open on the TV and both are on the same Wi-Fi.",
                style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary))
        }
        devices.forEach { d ->
            val on = selected?.host == d.host && selected?.port == d.port
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                    .background(if (on) AuraSurfaceVariant else Color.Transparent)
                    .border(1.dp, if (on) AuraOrangeAccent else AuraBorderGlass, RoundedCornerShape(16.dp))
                    .clickable(enabled = !busy) { AuraConnectManager.select(d) }.padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(Icons.Default.Tv, contentDescription = null, tint = if (on) AuraOrangeAccent else Color.White)
                Column(Modifier.weight(1f)) {
                    Text(d.name, style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(d.host, style = TextStyle(fontSize = 11.sp, color = AuraTextSecondary))
                }
                if (on) Icon(Icons.Default.CheckCircle, contentDescription = "Selected", tint = AuraOrangeAccent)
            }
        }
        Text(if (showManual) "Hide manual address" else "TV not listed? Enter its address",
            style = TextStyle(fontSize = 12.sp, color = AuraOrangeAccent),
            modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { showManual = !showManual }.padding(4.dp))
        if (showManual) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = manual, onValueChange = { manual = it.take(25) }, singleLine = true,
                    placeholder = { Text("192.168.1.20:41234", color = AuraTextSecondary) }, modifier = Modifier.weight(1f),
                    colors = fieldColors()
                )
                Button(onClick = { if (AuraConnectManager.addManual(manual) != null) showManual = false },
                    colors = ButtonDefaults.buttonColors(containerColor = AuraSurfaceVariant)) { Text("Add", color = AuraTextPrimary) }
            }
        }

        // Code from the TV
        OutlinedTextField(
            value = code, onValueChange = { v -> code = v.filter { it.isDigit() }.take(6) }, singleLine = true,
            label = { Text("Code from the TV (optional)") },
            textStyle = TextStyle(fontSize = 24.sp, fontFamily = FontFamily.Monospace, color = AuraTextPrimary, textAlign = TextAlign.Center, letterSpacing = 6.sp),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
            modifier = Modifier.fillMaxWidth(), enabled = !busy, colors = fieldColors()
        )
        if (hasArl) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable(enabled = !busy) { sendArl = !sendArl }) {
                Checkbox(checked = sendArl, onCheckedChange = { sendArl = it }, enabled = !busy,
                    colors = CheckboxDefaults.colors(checkedColor = AuraOrangeAccent))
                Text("Also send my Deezer sign-in (ARL) to the TV", style = TextStyle(fontSize = 13.sp, color = AuraTextPrimary))
            }
        }
        Button(
            onClick = { selected?.let { AuraConnectManager.connect(it, code, sendArl) } },
            enabled = !busy && selected != null && (code.isEmpty() || code.length == 6),
            modifier = Modifier.fillMaxWidth().height(50.dp),
            colors = ButtonDefaults.buttonColors(containerColor = AuraOrangeAccent),
            shape = RoundedCornerShape(16.dp)
        ) {
            if (busy) {
                CircularProgressIndicator(Modifier.size(18.dp), color = AuraOnAccent, strokeWidth = 2.dp)
                Spacer(Modifier.width(10.dp))
            }
            Text(
                when (phase) { Phase.CONNECTING -> "Connecting…"; Phase.AWAITING_APPROVAL -> "Approve on the TV…"; else -> "Connect" },
                fontWeight = FontWeight.Bold, color = AuraTextPrimary
            )
        }
        // Check number: the TV shows the same digits. A mismatch means something else on the network answered.
        sasCode?.let { sasValue ->
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(AuraSurfaceVariant)
                    .border(1.dp, AuraOrangeAccent, RoundedCornerShape(16.dp)).padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("Does the TV show this number?", style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary))
                Text(sasValue, style = TextStyle(fontSize = 28.sp, fontFamily = FontFamily.Monospace, color = AuraOrangeAccent,
                    textAlign = TextAlign.Center, letterSpacing = 4.sp), modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(onClick = { AuraConnectManager.confirmSas(true) }, modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = AuraOrangeAccent)) { Text("Yes, it matches", color = AuraTextPrimary) }
                    Button(onClick = { AuraConnectManager.confirmSas(false) }, modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = AuraSurfaceVariant)) { Text("No", color = AuraTextPrimary) }
                }
            }
        }
        message?.let {
            Text(it, style = TextStyle(fontSize = 13.sp, color = if (phase == Phase.FAILED) Color(0xFFE74C3C) else AuraTextSecondary))
        }
    }
}

@Composable
private fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor = Color.White, unfocusedTextColor = Color.White,
    focusedBorderColor = AuraOrangeAccent, unfocusedBorderColor = AuraFieldBorder,
    focusedLabelColor = AuraOrangeAccent, unfocusedLabelColor = AuraTextSecondary
)

private fun fmt(ms: Long): String { val s = (ms / 1000).coerceAtLeast(0); return "%d:%02d".format(s / 60, s % 60) }

/** Another device on this Wi-Fi asks to pair with the phone (one tap, no code): compare the number, allow or decline. */
@Composable
fun AuraConnectIncomingPrompt() {
    val request by AuraConnectManager.incoming.collectAsState()
    val r = request ?: return
    AlertDialog(
        onDismissRequest = { AuraConnectManager.answerIncoming(false) },
        containerColor = AuraCard,
        title = { Text("${r.name} wants to connect", color = AuraTextPrimary, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Check that ${r.name} shows the same number:", color = AuraTextSecondary)
                Text(r.sas, style = TextStyle(fontSize = 32.sp, fontFamily = FontFamily.Monospace, color = AuraOrangeAccent,
                    textAlign = TextAlign.Center, letterSpacing = 4.sp), modifier = Modifier.fillMaxWidth())
                Text("It can then play music on this phone and control playback.", color = AuraTextSecondary, fontSize = 12.sp)
            }
        },
        confirmButton = { TextButton(onClick = { AuraConnectManager.answerIncoming(true) }) { Text("Allow", color = AuraOrangeAccent, fontWeight = FontWeight.Bold) } },
        dismissButton = { TextButton(onClick = { AuraConnectManager.answerIncoming(false) }) { Text("Decline", color = AuraTextSecondary) } },
    )
}
