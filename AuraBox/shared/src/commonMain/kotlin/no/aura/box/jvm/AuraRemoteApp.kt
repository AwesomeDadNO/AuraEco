package no.aura.box.jvm

import io.ktor.http.encodeURLParameter

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.automirrored.rounded.VolumeDown
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Tv
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import no.aura.box.*
import no.aura.box.ui.AuraAppearance
import no.aura.box.ui.Pill
import no.aura.box.ui.auraBackdrop
import no.aura.corelink.CoreResult
import no.aura.corelink.AuraCoreClient
import no.aura.corelink.AuraCoreSettings
import no.aura.connect.modules.play.PlayAction
import no.aura.connect.modules.play.PlayMediaItem
import no.aura.connect.modules.remote.RemoteKey
import no.aura.os.v2.tmdb.*

private val RemoteOrange = Color(0xFFFF7A1A)
private val RemoteOrangeBright = Color(0xFFFF8C38)
private val RemoteSurface = Color(0xFF242424)
private val RemoteMenu = Color(0xFF322D2A)
private val RemoteKeySurface = Color(0xFF433C38)
private enum class RemoteSection(val labelEn: String) {
    Remote("Remote"),
    Box("AuraBox"),
    Amp("AuraAmp"),
    Speakers("Speakers"),
    Core("AuraCore"),
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AuraRemoteApp(runtime: JvmExtensions, network: Boolean, requestNetwork: () -> Unit) {
    val scope = rememberCoroutineScope()
    val connections = runtime.amp
    val prefs = remember { runtime.env.prefs("aura_remote_ui") }
    LaunchedEffect(prefs) {
        val savedLang = prefs.getString("language")
        I18n.language = if (savedLang.isNullOrBlank()) Language.EN else Language.fromCode(savedLang)
    }
    var section by rememberSaveable { mutableStateOf(RemoteSection.Remote) }
    var query by rememberSaveable(section) { mutableStateOf("") }
    var devicesOpen by rememberSaveable { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<String?>(null) }
    var targetId by remember(section) { mutableStateOf(prefs.getString("target.${section.name}")) }
    val guarded = runtime.auraCore.auraGuardActive
    val guardedDevices by produceState(emptyList<BoxPairedDevice>(), guarded, runtime.auraCore.server) {
        if (guarded) while (true) {
            val rows = (runtime.auraCore.guardedRemoteDevices() as? CoreResult.Ok)?.data?.get("devices") as? List<*>
            value = rows.orEmpty().mapNotNull { item ->
                val row = item as? Map<*, *> ?: return@mapNotNull null
                val id = row["id"] as? String ?: return@mapNotNull null
                val rawType = row["type"] as? String
                val platform = if (rawType == "TV") no.aura.connect.model.Platform.ANDROID_TV
                    else no.aura.connect.model.Platform.entries.firstOrNull { it.name == rawType }
                        ?: no.aura.connect.model.Platform.ANDROID
                BoxPairedDevice(id, (row["name"] as? String).orEmpty(), platform)
            }
            delay(3_000)
        }
    }
    val devices = (if (guarded) guardedDevices else connections.devices).filter {
        when (section) {
            RemoteSection.Remote, RemoteSection.Box, RemoteSection.Core -> it.isTv || it.isAuraBoxDevice
            RemoteSection.Amp, RemoteSection.Speakers -> true
        }
    }
    val target = devices.firstOrNull { it.deviceId == targetId } ?: devices.firstOrNull()
    var transportVideo by remember { mutableStateOf<RemoteVideo?>(null) }
    val remoteStates by connections.playModule.remoteStates.collectAsState()
    val ampState = target?.deviceId?.let { remoteStates[it] }
    var ready by remember { mutableStateOf(false) }
    LaunchedEffect(network) {
        if (network) {
            connections.start(showCode = false)
            ready = true
            while (true) {
                connections.refreshDevices()
                delay(2_000L)
            }
        }
    }
    LaunchedEffect(section, target?.deviceId, ready) {
        if (ready && target != null && !guarded) {
            connections.reach(target.deviceId)
        }
    }
    suspend fun sendGuarded(id: String, action: String, payload: Map<String, Any?>): Boolean =
        runtime.auraCore.sendRemoteCommand(mapOf(
            "type" to "REMOTE_COMMAND", "target_device_id" to id, "action" to action, "payload" to payload,
        )) is CoreResult.Ok

    fun sendVideo(video: RemoteVideo, queue: Boolean) {
        val id = target?.deviceId ?: run { devicesOpen = true; return }
        feedback = null
        scope.launch {
            val ok = if (guarded) sendGuarded(id, if (queue) "QUEUE_VIDEO" else "PLAY_TARGET", mapOf(
                "title_key" to video.titleKey, "title" to video.title, "season" to video.season,
                "episode" to video.episode, "position_ms" to video.positionMs,
            )) else connections.sendVideo(id, video, queueOnly = queue)
            feedback = when {
                ok && queue -> t("Added to video queue.")
                ok -> {
                    transportVideo = video
                    // Jump immediately to the full Remote screen so the user can steer playback!
                    section = RemoteSection.Remote
                    null
                }
                else -> t("Device did not respond.")
            }
        }
    }
    fun tvKey(key: RemoteKey, hold: Boolean = false) {
        val id = target?.deviceId ?: run { devicesOpen = true; return }
        scope.launch {
            val ok = if (guarded) sendGuarded(id, "REMOTE_KEY", mapOf("key" to key.name, "hold" to hold))
                else connections.sendRemoteKey(id, key, hold)
            if (!ok) feedback = t("Device did not respond.")
        }
    }
    fun sendMusic(tracks: List<PlayMediaItem>, queue: Boolean) {
        val device = target ?: run { devicesOpen = true; return }
        scope.launch {
            val ok = connections.castAudio(device.deviceId, tracks, queueOnly = queue)
            if (!ok) feedback = t("Device did not respond.")
        }
    }

    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = RemoteOrange,
            background = AuraAppearance.Classic.background,
            surface = RemoteSurface,
            surfaceContainer = RemoteMenu,
            surfaceContainerHigh = RemoteMenu,
        )
    ) {
        Column(
            Modifier.fillMaxSize()
                .auraBackdrop(AuraAppearance.Classic)
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .imePadding()
                .padding(horizontal = 18.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.size(10.dp).clip(CircleShape).background(RemoteOrange))
                    Text("AuraRemote", fontSize = 22.sp, fontWeight = FontWeight.ExtraBold, color = Color.White, letterSpacing = (-0.4).sp)
                }
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(99.dp))
                        .background(RemoteMenu)
                        .border(1.5.dp, if (target != null) RemoteOrange else Color.White.copy(alpha = 0.16f), RoundedCornerShape(99.dp))
                        .clickable { devicesOpen = true }
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(if (target != null) RemoteOrange else Color(0xFF9AA5AF)),
                    )
                    Text(
                        text = target?.name ?: t("Pair Device"),
                        modifier = Modifier.widthIn(max = 150.dp),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                    )
                    Icon(Icons.Outlined.Tv, t("Select playback device"), tint = RemoteOrange, modifier = Modifier.size(16.dp))
                }
            }
            LazyRow(
                modifier = Modifier.padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(RemoteSection.entries) { item ->
                    val selected = section == item
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(99.dp))
                            .background(if (selected) RemoteOrange else RemoteSurface)
                            .border(1.dp, if (selected) RemoteOrangeBright else Color.White.copy(alpha = 0.12f), RoundedCornerShape(99.dp))
                            .clickable { section = item; feedback = null }
                            .padding(horizontal = 15.dp, vertical = 7.dp),
                    ) {
                        Text(
                            text = t(item.labelEn),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White,
                        )
                    }
                }
            }
            if (section == RemoteSection.Box || section == RemoteSection.Amp || section == RemoteSection.Core) {
                OutlinedTextField(query, { query = it.take(100) }, Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    singleLine = true, placeholder = { Text(t("Search %s", t(section.labelEn))) }, shape = RoundedCornerShape(24.dp))
            }
            if (!network) Pill(t("Allow local network access"), onClick = requestNetwork)
            feedback?.let { Text(it, Modifier.padding(vertical = 6.dp), color = Color(0xFFFFB4A0), fontSize = 13.sp) }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when (section) {
                    RemoteSection.Remote -> RemoteControlPad(
                        target = target,
                        nowPlayingTitle = transportVideo?.title ?: ampState?.currentItem?.title,
                        onKey = { k -> tvKey(k, false) },
                        onHoldOk = { tvKey(RemoteKey.OK, true) },
                        onSendText = { value ->
                            val id = target?.deviceId ?: run { devicesOpen = true; return@RemoteControlPad }
                            scope.launch {
                                val ok = connections.remoteModule.sendText(id, value, submit = true)
                                if (!ok) feedback = t("Device did not respond.")
                            }
                        },
                        onPairDevice = { devicesOpen = true },
                    )
                    RemoteSection.Box -> RemoteVideoFeed(runtime, query, ::sendVideo)
                    RemoteSection.Amp -> RemoteMusicFeed(runtime, query, ::sendMusic)
                    RemoteSection.Speakers -> RemoteSpeakersPanel(connections, runtime.auraCore)
                    RemoteSection.Core -> RemoteCoreFeed(runtime, query, ::sendVideo)
                }
            }
            if (target != null && section != RemoteSection.Remote) {
                val caption = if (section == RemoteSection.Amp) ampState?.currentItem?.title else transportVideo?.title
                Column(
                    Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .background(RemoteMenu)
                        .border(1.dp, RemoteOrange.copy(alpha = 0.45f), RoundedCornerShape(20.dp))
                        .padding(10.dp),
                ) {
                    caption?.takeIf(String::isNotBlank)?.let {
                        Text(it, Modifier.padding(horizontal = 8.dp, vertical = 2.dp), color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = {
                            if (section == RemoteSection.Amp) scope.launch { connections.sendAudioCommand(target.deviceId, PlayAction.PREVIOUS) }
                            else tvKey(RemoteKey.REWIND)
                        }) { Text(if (section == RemoteSection.Amp) t("Previous") else "-10s", color = Color.White) }
                        TextButton(onClick = {
                            if (section == RemoteSection.Amp) scope.launch { connections.sendAudioCommand(target.deviceId, PlayAction.TOGGLE) }
                            else tvKey(RemoteKey.PLAY_PAUSE)
                        }) { Text(t("Play / Pause"), color = RemoteOrange, fontWeight = FontWeight.Bold) }
                        TextButton(onClick = {
                            if (section == RemoteSection.Amp) scope.launch { connections.sendAudioCommand(target.deviceId, PlayAction.NEXT) }
                            else tvKey(RemoteKey.FORWARD)
                        }) { Text(if (section == RemoteSection.Amp) t("Next") else "+10s", color = Color.White) }
                        Pill(t("Remote"), primary = true) { section = RemoteSection.Remote }
                    }
                }
                Spacer(Modifier.height(10.dp))
            }
        }
        LaunchedEffect(devicesOpen, ready) { if (devicesOpen && ready) connections.scanNearby() }
        if (devicesOpen) {
            RemoteDeviceChooser(
                connections = connections,
                auraCore = runtime.auraCore,
                devices = devices,
                network = network,
                prefs = prefs,
                requestNetwork = requestNetwork,
                close = { devicesOpen = false },
            ) {
                targetId = it
                prefs.putString("target.${section.name}", it)
                devicesOpen = false
            }
        }
        AuraConnectPrompts(connections)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RemoteControlPad(
    target: BoxPairedDevice?,
    nowPlayingTitle: String?,
    onKey: (RemoteKey) -> Unit,
    onHoldOk: () -> Unit,
    onSendText: (String) -> Unit,
    onPairDevice: () -> Unit,
) {
    var inputText by remember { mutableStateOf("") }
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (target == null) {
            Spacer(Modifier.height(40.dp))
            Box(
                modifier = Modifier
                    .size(72.dp)
                    .clip(CircleShape)
                    .background(RemoteMenu)
                    .border(2.dp, RemoteOrange, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Outlined.Tv, null, tint = RemoteOrange, modifier = Modifier.size(34.dp))
            }
            Text(t("No paired devices yet."), color = Color(0xFFDCE3E7), fontSize = 15.sp)
            Pill(t("Pair Device"), primary = true, onClick = onPairDevice)
            return
        }

        if (!nowPlayingTitle.isNullOrBlank()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(RemoteMenu)
                    .border(1.dp, RemoteOrange.copy(alpha = 0.55f), RoundedCornerShape(16.dp))
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(Icons.Rounded.PlayArrow, null, tint = RemoteOrange, modifier = Modifier.size(20.dp))
                Text(
                    text = nowPlayingTitle,
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        // Aura Circular D-Pad Wheel (warm Aura charcoal + signature Aura Orange OK)
        Box(
            modifier = Modifier
                .size(240.dp)
                .clip(CircleShape)
                .background(
                    Brush.radialGradient(
                        colors = listOf(RemoteKeySurface, RemoteMenu),
                    )
                )
                .border(1.5.dp, RemoteOrange.copy(alpha = 0.45f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 8.dp)
                    .size(64.dp)
                    .clip(CircleShape)
                    .clickable { onKey(RemoteKey.UP) },
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.KeyboardArrowUp, t("Up"), tint = Color.White, modifier = Modifier.size(34.dp))
            }
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 8.dp)
                    .size(64.dp)
                    .clip(CircleShape)
                    .clickable { onKey(RemoteKey.DOWN) },
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.KeyboardArrowDown, t("Down"), tint = Color.White, modifier = Modifier.size(34.dp))
            }
            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 8.dp)
                    .size(64.dp)
                    .clip(CircleShape)
                    .clickable { onKey(RemoteKey.LEFT) },
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, t("Left"), tint = Color.White, modifier = Modifier.size(34.dp))
            }
            Box(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = 8.dp)
                    .size(64.dp)
                    .clip(CircleShape)
                    .clickable { onKey(RemoteKey.RIGHT) },
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, t("Right"), tint = Color.White, modifier = Modifier.size(34.dp))
            }

            // Center Aura Orange OK button
            Box(
                modifier = Modifier
                    .size(86.dp)
                    .clip(CircleShape)
                    .background(Brush.verticalGradient(listOf(RemoteOrangeBright, RemoteOrange)))
                    .border(2.dp, Color.White.copy(alpha = 0.30f), CircleShape)
                    .combinedClickable(
                        onClick = { onKey(RemoteKey.OK) },
                        onLongClick = onHoldOk,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Text("OK", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 18.sp, letterSpacing = 0.5.sp)
            }
        }

        // System Navigation Row (Back · Home · Menu)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            RemoteCircleAction(Icons.AutoMirrored.Rounded.ArrowBack, t("Back")) { onKey(RemoteKey.BACK) }
            RemoteCircleAction(Icons.Rounded.Home, t("Home")) { onKey(RemoteKey.HOME) }
            RemoteCircleAction(Icons.Rounded.Menu, t("Menu")) { onKey(RemoteKey.MENU) }
        }

        // Media Transport Deck
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(24.dp))
                .background(RemoteMenu)
                .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(24.dp))
                .padding(horizontal = 10.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { onKey(RemoteKey.PREVIOUS) }) {
                Icon(Icons.Rounded.SkipPrevious, t("Previous"), tint = Color.White, modifier = Modifier.size(26.dp))
            }
            IconButton(onClick = { onKey(RemoteKey.REWIND) }) {
                Icon(Icons.Rounded.FastRewind, t("Rewind"), tint = Color.White, modifier = Modifier.size(24.dp))
            }
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(Brush.verticalGradient(listOf(RemoteOrangeBright, RemoteOrange)))
                    .clickable { onKey(RemoteKey.PLAY_PAUSE) },
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.PlayArrow, t("Play / Pause"), tint = Color.White, modifier = Modifier.size(30.dp))
            }
            IconButton(onClick = { onKey(RemoteKey.FORWARD) }) {
                Icon(Icons.Rounded.FastForward, t("Forward"), tint = Color.White, modifier = Modifier.size(24.dp))
            }
            IconButton(onClick = { onKey(RemoteKey.NEXT) }) {
                Icon(Icons.Rounded.SkipNext, t("Next"), tint = Color.White, modifier = Modifier.size(26.dp))
            }
        }

        // Volume Rocker Strip
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(99.dp))
                .background(RemoteMenu)
                .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(99.dp))
                .padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { onKey(RemoteKey.VOLUME_DOWN) }) {
                Icon(Icons.AutoMirrored.Rounded.VolumeDown, "${t("Volume")} -", tint = Color.White, modifier = Modifier.size(24.dp))
            }
            IconButton(onClick = { onKey(RemoteKey.MUTE) }) {
                Icon(Icons.AutoMirrored.Rounded.VolumeOff, t("Mute"), tint = RemoteOrangeBright, modifier = Modifier.size(22.dp))
            }
            IconButton(onClick = { onKey(RemoteKey.VOLUME_UP) }) {
                Icon(Icons.AutoMirrored.Rounded.VolumeUp, "${t("Volume")} +", tint = Color.White, modifier = Modifier.size(24.dp))
            }
        }

        // TV Keyboard Input
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = inputText,
                onValueChange = { inputText = it.take(240) },
                placeholder = { Text(t("Type on the TV"), fontSize = 13.5.sp) },
                singleLine = true,
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(99.dp),
            )
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(if (inputText.isNotBlank()) RemoteOrange else RemoteKeySurface)
                    .clickable(enabled = inputText.isNotBlank()) {
                        val trimmed = inputText.trim()
                        if (trimmed.isNotEmpty()) {
                            onSendText(trimmed)
                            inputText = ""
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.AutoMirrored.Rounded.Send,
                    t("Send"),
                    tint = Color.White,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun RemoteCircleAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(
            modifier = Modifier
                .size(54.dp)
                .clip(CircleShape)
                .background(RemoteKeySurface)
                .border(1.dp, Color.White.copy(alpha = 0.14f), CircleShape)
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, label, tint = Color.White, modifier = Modifier.size(24.dp))
        }
        Text(label, fontSize = 11.5.sp, color = Color(0xFFDCE3E7), fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun RemoteSpeakersPanel(connections: BoxConnections, auraCore: no.aura.corelink.AuraCoreClient) {
    val speakers by connections.speakerModule.speakers.collectAsState()
    val scope = rememberCoroutineScope()
    val server = auraCore.server
    val homeSnapshot by produceState<Map<String, Any?>?>(initialValue = null, server) {
        if (server != null) {
            value = (auraCore.home() as? no.aura.corelink.CoreResult.Ok)?.data
        }
    }
    val sonosDevices = remember(homeSnapshot) {
        val devList = homeSnapshot?.get("devices") as? List<*> ?: emptyList<Any?>()
        devList.mapNotNull { it as? Map<*, *> }
            .filter { (it["id"] as? String).orEmpty().startsWith("sonos:") }
    }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (speakers.isEmpty() && sonosDevices.isEmpty()) {
            Text(t("No speakers found yet. Power on an AuraSpeaker on your network."), color = Color(0xFFB7C0C5), fontSize = 14.sp)
        } else {
            // Native AuraSpeakers
            speakers.values.forEach { sp ->
                Column(
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(RemoteMenu).padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(sp.displayName, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                            Text("${sp.activeOutput?.name ?: "Output"} • ${(sp.volume * 100).toInt()}%", color = Color(0xFFB7C0C5), fontSize = 12.sp)
                        }
                        Pill(if (sp.muted) t("Unmute") else t("Mute")) {
                            scope.launch {
                                connections.speakerModule.configureSpeaker(
                                    sp.deviceId,
                                    no.aura.connect.modules.speaker.SpeakerConfigureRequest(volume = sp.volume, muted = !sp.muted),
                                    )
                            }
                        }
                    }
                    Slider(
                        value = sp.volume.coerceIn(0f, 1f),
                        onValueChange = { vol ->
                            scope.launch {
                                connections.speakerModule.configureSpeaker(
                                    sp.deviceId,
                                    no.aura.connect.modules.speaker.SpeakerConfigureRequest(volume = vol, muted = sp.muted),
                                )
                            }
                        },
                    )
                }
            }

            // Sonos LAN Speakers from AuraCore
            sonosDevices.forEach { dev ->
                val id = (dev["id"] as? String).orEmpty()
                val name = (dev["name"] as? String).orEmpty().ifBlank { "Sonos Speaker" }
                val room = (dev["room"] as? String).orEmpty()
                val isPlaying = dev["state"] == "playing"
                val media = dev["media"] as? Map<*, *>
                val volInt = (media?.get("volume") as? Number)?.toInt() ?: 25
                var currentVol by remember(volInt) { mutableStateOf(volInt / 100f) }

                Column(
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(RemoteMenu).padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(name, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                            val subtitle = if (room.isNotBlank() && room != name) "Sonos • $room • ${(currentVol * 100).toInt()}%" else "Sonos • ${(currentVol * 100).toInt()}%"
                            Text(subtitle, color = Color(0xFFB7C0C5), fontSize = 12.sp)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Pill(if (isPlaying) t("Pause") else t("Play")) {
                                scope.launch {
                                    auraCore.homeAction(id, if (isPlaying) "off" else "on")
                                }
                            }
                        }
                    }
                    Slider(
                        value = currentVol.coerceIn(0f, 1f),
                        onValueChange = { vol ->
                            currentVol = vol
                            scope.launch {
                                auraCore.homeAction(id, "volume", (vol * 100).toDouble())
                            }
                        },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RemoteDeviceChooser(
    connections: BoxConnections,
    auraCore: AuraCoreClient,
    devices: List<BoxPairedDevice>,
    network: Boolean,
    prefs: JvmPrefs,
    requestNetwork: () -> Unit,
    close: () -> Unit,
    select: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var coreSettings by remember { mutableStateOf(false) }
    var address by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var showPairForm by remember { mutableStateOf(devices.isEmpty()) }
    var localApps by remember { mutableStateOf<List<no.aura.connect.handoff.InstalledAuraApp>>(emptyList()) }
    LaunchedEffect(Unit) {
        localApps = runCatching { connections.node.handoff.discoverLocalApps() }.getOrDefault(emptyList())
    }
    AlertDialog(onDismissRequest = close, title = { Text(t("Select playback device")) }, text = {
        Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (!network) Pill(t("Allow local network access"), onClick = requestNetwork)
            devices.forEach { device -> Pill(device.name, Icons.Outlined.Tv) { select(device.deviceId) } }
            if (devices.isEmpty()) Text(t("No paired devices yet."))

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill(t("Sync now"), primary = true) {
                    scope.launch { connections.pollLocalProfiles(manual = true) }
                }
                Pill(if (showPairForm) t("Close") else t("Pair Device")) {
                    showPairForm = !showPairForm
                    if (showPairForm) connections.scanNearby()
                }
            }

            if (showPairForm) {
                if (connections.nearby.isNotEmpty()) {
                    Text(t("Nearby devices"), fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    connections.nearby.forEach { device ->
                        val epText = "${device.endpoint.host}:${device.endpoint.port}"
                        Pill("${device.name} · $epText", Icons.Outlined.Tv) {
                            address = epText
                            if (code.length == 6) {
                                connections.pairWith(device, code)
                            } else {
                                connections.requestPairingOn(device)
                            }
                        }
                    }
                } else {
                    Text(t("Searching local network… You can also enter IP (and optional :port) below."), color = Color(0xFFB7C0C5), fontSize = 12.sp)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = address,
                        onValueChange = { address = it.take(128) },
                        label = { Text(t("Local address and port")) },
                        placeholder = { Text("192.168.10.239:47290") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    if (address.isNotBlank()) {
                        Pill(t("Request code")) { connections.requestPairingOnAddress(address.trim()) }
                    }
                }
                OutlinedTextField(
                    value = code,
                    onValueChange = { code = it.filter(Char::isDigit).take(6) },
                    label = { Text(t("Pairing code")) },
                    placeholder = { Text("6-digit PIN") },
                    singleLine = true,
                )
                val busy = connections.pairingWith != null
                if (busy) {
                    Text(t("Pairing with %s…", connections.pairingWith.orEmpty()), color = RemoteOrange, fontSize = 13.sp)
                } else if (address.isNotBlank() && code.length == 6) {
                    Pill(t("Pair"), primary = true) { connections.pairLocalAddress(address.trim(), code) }
                }
            }

            if (localApps.isNotEmpty()) {
                Text(t("Transfer from…"), fontWeight = FontWeight.SemiBold)
                localApps.forEach { app ->
                    Pill(t("Transfer from %s", app.displayName)) {
                        scope.launch {
                            val snap = connections.node.handoff.importFromApp(app.packageId).getOrNull()
                            if (snap != null) {
                                connections.applyImportedHandoffSnapshot(snap)
                            }
                        }
                    }
                }
            }

            Pill("AuraCore") { coreSettings = !coreSettings }
            if (coreSettings) AuraCoreSettings(auraCore, { findAuraCore() })

            Text(t("Language"), fontWeight = FontWeight.SemiBold)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Language.entries.forEach { lang ->
                    val active = I18n.language == lang
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(99.dp))
                            .background(if (active) RemoteOrange else Color.White.copy(alpha = 0.08f))
                            .clickable {
                                I18n.language = lang
                                prefs.putString("language", lang.code)
                            }
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                    ) {
                        Text(lang.native, color = Color.White, fontSize = 11.5.sp, fontWeight = if (active) FontWeight.Bold else FontWeight.Normal)
                    }
                }
            }

            connections.message?.let { Text(it) }
        }
    }, confirmButton = { TextButton(onClick = close) { Text(t("Close")) } })
}

private data class RemoteVideoCard(val title: TmdbTitle, val resume: AuraSyncResume? = null) {
    fun request() = RemoteVideo(title.ref.key, title.title, resume?.season, resume?.episode, resume?.positionMs ?: 0L)
}

@Composable
private fun RemoteVideoFeed(runtime: JvmExtensions, query: String, play: (RemoteVideo, Boolean) -> Unit) {
    var shows by rememberSaveable { mutableStateOf(false) }
    var grid by rememberSaveable { mutableStateOf(true) }
    var fullList by rememberSaveable { mutableStateOf(false) }
    var selected by remember { mutableStateOf<RemoteVideoCard?>(null) }
    val server = runtime.auraCore.server
    val sync by produceState<AuraVideoSync?>(null, server) {
        if (server != null) {
            while (true) {
                val response = runtime.auraCore.syncState() as? CoreResult.Ok
                value = response?.let { parseAuraVideoSync(it.data) }
                delay(15_000L)
            }
        }
    }
    val nearby = runtime.amp.localProfileSync.sharedResume("main")
    val resume = remember(sync, nearby) {
        (sync?.resume.orEmpty() + nearby).sortedByDescending { it.updatedAtMs }
            .distinctBy { Triple(it.refKey, it.season, it.episode) }.take(20)
    }
    val resumes by produceState(emptyList<RemoteVideoCard>(), resume) {
        value = remoteDetails(resume.map { it.refKey }).let { titles ->
            val index = titles.associateBy { it.ref.key }
            resume.mapNotNull { entry -> index[entry.refKey]?.let { RemoteVideoCard(it, entry) } }
        }
    }
    val savedKeys = sync?.saved.orEmpty() + runtime.amp.localProfileSync.sharedWatchlist("main")
    val matchingKeys = remember(savedKeys, shows) { savedKeys.filter { it.startsWith(if (shows) "tmdb:tv:" else "tmdb:movie:") } }
    val watchlist by produceState(emptyList<TmdbTitle>(), matchingKeys, fullList) {
        value = remoteDetails(if (fullList) matchingKeys else matchingKeys.take(20))
    }
    val trending by produceState(emptyList<TmdbTitle>()) {
        val sections = Catalog.load()
        value = interleave(titles(sections.movies), titles(sections.series)).take(20)
    }
    val new by produceState(emptyList<TmdbTitle>()) {
        value = coroutineScope {
            val movies = async { titles(Catalog.browse(MediaType.MOVIE, null, true)) }
            val shows = async { titles(Catalog.browse(MediaType.TV, null, true)) }
            interleave(movies.await(), shows.await()).take(20)
        }
    }
    val search by produceState(emptyList<TmdbTitle>(), query) {
        value = emptyList()
        if (query.isNotBlank()) {
            delay(300L)
            val results = Catalog.search(query.trim())
            value = interleave(titles(results.movies), titles(results.series))
        }
    }
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 14.dp)) {
        when {
            query.isNotBlank() -> items(search) { VideoListItem(RemoteVideoCard(it)) { selected = RemoteVideoCard(it) } }
            else -> {
                if (!fullList) {
                    item { RemoteHeading("Fortsett å se") }
                    item { if (resumes.isEmpty()) Text("Ingen synkroniserte titler ennå.") else VideoShelf(resumes, true) { selected = it } }
                }
                item {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        RemoteHeading("Watchlist", Modifier.weight(1f))
                        TextButton({ grid = !grid }) { Text(if (grid) "Liste" else "Rutenett") }
                        if (fullList) TextButton({ fullList = false }) { Text("Tilbake") }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(!shows, { shows = false }, label = { Text("Movies") })
                        FilterChip(shows, { shows = true }, label = { Text("TV Shows") })
                    }
                }
                if (watchlist.isEmpty()) item { Text("Ingen titler i denne listen.") }
                if (grid) items(watchlist.chunked(3)) { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEach { title -> VideoPoster(RemoteVideoCard(title), false, Modifier.weight(1f)) { selected = RemoteVideoCard(title) } }
                        repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                } else items(watchlist) { VideoListItem(RemoteVideoCard(it)) { selected = RemoteVideoCard(it) } }
                if (!fullList) {
                    if (matchingKeys.size > 20) item { TextButton({ fullList = true }) { Text("Vis flere") } }
                    if (new.isNotEmpty()) item { RemoteHeading("New & noteworthy"); VideoShelf(new.map(::RemoteVideoCard)) { selected = it } }
                    if (trending.isNotEmpty()) item { RemoteHeading("Trending & popular"); VideoShelf(trending.map(::RemoteVideoCard)) { selected = it } }
                }
            }
        }
    }
    selected?.let { item -> ChooseVideo(item, { selected = null }) { video, queue -> selected = null; play(video, queue) } }
}

