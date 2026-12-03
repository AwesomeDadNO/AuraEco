package no.aura.box.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import no.aura.box.SmartHomeLink
import no.aura.box.t
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.time.Clock
import kotlin.time.Instant

// The smart home page for desktop and tablets (mouse and touch): rooms, scenes and devices from AuraCore
// (Home Assistant, Philips Hue, Matter, Google Nest), plus a doorbell alert. The TV has its own remote-driven page.

private data class HomeEvent(val device: String, val deviceName: String, val kind: String, val time: String)

private data class HomeDevice(
    val id: String, val name: String, val kind: String, val room: String, val on: Boolean, val available: Boolean,
    val dimmable: Boolean, val brightness: Int?, val value: Double?, val target: Double?, val unit: String,
    val deviceClass: String, val lastEvent: HomeEvent?, val options: AuraHomeOptions,
)

private class HomeData(val rooms: List<String>, val devices: List<HomeDevice>, val scenes: List<HomeDevice>)

private fun Any?.str() = this as? String ?: ""
private fun Any?.dbl() = (this as? Number)?.toDouble()

private fun parseEvent(m: Map<*, *>?) = m?.let { HomeEvent(it["device"].str(), it["device_name"].str(), it["kind"].str(), it["time"].str()) }

private fun parseDevice(m: Map<*, *>) = HomeDevice(
    id = m["id"].str(), name = m["name"].str(), kind = m["kind"].str(), room = m["room"].str(), on = m["on"] == true,
    available = m["available"] != false, dimmable = m["dimmable"] == true, brightness = m["brightness"].dbl()?.toInt(),
    value = m["value"].dbl(), target = m["target"].dbl(), unit = m["unit"].str(), deviceClass = m["device_class"].str(),
    lastEvent = parseEvent(m["last_event"] as? Map<*, *>), options = AuraHomeOptions.parse(m),
)

