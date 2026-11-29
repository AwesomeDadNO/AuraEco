package no.aura.launcher

import androidx.compose.ui.unit.IntRect
import kotlin.test.Test
import kotlin.test.assertEquals

class HdrLetterboxTest {
    @Test
    fun blackLayersCoverOnlyTheSpaceOutsideTheVideo() {
        assertEquals(
            listOf(IntRect(0, 0, 1920, 140), IntRect(0, 940, 1920, 1080)),
            hdrLetterboxRects(1920, 1080, IntRect(0, 140, 1920, 940)),
        )
        assertEquals(
            listOf(IntRect(0, 0, 240, 1080), IntRect(1680, 0, 1920, 1080)),
            hdrLetterboxRects(1920, 1080, IntRect(240, 0, 1680, 1080)),
        )
    }

    @Test
    fun fullscreenAndUnlaidOutVideoDoNotGetAnyBlackLayers() {
        assertEquals(emptyList(), hdrLetterboxRects(1920, 1080, IntRect(-10, -10, 1930, 1090)))
        assertEquals(emptyList(), hdrLetterboxRects(1920, 1080, IntRect(0, 0, 0, 0)))
    }
}
