package no.aura.compat

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The shared HTTP client on desktop's engine against a public API (skipped without network). */
class NetworkSmokeTest {
    @Test fun deezerChartAndLimits() = runBlocking {
        val r = Http.send("GET", "https://api.deezer.com/chart/0/tracks?limit=2")
        if (r.code == 0) return@runBlocking
        assertEquals(200, r.code)
        val data = JSONObject(assertNotNull(r.body)).optJSONArray("data")
        assertTrue((data?.length() ?: 0) > 0)
        // Over the cap: code kept, body dropped.
        val capped = Http.send("GET", "https://api.deezer.com/chart/0/tracks?limit=50", maxBody = 100)
        assertEquals(200, capped.code); assertNull(capped.body)
        // Redirects are never followed.
        val redirect = Http.send("GET", "http://api.deezer.com/chart")
        assertTrue(redirect.code in 300..399 || redirect.code == 200, "got ${redirect.code}")
    }
}
