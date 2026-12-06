package no.aura.amp.desktop.ui.components

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import no.aura.amp.desktop.i18n.AuraAmpI18n
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

private val timeFmt = DateTimeFormatter.ofPattern("HH:mm")

internal actual fun currentClockDisplay(): Pair<String, String> {
    val now = LocalDateTime.now()
    val locale = runCatching { Locale.forLanguageTag(AuraAmpI18n.language.code) }.getOrDefault(Locale.ENGLISH)
    val dateFmt = DateTimeFormatter.ofPattern("EEE d MMM", locale)
    return now.format(timeFmt) to now.format(dateFmt)
}

@Volatile
private var cachedWeather: ScreensaverWeather? = null
@Volatile
private var cachedWeatherAtMs: Long = 0L

internal actual suspend fun fetchScreensaverWeather(): ScreensaverWeather? = withContext(Dispatchers.IO) {
    val now = System.currentTimeMillis()
    cachedWeather?.takeIf { now - cachedWeatherAtMs < 20 * 60_000L }?.let { return@withContext it }

    runCatching {
        var city: String? = null
        var coords: Pair<Double, Double>? = null

        // 1. Try IP-based local coordinates + city first (accurate even when system TZ differs)
        runCatching {
            val ipJson = httpGetText("https://ipwho.is/")
            if (ipJson != null) {
                val obj = JSONObject(ipJson)
                if (obj.optBoolean("success", true) && obj.has("latitude") && obj.has("longitude")) {
                    val lat = obj.optDouble("latitude", Double.NaN)
                    val lon = obj.optDouble("longitude", Double.NaN)
                    if (!lat.isNaN() && !lon.isNaN()) {
                        coords = lat to lon
                        city = obj.optString("city").takeIf { it.isNotBlank() }
                    }
                }
            }
        }

        // 2. Fallback: derive city from system TimeZone and geocode via Open-Meteo
        if (coords == null) {
            val tzId = ZoneId.systemDefault().id
            val tzCity = tzId.takeIf { '/' in it && !it.startsWith("Etc/") }
                ?.substringAfterLast('/')
                ?.replace('_', ' ')
                ?.takeIf { it.isNotBlank() }
                ?: "Oslo"
            city = tzCity
            val geoJson = httpGetText(
                "https://geocoding-api.open-meteo.com/v1/search?count=1&name=" +
                    URLEncoder.encode(tzCity, "UTF-8")
            )
            if (geoJson != null) {
                val first = JSONObject(geoJson).optJSONArray("results")?.optJSONObject(0)
                if (first != null && first.has("latitude") && first.has("longitude")) {
                    coords = first.getDouble("latitude") to first.getDouble("longitude")
                    city = first.optString("name", tzCity)
                }
            }
        }

        val (rawLat, rawLon) = coords ?: return@runCatching null
        val lat = (rawLat * 10.0).roundToInt() / 10.0
        val lon = (rawLon * 10.0).roundToInt() / 10.0

        val forecastJson = httpGetText(
            "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon" +
                "&current=temperature_2m,weather_code,is_day&timezone=auto"
        ) ?: return@runCatching null

        val current = JSONObject(forecastJson).optJSONObject("current") ?: return@runCatching null
        val temp = current.getDouble("temperature_2m").roundToInt()
        val code = current.optInt("weather_code", 0)
        val isDay = current.optInt("is_day", 1) == 1

        ScreensaverWeather(
            tempC = temp,
            kind = screensaverWeatherKind(code),
            isDay = isDay,
            place = city.orEmpty(),
        ).also {
            cachedWeather = it
            cachedWeatherAtMs = now
        }
    }.getOrNull() ?: cachedWeather
}

private fun httpGetText(url: String): String? = runCatching {
    val conn = (URL(url).openConnection() as HttpURLConnection).apply {
        requestMethod = "GET"
        connectTimeout = 5_000
        readTimeout = 5_000
        setRequestProperty("Accept", "application/json")
    }
    try {
        if (conn.responseCode in 200..299) {
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } else null
    } finally {
        conn.disconnect()
    }
}.getOrNull()