@Composable
private fun ChooseVideo(item: RemoteVideoCard, close: () -> Unit, play: (RemoteVideo, Boolean) -> Unit) {
    val series = item.title.ref.type == MediaType.TV
    var season by remember(item) { mutableIntStateOf(item.resume?.season ?: 1) }
    val episodes by produceState(emptyList<TmdbEpisode>(), item, season) {
        value = if (series) (Catalog.episodes(item.title.ref, season) as? TmdbResult.Ok)?.value.orEmpty() else emptyList()
    }
    val seasonCount by produceState(1, item) {
        if (series) value = (Catalog.details(item.title.ref) as? TmdbResult.Ok)?.value?.seasons?.coerceAtLeast(1) ?: 1
    }
    AlertDialog(onDismissRequest = close, title = { Text(item.title.title) }, text = {
        if (series) LazyColumn(Modifier.heightIn(max = 380.dp)) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (season > 1) TextButton({ season-- }) { Text("‹") }
                    Text("Sesong $season")
                    if (season < seasonCount) TextButton({ season++ }) { Text("›") }
                }
            }
            items(episodes) { episode ->
                val video = item.request().copy(season = season, episode = episode.number, positionMs = 0)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton({ play(video, false) }, Modifier.weight(1f)) { Text("${episode.number}. ${episode.name}") }
                    TextButton({ play(video, true) }) { Text("+ Kø") }
                }
            }
        } else Text(item.title.overview.take(260))
    }, confirmButton = {
        if (!series || item.resume != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton({ play(item.request(), true) }) { Text("+ Kø") }
                Pill(if (item.resume != null) "Fortsett" else "Spill", Icons.Outlined.PlayArrow,
                    playback = true) { play(item.request(), false) }
            }
        }
    }, dismissButton = { TextButton(onClick = close) { Text("Lukk") } })
}

