package no.aura.launcher

import no.aura.os.v2.mediaserver.LibraryType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MediaServerVisibilityTest {
    @Test
    fun `server destination requires reachable movie or show library`() {
        assertFalse(hasConnectedVideoServer(0, reachable = true, libraryTypes = emptyList()))
        assertFalse(hasConnectedVideoServer(1, reachable = true, libraryTypes = listOf(LibraryType.MUSIC)))
        assertFalse(hasConnectedVideoServer(1, reachable = false, libraryTypes = listOf(LibraryType.MOVIES)))
        assertTrue(hasConnectedVideoServer(1, reachable = true, libraryTypes = listOf(LibraryType.SHOWS)))
    }

    @Test
    fun `video server state preserves last resolved value while refreshing`() {
        assertEquals(VideoServerState.AVAILABLE, stableVideoServerState(VideoServerState.AVAILABLE, loading = true, resolved = false))
        assertEquals(VideoServerState.UNAVAILABLE, stableVideoServerState(VideoServerState.AVAILABLE, loading = false, resolved = false))
    }
}
