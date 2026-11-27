package no.aura.launcher

import kotlin.test.Test
import kotlin.test.assertEquals

class VideoControlsTest {
    @Test
    fun sourceLabelsExcludeResolvedUrls() {
        assertEquals("2. 1080p · AuraCore", videoSourceLabel(1, "1080p", "AuraCore", "https://example.invalid/stream?key=secret"))
        assertEquals("1. Kilde", videoSourceLabel(0, "", "", ""))
    }
}