@Composable
private fun RemoteCoreFeed(runtime: JvmExtensions, query: String, play: (RemoteVideo, Boolean) -> Unit) {
    val server = runtime.auraCore.server
    val rows by produceState(emptyList<Pair<MediaType, Map<*, *>>>(), server, query) {
        value = emptyList()
        if (server != null) {
            delay(if (query.isBlank()) 0 else 300L)
            val core = runtime.auraCore
            value = coroutineScope {
                val movies = async { (core.mediaRequest("/movies?limit=20&sort=added") as? CoreResult.Ok)?.data }
                val shows = async { (core.mediaRequest("/shows?limit=20&sort=added") as? CoreResult.Ok)?.data }
                val search = if (query.isBlank()) null else core.mediaSearch(query)
                val searchData = (search as? CoreResult.Ok)?.data
                val movieRows = if (query.isBlank()) movies.await()?.get("items").maps() else searchData?.get("movies").maps()
                val showRows = if (query.isBlank()) shows.await()?.get("items").maps() else searchData?.get("shows").maps()
                movieRows.map { MediaType.MOVIE to it } + showRows.map { MediaType.TV to it }
            }
        }
    }
    var settings by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<RemoteVideoCard?>(null) }
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            TextButton({ settings = !settings }) { Text(if (settings) "Lukk AuraCore-innstillinger" else "Koble til eller administrer AuraCore") }
        }
        if (settings || server == null) item { runtime.SettingsSections(AuraIntegrationSection.Core) }
        else {
            item { RemoteHeading("AuraLibrary") }
            if (rows.isEmpty()) item { Text("Ingen titler funnet i biblioteket.") }
            items(rows) { (type, row) ->
                val id = (row["tmdb_id"] as? Number)?.toInt()?.takeIf { it > 0 }
                val title = row["title"] as? String ?: return@items
                if (id == null) Text(title, Modifier.padding(10.dp))
                else {
                    val card = RemoteVideoCard(TmdbTitle(TitleRef(type, id), title, row["overview"] as? String ?: "", null, null,
                        null, null, 0, emptyList()))
                    VideoListItem(card) { selected = card }
                }
            }
        }
    }
    selected?.let { item -> ChooseVideo(item, { selected = null }) { video, queue -> selected = null; play(video, queue) } }
}

