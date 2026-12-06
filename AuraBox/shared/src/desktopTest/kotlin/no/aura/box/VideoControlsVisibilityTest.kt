package no.aura.box.ui

import kotlin.test.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.Density

class VideoControlsVisibilityTest {
    @Test fun hidesAtTenSecondsAndCanBeReopenedOrDismissed() {
        var now = 0L
        val controls = VideoControlsVisibility { now }
        now = 9_999
        controls.expire()
        assertTrue(controls.visible)
        now = 10_000
        controls.expire()
        assertFalse(controls.visible)
        controls.toggle()
        assertTrue(controls.visible)
        now = 19_999
        controls.expire()
        assertTrue(controls.visible)
        now = 20_000
        controls.expire()
        assertFalse(controls.visible)
        controls.show()
        controls.hide()
        assertFalse(controls.visible)
    }
    @Test fun freshInputGetsTenSecondsAndPassivePlayerUpdatesDoNotExtendIt() {
        var now = 0L
        val controls = VideoControlsVisibility { now }
        now = 8_000
        controls.show()
        now = 10_000
        controls.expire()
        assertTrue(controls.visible)
        now = 18_000
        controls.expire()
        assertFalse(controls.visible)
    }
    @OptIn(ExperimentalComposeUiApi::class)
    @Test fun composeTimerSurvivesPositionUpdatesAndTouchTogglesAfterTimeout() {
        lateinit var controls: VideoControlsVisibility
        val position = mutableIntStateOf(0)
        val scene = ImageComposeScene(100, 100, Density(1f)) {
            position.intValue // Player position updates must not restart the deadline.
            controls = rememberVideoControlsVisibility("fixture")
            Box(Modifier.fillMaxSize().videoControlsMouse(controls).clickable { controls.toggle() })
        }
        val origin = System.nanoTime()
        try {
            scene.render(0)
            while (System.nanoTime() - origin < 10_300_000_000L) {
                position.intValue++
                scene.render(System.nanoTime() - origin)
                Thread.sleep(25)
            }
            scene.render(System.nanoTime() - origin)
            assertFalse(controls.visible, "Controls stayed visible after ten seconds")
            fun tap() {
                scene.sendPointerEvent(PointerEventType.Press, Offset(50f, 50f))
                scene.sendPointerEvent(PointerEventType.Release, Offset(50f, 50f))
                scene.render(System.nanoTime() - origin)
            }
            tap()
            assertTrue(controls.visible, "Touch did not restore controls")
            tap()
            assertFalse(controls.visible, "Touch did not dismiss controls")
        } finally { scene.close() }
    }

}
