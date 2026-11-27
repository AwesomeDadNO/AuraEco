package no.aura.launcher

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class WeatherTest {
    @Test
    fun `wmo codes map to kinds of weather`() {
        assertEquals(WeatherKind.CLEAR, weatherKind(0))
        assertEquals(WeatherKind.PARTLY_CLOUDY, weatherKind(2))
        assertEquals(WeatherKind.CLOUDY, weatherKind(3))
        assertEquals(WeatherKind.FOG, weatherKind(45))
        assertEquals(WeatherKind.DRIZZLE, weatherKind(53))
        assertEquals(WeatherKind.RAIN, weatherKind(81))
        assertEquals(WeatherKind.SNOW, weatherKind(73))
        assertEquals(WeatherKind.THUNDER, weatherKind(95))
    }

    @Test
    fun `open meteo answer gives now high low and todays weather`() {
        val json = """{"current":{"temperature_2m":6.6,"weather_code":3,"is_day":0},
            "daily":{"weather_code":[61],"temperature_2m_max":[8.4],"temperature_2m_min":[2.5]}}"""
        assertEquals(TodayWeather(now = 7, high = 8, low = 3, kind = WeatherKind.RAIN, isDay = false), parseOpenMeteo(json))
        assertNull(parseOpenMeteo("{}"))
    }

    @Test
    fun `time zone gives a city and coordinates are rounded`() {
        assertEquals("Oslo", timeZoneCity("Europe/Oslo"))
        assertEquals("New York", timeZoneCity("America/New_York"))
        assertNull(timeZoneCity("UTC"))
        assertNull(timeZoneCity("Etc/GMT+1"))
        assertEquals(59.9, roundCoordinate(59.9139))
        assertEquals(10.8, roundCoordinate(10.7522))
        assertEquals(59.91 to 10.75, parseGeocode("""{"results":[{"latitude":59.91,"longitude":10.75}]}"""))
    }

    @Test
    fun `live apps are recognised by name`() {
        kotlin.test.assertTrue(isLiveApp("NRK TV"))
        kotlin.test.assertTrue(isLiveApp("TV 2 Play"))
        kotlin.test.assertTrue(!isLiveApp("Netflix"))
    }
}