@Composable
private fun RemoteMusicFeed(runtime: JvmExtensions, query: String, play: (List<PlayMediaItem>, Boolean) -> Unit) {
    val server = runtime.auraCore.server
    val sync by produceState<Map<String, Any?>>(emptyMap(), server) {
        if (server != null) value = (runtime.auraCore.syncState() as? CoreResult.Ok)?.data.orEmpty()
    }
    val search by produceState(emptyList<PlayMediaItem>(), server, query) {
        value = emptyList()
        if (server != null && query.isNotBlank()) {
            delay(300)
            val encoded = query.encodeURLParameter()
            val response = runtime.auraCore.musicLibraryRequest("/search?q=$encoded") as? CoreResult.Ok
            value = response?.data?.get("tracks").maps().mapNotNull { remoteTrack(it, fromCoreLibrary = true) }
        }
    }
    var playlist by remember { mutableStateOf<Map<*, *>?>(null) }
    val playlists = sync["playlists"].maps().filter { it["kind"] == "music" }
    val likes = (sync["likes"] as? Map<*, *>)?.get("tracks").maps().mapNotNull { remoteTrack(it) }
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (server == null) item { Text("Koble til AuraCore for å hente spillelister, likte låter og musikksøk.") }
        else if (query.isNotBlank()) {
            item { RemoteHeading("Låter") }
            items(search) { TrackRow(it, play) }
        } else {
            item { RemoteHeading("Spillelister") }
            if (playlists.isEmpty()) item { Text("Ingen synkroniserte spillelister.") }
            items(playlists) { list ->
                val title = list["name"] as? String ?: return@items
                Pill(title) { playlist = list }
            }
            item { RemoteHeading("Likte låter") }
            if (likes.isEmpty()) item { Text("Ingen synkroniserte likte låter.") }
            items(likes.take(20)) { TrackRow(it, play) }
        }
    }
    playlist?.let { list ->
        val tracks = list["items"].maps().mapNotNull { remoteTrack(it) }
        AlertDialog(onDismissRequest = { playlist = null }, title = { Text(list["name"] as? String ?: "Spilleliste") }, text = {
            LazyColumn(Modifier.heightIn(max = 380.dp)) {
                if (tracks.isEmpty()) item { Text("Ingen låter i spillelisten.") }
                items(tracks) { TrackRow(it, play) }
            }
        }, confirmButton = {
            if (tracks.isNotEmpty()) TextButton({ playlist = null; play(tracks, false) }) { Text("Spill alle") }
        }, dismissButton = { TextButton({ playlist = null }) { Text("Lukk") } })
    }
}

