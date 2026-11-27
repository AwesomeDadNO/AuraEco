package no.aura.launcher

import kotlin.test.Test
import kotlin.test.assertEquals

class PlayerControlsModelTest {
    @Test
    fun videoSkipStaysWithinTheTimeline() {
        assertEquals(0L, seekVideoPosition(4_000, -10_000, 25_000))
        assertEquals(25_000L, seekVideoPosition(20_000, 10_000, 25_000))
        assertEquals(15_000L, seekVideoPosition(5_000, 10_000, 25_000))
    }
}
