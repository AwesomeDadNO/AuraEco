package no.aura.launcher

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import no.aura.box.t
import no.aura.corelink.AuraCoreClient
import no.aura.corelink.CoreResult

// The smart home page on the TV: rooms, scenes and devices from AuraCore (Home Assistant, Philips Hue,
// Matter, Google Nest), driven with the remote. Plus a small alert in the corner when the doorbell rings.

private val HomePanel = Color(0xFF252E32)
private val HomePill = Color(0xFF2A2D2F)
private val HomeMuted = Color(0xFF959CA3)
private val HomeBrand = Color(0xFFFF822B)

internal data class HomeEvt(val device: String, val deviceName: String, val kind: String, val time: String)

internal data class HomeDev(
    val id: String, val name: String, val kind: String, val room: String, val on: Boolean, val available: Boolean,
    val dimmable: Boolean, val brightness: Int?, val value: Double?, val target: Double?, val unit: String,
    val deviceClass: String, val lastEvent: HomeEvt?, val options: no.aura.box.ui.AuraHomeOptions,
)

internal data class HomeSnap(val rooms: List<String>, val devices: List<HomeDev>, val scenes: List<HomeDev>)

private fun Any?.str() = this as? String ?: ""
private fun Any?.dbl() = (this as? Number)?.toDouble()

private fun parseEvent(m: Map<*, *>?) = m?.let {
    HomeEvt(it["device"].str(), it["device_name"].str(), it["kind"].str(), it["time"].str())
}

private fun parseDevice(m: Map<*, *>) = HomeDev(
    id = m["id"].str(), name = m["name"].str(), kind = m["kind"].str(), room = m["room"].str(),
    on = m["on"] == true, available = m["available"] != false, dimmable = m["dimmable"] == true,
    brightness = m["brightness"].dbl()?.toInt(), value = m["value"].dbl(), target = m["target"].dbl(),
    unit = m["unit"].str(), deviceClass = m["device_class"].str(), lastEvent = parseEvent(m["last_event"] as? Map<*, *>), options = no.aura.box.ui.AuraHomeOptions.parse(m),
)

internal fun parseHome(json: Map<String, Any?>): HomeSnap = HomeSnap(
    rooms = (json["rooms"] as? List<*>).orEmpty().filterIsInstance<String>(),
    devices = (json["devices"] as? List<*>).orEmpty().filterIsInstance<Map<*, *>>().map(::parseDevice).filter { it.id.isNotEmpty() },
    scenes = (json["scenes"] as? List<*>).orEmpty().filterIsInstance<Map<*, *>>().map(::parseDevice).filter { it.id.isNotEmpty() },
)

private fun eventLabel(kind: String) = when (kind) {
    "chime" -> t("Doorbell rang")
    "person" -> t("Person seen")
    "motion" -> t("Motion")
    "sound" -> t("Sound")
    else -> kind
}

/** "21:04" for today, otherwise the date too. */
private fun eventClock(iso: String): String = runCatching {
    val at = java.time.OffsetDateTime.parse(iso).atZoneSameInstant(java.time.ZoneId.systemDefault())
    val pattern = if (at.toLocalDate() == java.time.LocalDate.now()) "HH:mm" else "d. MMM HH:mm"
    at.format(java.time.format.DateTimeFormatter.ofPattern(pattern))
}.getOrDefault("")

private fun num(v: Double) = if (v % 1.0 == 0.0) v.toInt().toString() else "%.1f".format(v)

private fun stateText(d: HomeDev): String = when {
    !d.available -> t("Unavailable")
    d.kind == "light" -> if (d.on) d.brightness?.let { t("Brightness %s %", it) } ?: t("On") else t("Off")
    d.kind in setOf("switch", "fan") -> if (d.on) t("On") else t("Off")
    d.kind == "cover" -> if (d.on) t("Open") else t("Closed")
    d.kind == "lock" -> if (d.on) t("Unlocked") else t("Locked")
    d.kind == "media" -> if (d.on) t("Playing") else t("Off")
    d.kind == "climate" -> d.target?.let { t("Target %s°", num(it)) } ?: ""
    d.kind == "sensor" -> if (d.deviceClass == "humidity") t("Humidity") else t("Temperature")
    d.kind in setOf("doorbell", "camera") -> d.lastEvent?.let { eventLabel(it.kind) + " · " + eventClock(it.time) } ?: t("No events yet")
    else -> ""
}