private fun Any?.maps(): List<Map<*, *>> = (this as? List<*>)?.filterIsInstance<Map<*, *>>().orEmpty()

private fun remoteTrack(row: Map<*, *>, fromCoreLibrary: Boolean = false): PlayMediaItem? {
    fun text(vararg names: String) = names.firstNotNullOfOrNull { row[it] as? String }.orEmpty()
    val id = text("track_id", "entity_id", "id", "media_id").ifBlank { return null }
    val title = text("title", "name").ifBlank { return null }
    val source = if (fromCoreLibrary) "amc" else id.substringBefore(':').lowercase().ifBlank { "catalog" }
    val sourceRef = if (fromCoreLibrary) id else id.substringAfter(':', "")
    return PlayMediaItem(
        id = if (fromCoreLibrary) "amc:$id" else id,
        title = title,
        artist = text("artist", "subtitle", "artist_name"),
        album = text("album", "album_name"),
        durationMs = (row["duration_ms"] as? Number)?.toLong() ?: 0L,
        source = source,
        sourceRef = sourceRef.ifBlank { null },
    )
}

@Composable
private fun TrackRow(track: PlayMediaItem, play: (List<PlayMediaItem>, Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(15.dp)).background(RemoteSurface).padding(start = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).clickable { play(listOf(track), false) }.padding(vertical = 10.dp)) {
            Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(track.artist, color = Color.LightGray, fontSize = 12.sp)
        }
        TextButton({ play(listOf(track), true) }) { Text("+ Kø") }
    }
}

