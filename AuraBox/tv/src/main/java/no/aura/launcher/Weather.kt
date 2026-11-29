package no.aura.launcher

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.TimeZone
import kotlin.coroutines.resume

// Today's weather next to the clock. The place comes from the TV's own settings:
// its location (Settings → Location) when allowed, otherwise the city of its time
// zone. Forecasts come from Open-Meteo, which needs no key; only coordinates
// rounded to about 10 km are sent.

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
    WeatherKind.CLEAR -> "Klart"
    WeatherKind.PARTLY_CLOUDY -> "Delvis skyet"
    WeatherKind.CLOUDY -> "Skyet"
    WeatherKind.FOG -> "Tåke"
    WeatherKind.DRIZZLE -> "Yr"
    WeatherKind.RAIN -> "Regn"
    WeatherKind.SNOW -> "Snø"
    WeatherKind.THUNDER -> "Torden"
}

/** Now, today's high and low, and today's weather. */
internal data class TodayWeather(val now: Int, val high: Int?, val low: Int?, val kind: WeatherKind, val isDay: Boolean)

internal fun parseOpenMeteo(json: String): TodayWeather? = runCatching {
    val root = JSONObject(json)
    val current = root.getJSONObject("current")
    val daily = root.optJSONObject("daily")
    fun first(name: String) = daily?.optJSONArray(name)?.takeIf { it.length() > 0 }
    val code = first("weather_code")?.optInt(0) ?: current.getInt("weather_code")
    TodayWeather(
        now = Math.round(current.getDouble("temperature_2m")).toInt(),
        high = first("temperature_2m_max")?.let { Math.round(it.getDouble(0)).toInt() },
        low = first("temperature_2m_min")?.let { Math.round(it.getDouble(0)).toInt() },
        kind = weatherKind(code),
        isDay = current.optInt("is_day", 1) == 1,
    )
}.getOrNull()

/** "Europe/Oslo" -> "Oslo", "America/New_York" -> "New York"; null for ids like "UTC". */
internal fun timeZoneCity(id: String): String? =
    id.takeIf { '/' in it && !it.startsWith("Etc/") }?.substringAfterLast('/')?.replace('_', ' ')?.takeIf { it.isNotBlank() }

internal fun parseGeocode(json: String): Pair<Double, Double>? = runCatching {
    val hit = JSONObject(json).getJSONArray("results").getJSONObject(0)
    hit.getDouble("latitude") to hit.getDouble("longitude")
}.getOrNull()

/** About 10 km: precise enough for a forecast, vague enough to keep the home private. */
internal fun roundCoordinate(value: Double): Double = Math.round(value * 10) / 10.0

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

internal class LocalWeather(context: Context) {
    private val app = context.applicationContext
    var today by mutableStateOf<TodayWeather?>(null)
        private set

    val hasLocationPermission: Boolean
        get() = app.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    suspend fun refresh(city: String) {
        val place = if (city.isBlank()) deviceLocation() ?: timeZoneLocation() else cityLocation(city)
        if (place == null) { today = null; return }
        val (lat, lon) = roundCoordinate(place.first) to roundCoordinate(place.second)
        val body = get("https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon" +
            "&current=temperature_2m,weather_code,is_day&daily=weather_code,temperature_2m_max,temperature_2m_min" +
            "&forecast_days=1&timezone=auto") ?: return
        parseOpenMeteo(body)?.let { today = it }
    }

    /** The TV's own location, if Location is on in its settings and AuraOS may use it. */
    @SuppressLint("MissingPermission")
    private suspend fun deviceLocation(): Pair<Double, Double>? {
        if (!hasLocationPermission) return null
        val lm = app.getSystemService(LocationManager::class.java) ?: return null
        val providers = runCatching { lm.getProviders(true) }.getOrDefault(emptyList())
        providers.mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
            .maxByOrNull { it.time }?.let { return it.latitude to it.longitude }
        // Nothing cached yet: ask once for a fresh coarse position.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val provider = providers.firstOrNull { it == LocationManager.NETWORK_PROVIDER || it == "fused" }
            ?: return null
        return withTimeoutOrNull(8_000) {
            suspendCancellableCoroutine { cont ->
                val cancel = android.os.CancellationSignal()
                cont.invokeOnCancellation { cancel.cancel() }
                runCatching {
                    lm.getCurrentLocation(provider, cancel, app.mainExecutor) { loc ->
                        if (cont.isActive) cont.resume(loc?.let { it.latitude to it.longitude })
                    }
                }.onFailure { if (cont.isActive) cont.resume(null) }
            }
        }
    }

    /** The city of the time zone set on the TV. */
    private suspend fun timeZoneLocation(): Pair<Double, Double>? {
        val city = timeZoneCity(TimeZone.getDefault().id) ?: return null
        return cityLocation(city)
    }

    private suspend fun cityLocation(city: String): Pair<Double, Double>? {
        return get("https://geocoding-api.open-meteo.com/v1/search?count=1&name=" + URLEncoder.encode(city, "UTF-8"))
            ?.let(::parseGeocode)
    }

    private suspend fun get(url: String): String? = withContext(Dispatchers.IO) {
        runCatching {
            val conn = URL(url).openConnection() as HttpURLConnection
            try {
                conn.connectTimeout = 6_000; conn.readTimeout = 8_000
                conn.setRequestProperty("Accept", "application/json")
                if (conn.responseCode != 200) null
                else conn.inputStream.use { String(it.readNBytesCompat(128 * 1024), Charsets.UTF_8) }
            } finally { conn.disconnect() }
        }.getOrNull()
    }
}

private fun java.io.InputStream.readNBytesCompat(max: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(8192)
    while (out.size() < max) {
        val n = read(buf, 0, minOf(buf.size, max - out.size()))
        if (n < 0) break
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}

/** Weather icon, temperature now, and today's high/low. Nothing while unknown. */
@Composable
internal fun WeatherWidget(weather: LocalWeather) {
    val today = weather.today ?: return
    Row(Modifier.semantics { contentDescription = "${weatherLabel(today.kind)}, ${today.now} grader" },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Icon(weatherIcon(today.kind, today.isDay), null, Modifier.size(19.dp), tint = Color(0xFFFFD27A))
        Text("${today.now}°", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        if (today.high != null && today.low != null) Text("${today.high}° / ${today.low}°", fontSize = 12.sp, color = Color.LightGray)
    }
}