private fun iconFor(d: HomeDev): ImageVector = when (d.kind) {
    "light" -> Icons.Outlined.Lightbulb
    "lock" -> if (d.on) Icons.Outlined.LockOpen else Icons.Outlined.Lock
    "climate" -> Icons.Outlined.Thermostat
    "sensor" -> if (d.deviceClass == "humidity") Icons.Outlined.WaterDrop else Icons.Outlined.Thermostat
    "doorbell" -> Icons.Outlined.Doorbell
    "camera" -> Icons.Outlined.Videocam
    "media" -> Icons.Outlined.Tv
    else -> Icons.Outlined.Power
}

private val toggleKinds = setOf("light", "switch", "fan", "cover", "media")

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SmartHomePage(menu: FocusRequester, entry: FocusRequester) {
    val core = LocalAuraCore.current
    val scope = rememberCoroutineScope()
    var snap by remember { mutableStateOf<HomeSnap?>(null) }
    var failed by remember { mutableStateOf(false) }
    var room by remember { mutableStateOf<String?>(null) }
    var refresh by remember { mutableIntStateOf(0) }

    suspend fun load(client: AuraCoreClient) {
        when (val r = client.home()) {
            is CoreResult.Ok -> { snap = parseHome(r.data); failed = false }
            is CoreResult.Error -> failed = true
        }
    }
    // Keep the page current while it is open (lights switched elsewhere, new doorbell events).
    LaunchedEffect(core, refresh) {
        val client = core ?: return@LaunchedEffect
        while (true) { load(client); delay(10_000) }
    }
    var actionFailed by remember { mutableStateOf(false) }
    fun act(d: HomeDev, action: String, value: Double? = null, option: String? = null) {
        val client = core ?: return
        scope.launch {
            actionFailed = client.homeAction(d.id, action, value, option) !is CoreResult.Ok
            delay(400) // let the device report its new state
            load(client)
        }
    }

    val current = snap
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(t("Smart home"), fontSize = 38.sp, fontWeight = FontWeight.Bold)
        when {
            core?.server == null || (failed && current == null) -> {
                Text(t(if (core?.server == null) "Connect AuraBox to AuraCore to use smart home." else "Could not reach AuraCore."), color = HomeMuted,
                    modifier = Modifier.focusRequester(entry).focusProperties { left = menu }.homeFocusable())
                return@Column
            }
            current == null -> return@Column
            current.devices.isEmpty() && current.scenes.isEmpty() -> {
                Text(t("No smart home devices yet. Connect Home Assistant, Philips Hue, Matter or Google Nest in AuraCore under Integrations."),
                    color = HomeMuted, modifier = Modifier.focusRequester(entry).focusProperties { left = menu }.homeFocusable())
                return@Column
            }
        }
        val data = current!!
        val lightsOn = data.devices.count { it.kind == "light" && it.on }
        if (actionFailed) Text(t("AuraCore could not control this device."), color = HomeBrand)
        Text(t("Lights on: %s", lightsOn), color = HomeMuted, fontSize = 16.sp)

        // Rooms, then the scenes in the chosen room.
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            HomePill(t("All"), room == null, Modifier.focusRequester(entry).focusProperties { left = menu }) { room = null }
            data.rooms.forEach { r -> HomePill(r, room == r) { room = r } }
        }
        val scenes = data.scenes.filter { room == null || it.room.isEmpty() || it.room == room }
        if (scenes.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                scenes.forEachIndexed { i, s ->
                    HomePill(s.name, false, if (i == 0) Modifier.focusProperties { left = menu } else Modifier, icon = Icons.Outlined.AutoAwesome) {
                        act(s, "activate")
                    }
                }
            }
        }
        val devices = data.devices.filter { room == null || it.room == room }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            devices.forEach { d -> HomeTile(d, showRoom = room == null, act = ::act) }
        }
    }
    LaunchedEffect(snap != null) { if (snap != null) { withFrameNanos { }; runCatching { entry.requestFocus() } } }
}

private fun Modifier.homeFocusable(): Modifier = this.focusable()