@Composable
private fun RemoteHeading(title: String, modifier: Modifier = Modifier) {
    Text(title, modifier.padding(top = 6.dp, bottom = 4.dp), fontWeight = FontWeight.Bold, fontSize = 19.sp)
}

@Composable
private fun VideoShelf(items: List<RemoteVideoCard>, wide: Boolean = false, select: (RemoteVideoCard) -> Unit) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
        items(items) { item -> VideoPoster(item, wide, Modifier.width(if (wide) 206.dp else 116.dp)) { select(item) } }
    }
}

@Composable
private fun VideoPoster(item: RemoteVideoCard, wide: Boolean, modifier: Modifier, select: () -> Unit) {
    val art = TmdbImages.url(if (wide) "w500" else "w342", if (wide) item.title.backdropPath ?: item.title.posterPath else item.title.posterPath)
    Column(modifier.clickable(onClick = select)) {
        Box(Modifier.fillMaxWidth().aspectRatio(if (wide) 16f / 9f else 2f / 3f).clip(RoundedCornerShape(13.dp)).background(RemoteSurface)) {
            AsyncImage(art, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            if (wide) Icon(Icons.Outlined.PlayArrow, null, Modifier.align(Alignment.BottomStart).padding(8.dp), tint = Color.White)
        }
        Text(item.title.title, Modifier.padding(top = 3.dp), maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 13.sp)
    }
}

@Composable
private fun VideoListItem(item: RemoteVideoCard, select: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(13.dp)).background(RemoteSurface).clickable(onClick = select).padding(8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        AsyncImage(TmdbImages.url("w92", item.title.posterPath), null,
            Modifier.width(38.dp).aspectRatio(2f / 3f).clip(RoundedCornerShape(6.dp)), contentScale = ContentScale.Crop)
        Text(item.title.title, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
        Icon(Icons.Outlined.PlayArrow, null, tint = RemoteOrange)
    }
}

private suspend fun remoteDetails(keys: List<String>): List<TmdbTitle> = coroutineScope {
    val permits = Semaphore(5)
    keys.distinct().mapNotNull(TitleRef::parse).map { ref ->
        async { permits.withPermit { (Catalog.details(ref) as? TmdbResult.Ok)?.value?.asTitle() } }
    }.mapNotNull { it.await() }
}

private fun interleave(movies: List<TmdbTitle>, shows: List<TmdbTitle>) =
    (0 until maxOf(movies.size, shows.size)).flatMap { listOfNotNull(movies.getOrNull(it), shows.getOrNull(it)) }
