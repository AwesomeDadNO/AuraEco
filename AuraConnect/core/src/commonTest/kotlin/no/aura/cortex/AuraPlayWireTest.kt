package no.aura.cortex

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AuraPlayWireTest {
    @Test fun v2FieldsRoundTrip() {
        val track = AuraTrackReference("plex:123", "Song", "Artist", 200_000, "NOABC2400001", null, "Album",
            AuraPlaySource.PLEX, "123", "machine-abc")
        assertEquals(track, AuraTrackReference.fromWire(track.toWire()))
    }

    @Test fun sourceRefsNeverCarryUrlsPathsOrQueries() {
        fun ref(value: String) = AuraTrackReference.fromWire(
            mapOf("id" to "x", "title" to "t", "artist" to "a", "source" to "plex", "sourceRef" to value, "sourceServer" to value),
        )!!
        listOf(
            "http://10.0.0.2:32400/library/parts/1/file.mp3?X-Plex-Token=secret",
            "/storage/emulated/0/Music/song.mp3",
            "123?X-Plex-Token=secret",
            "a&api_key=secret",
        ).forEach {
            assertNull(ref(it).sourceRef, it)
            assertNull(ref(it).sourceServer, it)
        }
        assertEquals("98765", ref("98765").sourceRef)
    }

    @Test fun unknownSourceIsDroppedAndV1TracksStillParse() {
        val v1 = AuraTrackReference.fromWire(mapOf("id" to "3135556", "title" to "Harder", "artist" to "Daft Punk", "durationMs" to 224_000))!!
        assertNull(v1.source)
        assertNull(AuraTrackReference.fromWire(mapOf("id" to "x", "source" to "ftp"))!!.source)
    }
}