@Composable
private fun HomePill(label: String, selected: Boolean, modifier: Modifier = Modifier, icon: ImageVector? = null, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Surface(onClick = onClick, modifier = modifier.heightIn(min = 44.dp).onFocusChanged { focused = it.isFocused },
        shape = CircleShape, color = if (selected) HomeBrand else HomePill,
        border = if (focused) BorderStroke(2.dp, Color.White) else null) {
        Row(Modifier.padding(horizontal = 20.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (icon != null) Icon(icon, null, Modifier.size(18.dp), tint = if (selected) Color.White else HomeBrand)
            Text(label, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Medium)
        }
    }
}

@Composable
private fun HomeTile(d: HomeDev, showRoom: Boolean, act: (HomeDev, String, Double?, String?) -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val lit = d.on && d.kind in toggleKinds
    val canToggle = d.available && d.kind in toggleKinds
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Surface(
        onClick = { if (canToggle) act(d, "toggle", null, null) },
        modifier = Modifier.width(240.dp).heightIn(min = 150.dp).onFocusChanged { focused = it.isFocused },
        shape = RoundedCornerShape(24.dp), color = HomePanel,
        border = if (focused) BorderStroke(2.dp, HomeBrand) else null,
    ) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(42.dp).background(HomePill, CircleShape), contentAlignment = Alignment.Center) {
                    Icon(iconFor(d), null, Modifier.size(20.dp), tint = if (lit) HomeBrand else HomeMuted)
                }
                Spacer(Modifier.weight(1f))
                if (canToggle) Text(if (d.on) t("On") else t("Off"), color = if (lit) HomeBrand else HomeMuted, fontSize = 14.sp)
            }
            if (d.kind == "sensor" || d.kind == "climate") d.value?.let {
                Text(num(it) + if (d.unit == "%") " %" else "°", fontSize = 34.sp, fontWeight = FontWeight.Light)
            }
            Text(d.name, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(listOfNotNull(d.room.takeIf { showRoom && it.isNotEmpty() }, stateText(d).takeIf { it.isNotEmpty() }).joinToString(" · "),
                color = if (lit) HomeBrand else HomeMuted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    // Small buttons below need their own focus targets, so they sit in a row under the tile.
    when {
        d.kind == "light" && d.dimmable && d.available -> TileSteps(
            onMinus = { act(d, "brightness", ((d.brightness ?: 0) - 20).coerceAtLeast(0).toDouble(), null) },
            onPlus = { act(d, "brightness", ((d.brightness ?: 0) + 20).coerceAtMost(100).toDouble(), null) })
        d.kind == "climate" && d.available && d.target != null -> TileSteps(
            onMinus = { act(d, "temperature", d.target - 0.5, null) }, onPlus = { act(d, "temperature", d.target + 0.5, null) })
    }
    if (d.available) Column(Modifier.width(240.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        d.options.Controls(d.id) { action, value, option -> act(d, action, value, option) }
    }
    }
}

@Composable
private fun TileSteps(onMinus: () -> Unit, onPlus: () -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        HomePill("−", false, onClick = onMinus)
        HomePill("+", false, onClick = onPlus)
    }
}

/**
 * Shows "Doorbell rang" in the top corner for 30 seconds when AuraCore reports a doorbell press. It listens
 * to AuraCore's home-event stream (separate from the remote-control stream) and reconnects if it drops.
 */
@Composable
internal fun DoorbellAlerts(core: AuraCoreClient?) {
    var alert by remember { mutableStateOf<HomeEvt?>(null) }
    LaunchedEffect(core, core?.server) {
        val client = core ?: return@LaunchedEffect
        if (client.server == null) return@LaunchedEffect
        while (true) {
            client.homeEvents { msg ->
                if (msg["type"] == "HOME_EVENT") parseEvent(msg["event"] as? Map<*, *>)?.takeIf { it.kind == "chime" }?.let { alert = it }
            }
            delay(5_000)
        }
    }
    LaunchedEffect(alert) { if (alert != null) { delay(30_000); alert = null } }
    val e = alert ?: return
    Box(Modifier.fillMaxSize().padding(28.dp), contentAlignment = Alignment.TopEnd) {
        Surface(shape = RoundedCornerShape(24.dp), color = HomePanel, shadowElevation = 12.dp) {
            Row(Modifier.padding(horizontal = 22.dp, vertical = 18.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Box(Modifier.size(52.dp).background(HomeBrand, CircleShape), contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.Doorbell, null, Modifier.size(28.dp), tint = Color.White)
                }
                Column {
                    Text(t("Doorbell rang"), fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                    Text(listOf(e.deviceName, eventClock(e.time)).filter { it.isNotEmpty() }.joinToString(" · "), color = HomeMuted, fontSize = 15.sp)
                }
            }
        }
    }
}