private fun parseHome(json: Map<String, Any?>) = HomeData(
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

/** "21:04" for today, otherwise "29.11 21:04". */
private fun eventClock(iso: String): String = runCatching {
    val zone = TimeZone.currentSystemDefault()
    val at = Instant.parse(iso).toLocalDateTime(zone)
    val today = Clock.System.now().toLocalDateTime(zone).date
    val clock = "${at.hour.toString().padStart(2, '0')}:${at.minute.toString().padStart(2, '0')}"
    if (at.date == today) clock else "${at.day}.${at.month.ordinal + 1} $clock"
}.getOrDefault("")

private fun num(v: Double): String {
    val tenths = (v * 10).roundToInt()
    return if (tenths % 10 == 0) (tenths / 10).toString() else "${tenths / 10}.${abs(tenths % 10)}"
}

private fun stateText(d: HomeDevice): String = when {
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

private fun iconFor(d: HomeDevice): ImageVector = when (d.kind) {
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
internal fun SmartHomePage(link: SmartHomeLink?) {
    val scope = rememberCoroutineScope()
    var data by remember { mutableStateOf<HomeData?>(null) }
    var failed by remember { mutableStateOf(false) }
    var room by remember { mutableStateOf<String?>(null) }

    suspend fun load(l: SmartHomeLink) {
        val json = l.snapshot()
        if (json != null) { data = parseHome(json); failed = false } else failed = true
    }
    // Keep the page current while it is open: lights switched elsewhere, new doorbell events.
    LaunchedEffect(link) {
        val l = link ?: return@LaunchedEffect
        while (true) { load(l); delay(10_000) }
    }
    var actionFailed by remember { mutableStateOf(false) }
    fun act(d: HomeDevice, action: String, value: Double? = null, option: String? = null) {
        val l = link ?: return
        scope.launch {
            actionFailed = !(if (option == null) l.action(d.id, action, value) else l.actionOption(d.id, action, option))
            delay(400)
            load(l)
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(t("Smart home"), fontSize = 30.sp, fontWeight = FontWeight.ExtraBold)
        if (actionFailed) Text(t("AuraCore could not control this device."), color = Orange)
        val current = data
        when {
            link == null -> { Text(t("Connect AuraBox to AuraCore to use smart home."), color = Muted); return@Column }
            failed && current == null -> { Text(t("Could not reach AuraCore."), color = Muted); return@Column }
            current == null -> return@Column
            current.devices.isEmpty() && current.scenes.isEmpty() -> {
                Text(t("No smart home devices yet. Connect Home Assistant, Philips Hue, Matter or Google Nest in AuraCore under Integrations."), color = Muted)
                return@Column
            }
        }
        val home = current!!
        Text(t("Lights on: %s", home.devices.count { it.kind == "light" && it.on }), color = Muted)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterButton(t("All"), room == null) { room = null }
            home.rooms.forEach { r -> FilterButton(r, room == r) { room = r } }
        }
        val scenes = home.scenes.filter { room == null || it.room.isEmpty() || it.room == room }
        if (scenes.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                scenes.forEach { s -> Pill(s.name, Icons.Outlined.AutoAwesome) { act(s, "activate") } }
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            home.devices.filter { room == null || it.room == room }.forEach { d -> DeviceTile(d, showRoom = room == null, act = ::act) }
        }
    }
}

@Composable
private fun DeviceTile(d: HomeDevice, showRoom: Boolean, act: (HomeDevice, String, Double?, String?) -> Unit) {
    val lit = d.on && d.kind in toggleKinds
    val canToggle = d.available && d.kind in toggleKinds
    val (source, hovered) = rememberHighlight()
    Column(
        Modifier.width(250.dp).heightIn(min = 160.dp).clip(PanelShape).background(if (hovered && canToggle) SurfaceColor else PanelColor)
            .then(if (canToggle) Modifier.hoverable(source).clickable(interactionSource = source, indication = null) { act(d, "toggle", null, null) } else Modifier)
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(42.dp).background(PillDark, CircleShape), contentAlignment = Alignment.Center) {
                Icon(iconFor(d), null, Modifier.size(20.dp), tint = if (lit) Brand else Muted)
            }
            Spacer(Modifier.weight(1f))
            if (canToggle) Switch(d.on, { act(d, "toggle", null, null) }, colors = SwitchDefaults.colors(checkedTrackColor = Orange,
                checkedThumbColor = Color.White, uncheckedTrackColor = Night, uncheckedBorderColor = Night, uncheckedThumbColor = Muted))
        }
        if (d.kind == "sensor" || d.kind == "climate") d.value?.let {
            Text(num(it) + if (d.unit == "%") " %" else "°", fontSize = 32.sp, fontWeight = FontWeight.Light)
        }
        Text(d.name, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(listOfNotNull(d.room.takeIf { showRoom && it.isNotEmpty() }, stateText(d).takeIf { it.isNotEmpty() }).joinToString(" · "),
            color = if (lit) Brand else Muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (d.kind == "light" && d.dimmable && d.available) {
            var level by remember(d.id, d.brightness, d.on) { mutableFloatStateOf(if (d.on) (d.brightness ?: 100).toFloat() else 0f) }
            Slider(level, { level = it }, valueRange = 0f..100f, onValueChangeFinished = { act(d, "brightness", level.roundToInt().toDouble(), null) },
                colors = SliderDefaults.colors(thumbColor = Orange, activeTrackColor = Orange, inactiveTrackColor = Night))
        }
        if (d.kind == "climate" && d.available && d.target != null) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterButton("−", false) { act(d, "temperature", d.target - 0.5, null) }
            FilterButton("+", false) { act(d, "temperature", d.target + 0.5, null) }
        }
        if (d.kind == "lock" && d.available && d.on) FilterButton(t("Lock"), false) { act(d, "off", null, null) }
        if (d.available) d.options.Controls(d.id) { action, value, option -> act(d, action, value, option) }
    }
}

/** "Doorbell rang" in the top corner for 30 seconds when AuraCore reports a doorbell press; reconnects if the stream drops. */
@Composable
internal fun DoorbellAlert(link: SmartHomeLink?) {
    var alert by remember { mutableStateOf<HomeEvent?>(null) }
    LaunchedEffect(link) {
        val l = link ?: return@LaunchedEffect
        while (true) {
            l.events { msg ->
                if (msg["type"] == "HOME_EVENT") parseEvent(msg["event"] as? Map<*, *>)?.takeIf { it.kind == "chime" }?.let { alert = it }
            }
            delay(5_000)
        }
    }
    LaunchedEffect(alert) { if (alert != null) { delay(30_000); alert = null } }
    val e = alert ?: return
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.TopEnd) {
        Surface(shape = RoundedCornerShape(24.dp), color = PanelColor, shadowElevation = 12.dp, onClick = { alert = null }) {
            Row(Modifier.padding(horizontal = 20.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Box(Modifier.size(48.dp).background(Brand, CircleShape), contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.Doorbell, null, Modifier.size(26.dp), tint = Color.White)
                }
                Column {
                    Text(t("Doorbell rang"), fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                    Text(listOf(e.deviceName, eventClock(e.time)).filter { it.isNotEmpty() }.joinToString(" · "), color = Muted, fontSize = 14.sp)
                }
            }
        }
    }
}
