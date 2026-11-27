package no.aura.box

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.datetime.TimeZone
import no.aura.os.v2.tmdb.Json
import no.aura.os.v2.tmdb.dbl
import no.aura.os.v2.tmdb.int
import no.aura.os.v2.tmdb.list
import no.aura.os.v2.tmdb.obj
import kotlin.math.roundToInt

// Today's weather next to the clock (same rules as the TV app). The place is the
// device's location where allowed (Android tablet), else a city typed in
// Settings, else the city of the time zone. Forecasts come from Open-Meteo,
// which needs no key; only coordinates rounded to about 10 km are sent.

internal enum class WeatherKind { CLEAR, PARTLY_CLOUDY, CLOUDY, FOG, DRIZZLE, RAIN, SNOW, THUNDER }

/** WMO weather code (used by Open-Meteo) to a kind of weather. */
internal fun weatherKind(code: Int): WeatherKind = when (code) {
    0 -> WeatherKind.CLEAR
    1, 2 -> WeatherKind.PARTLY_CLOUDY
    45, 48 -> WeatherKind.FOG
    in 51..57 -> WeatherKind.DRIZZLE
    in 61..67, in 80..82 -> WeatherKind.RAIN
    in 71..77, 85, 86 -> WeatherKind.SNOW
    in 95..99 -> WeatherKind.THUNDER
    else -> WeatherKind.CLOUDY
}

internal fun weatherLabel(kind: WeatherKind): String = when (kind) {
    WeatherKind.CLEAR -> t("Clear")
    WeatherKind.PARTLY_CLOUDY -> t("Partly cloudy")
    WeatherKind.CLOUDY -> t("Cloudy")
    WeatherKind.FOG -> t("Fog")
    WeatherKind.DRIZZLE -> t("Drizzle")
    WeatherKind.RAIN -> t("Rain")
    WeatherKind.SNOW -> t("Snow")
    WeatherKind.THUNDER -> t("Thunder")
}

internal data class TodayWeather(val now: Int, val high: Int?, val low: Int?, val kind: WeatherKind, val isDay: Boolean)

internal fun parseOpenMeteo(json: String): TodayWeather? {
    val root = Json.parse(json).obj() ?: return null
    val current = root["current"].obj() ?: return null
    val daily = root["daily"].obj()
    fun first(name: String): Double? = daily?.get(name).list().firstOrNull() as? Double
    val code = first("weather_code")?.toInt() ?: current.int("weather_code") ?: return null
    return TodayWeather(
        now = current.dbl("temperature_2m")?.roundToInt() ?: return null,
        high = first("temperature_2m_max")?.roundToInt(),
        low = first("temperature_2m_min")?.roundToInt(),
        kind = weatherKind(code),
        isDay = (current.int("is_day") ?: 1) == 1,
    )
}

/** "Europe/Oslo" -> "Oslo", "America/New_York" -> "New York"; null for ids like "UTC". */
internal fun timeZoneCity(id: String): String? =
    id.takeIf { '/' in it && !it.startsWith("Etc/") }?.substringAfterLast('/')?.replace('_', ' ')?.takeIf { it.isNotBlank() }

internal fun parseGeocode(json: String): Pair<Double, Double>? {
    val hit = Json.parse(json).obj()?.get("results").list().firstOrNull().obj() ?: return null
    return (hit.dbl("latitude") ?: return null) to (hit.dbl("longitude") ?: return null)
}

/** About 10 km: precise enough for a forecast, vague enough to keep the home private. */
internal fun roundCoordinate(value: Double): Double = (value * 10).roundToInt() / 10.0

internal fun weatherIcon(kind: WeatherKind, isDay: Boolean): ImageVector = when (kind) {
    WeatherKind.CLEAR -> if (isDay) Icons.Outlined.WbSunny else Icons.Outlined.NightsStay
    WeatherKind.PARTLY_CLOUDY -> Icons.Outlined.WbCloudy
    WeatherKind.CLOUDY -> Icons.Outlined.Cloud
    WeatherKind.FOG -> Icons.Outlined.Dehaze
    WeatherKind.DRIZZLE -> Icons.Outlined.Grain
    WeatherKind.RAIN -> Icons.Outlined.Umbrella
    WeatherKind.SNOW -> Icons.Outlined.AcUnit
    WeatherKind.THUNDER -> Icons.Outlined.Thunderstorm
}

internal class LocalWeather(private val platform: AuraPlatform) {
    var today by mutableStateOf<TodayWeather?>(null)
        private set
    /** Where the forecast is for, shown in Settings. */
    var place by mutableStateOf<String?>(null)
        private set

    var city: String
        get() = platform.store.get("weather.city").orEmpty()
        set(value) { platform.store.put("weather.city", value.trim().take(80).ifBlank { null }) }

    suspend fun refresh() {
        val typed = city.takeIf { it.isNotBlank() }
        val located = if (typed == null) platform.deviceLocation()?.also { place = t("Device location") } else null
        val coordinates = located ?: run {
            val name = typed ?: timeZoneCity(TimeZone.currentSystemDefault().id) ?: return
            place = name
            Net.text("https://geocoding-api.open-meteo.com/v1/search?count=1&name=" + Net.encode(name))?.let(::parseGeocode)
        } ?: return
        val (lat, lon) = roundCoordinate(coordinates.first) to roundCoordinate(coordinates.second)
        val body = Net.text("https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon" +
            "&current=temperature_2m,weather_code,is_day&daily=weather_code,temperature_2m_max,temperature_2m_min" +
            "&forecast_days=1&timezone=auto", max = 128 * 1024) ?: return
        parseOpenMeteo(body)?.let { today = it }
    }
}

/** Weather icon, temperature now, and today's high/low. Nothing while unknown. */
@Composable
internal fun WeatherWidget(weather: LocalWeather, compact: Boolean = false) {
    val today = weather.today ?: return
    Row(Modifier.semantics { contentDescription = t("%s, %s degrees", weatherLabel(today.kind), today.now) },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Icon(weatherIcon(today.kind, today.isDay), null, Modifier.size(19.dp), tint = Color(0xFFFFD27A))
        Text("${today.now}°", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        if (!compact && today.high != null && today.low != null) Text("${today.high}° / ${today.low}°", fontSize = 12.sp, color = Color.LightGray)
    }
}
