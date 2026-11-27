package no.aura.launcher

import kotlin.test.Test
import kotlin.test.assertEquals

class TvViewportTest {
    @Test
    fun sameLogicalCanvasAt1080pAnd4K() {
        val hd = tvViewportDensity(1920, 1080, 2f)
        val uhd = tvViewportDensity(3840, 2160, 2f)
        assertEquals(1440f / 1.16f, 1920f / hd, .01f)
        assertEquals(810f / 1.16f, 1080f / hd, .01f)
        assertEquals(1440f / 1.16f, 3840f / uhd, .01f)
        assertEquals(810f / 1.16f, 2160f / uhd, .01f)
    }

    @Test
    fun fitsShorterWindowAndPreservesFallbackBeforeLayout() {
        assertEquals(810f / 1.16f, 900f / tvViewportDensity(1920, 900, 2f), .01f)
        assertEquals(2f, tvViewportDensity(0, 0, 2f))
    }
}
