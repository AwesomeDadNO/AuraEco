package no.aura.launcher

import org.json.JSONObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AmcClientTest {
    @Test
    fun `server discovery reply maps to local http endpoint`() {
        val found = parseAmcDiscovery("AURA-HERE|1|amc-123|Musikkstua|SERVER|8484", "192.168.10.20")

        assertEquals("amc-123", found?.id)
        assertEquals("Musikkstua", found?.name)
        assertEquals("http://192.168.10.20:8484", found?.baseUrl)
    }

    @Test
    fun `non server and malformed discovery replies are ignored`() {
        assertNull(parseAmcDiscovery("AURA-HERE|1|phone|Pixel|PHONE|47131", "192.168.10.3"))
        assertNull(parseAmcDiscovery("AURA-HERE|1|bad id|AMC|SERVER|8484", "192.168.10.3"))
        assertNull(parseAmcDiscovery("AURA-HERE|1|amc|AMC|SERVER|99999", "192.168.10.3"))
    }

    @Test
    fun `library page maps signed relative urls into playable amp tracks`() {
        val json = JSONObject("""{
          "items":[{"id":"track-a","title":"Dangerous","artist":"Sleep Token",
            "stream_url":"/api/library/stream/track-a?d=tv&e=2&s=sig",
            "cover_url":"/api/library/cover/album-a?d=tv&e=2&s=sig"}],
          "total":1
        }""")

        val tracks = parseAmcTracks(json, "http://192.168.10.20:8484")

        assertEquals(1, tracks.size)
        assertEquals("amc:track-a", tracks.single().id)
        assertEquals("http://192.168.10.20:8484/api/library/stream/track-a?d=tv&e=2&s=sig", tracks.single().directUrl)
        assertEquals("http://192.168.10.20:8484/api/library/cover/album-a?d=tv&e=2&s=sig", tracks.single().cover)
    }

    @Test
    fun `musicbrainz discovery maps downloadable release metadata`() {
        val releases = parseAmcReleases(JSONObject("""{"albums":[{
          "id":"rg-1","title":"Dangerous","artist":"Sleep Token","year":"2025","type":"Album",
          "cover_url":"https://coverartarchive.org/release-group/rg-1/front-250"
        }]}"""))

        assertEquals(1, releases.size)
        assertEquals("rg-1", releases.single().id)
        assertEquals("Dangerous", releases.single().title)
        assertEquals("2025 · Album", releases.single().subtitle)
    }

    @Test
    fun `music status gates download button by server and device capability`() {
        val enabled = parseAmcMusicStatus(JSONObject("""{"discover":true,"download":true,"can_download":true,"service":"torbox"}"""))
        val blocked = parseAmcMusicStatus(JSONObject("""{"discover":true,"download":true,"can_download":false}"""))

        assertTrue(enabled.canDownload)
        assertEquals("torbox", enabled.service)
        assertFalse(blocked.canDownload)
    }

    @Test
    fun `combined music search keeps playable library and downloadable album and song hits`() {
        val result = parseAmcMusicSearch(JSONObject("""{
          "library":{"tracks":[{"id":"track-a","title":"Dangerous","artist":"Sleep Token",
            "stream_url":"/api/library/stream/track-a?d=tv&e=2&s=sig"}]},
          "albums":[{"id":"rg-1","title":"Even in Arcadia","artist":"Sleep Token","type":"Album"}],
          "songs":[{"id":"song-1","title":"Dangerous","artist":"Sleep Token","album":"Even in Arcadia","release_id":"rg-1"}]
        }"""), "http://192.168.10.20:8484")

        assertEquals("amc:track-a", result.library.single().id)
        assertEquals("rg-1", result.albums.single().id)
        assertEquals("rg-1", result.songs.single().releaseId)
    }

    @Test
    fun `superseded search answer is marked so it cannot wipe newer results`() {
        val stale = parseAmcMusicSearch(JSONObject("""{"library":{"tracks":[]},"albums":[],"songs":[],"superseded":true}"""),
            "http://192.168.10.20:8484")
        val fresh = parseAmcMusicSearch(JSONObject("""{"albums":[],"songs":[]}"""), "http://192.168.10.20:8484")

        assertTrue(stale.superseded)
        assertFalse(fresh.superseded)
    }

    @Test
    fun `download list maps progress and completed album ids`() {
        val jobs = parseAmcDownloads(JSONObject("""{"items":[{
          "id":"dl-1","artist":"Sleep Token","album":"Even in Arcadia","state":"done",
          "status":"Ferdig","progress":1.0,"album_ids":["album-9"],"mine":true
        }]}"""))

        assertEquals("dl-1", jobs.single().id)
        assertEquals(1f, jobs.single().progress)
        assertEquals(listOf("album-9"), jobs.single().albumIds)
    }

    @Test
    fun `sse event parser identifies library and download invalidations`() {
        assertEquals(AmcEventKind.LIBRARY, amcEventKind("library"))
        assertEquals(AmcEventKind.DOWNLOAD, amcEventKind("download"))
        assertEquals(AmcEventKind.HELLO, amcEventKind("hello"))
        assertEquals(AmcEventKind.IGNORE, amcEventKind("ping"))
    }
}
