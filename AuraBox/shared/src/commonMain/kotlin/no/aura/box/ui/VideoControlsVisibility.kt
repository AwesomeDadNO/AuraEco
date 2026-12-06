package no.aura.box.ui

import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.delay
import kotlin.time.TimeSource

private val controlClock = TimeSource.Monotonic.markNow()

/** Inactivity belongs to input, never the playback clock, pause state or buffering. */
@Stable
class VideoControlsVisibility(private val now: () -> Long = { controlClock.elapsedNow().inWholeMilliseconds }) {
    var visible by mutableStateOf(true)
        private set
    var deadline by mutableStateOf(now() + 10_000L)
        private set
    fun show() { deadline = now() + 10_000L; visible = true }
    fun hide() { visible = false }
    fun toggle() { if (visible) hide() else show() }
    fun expire() { if (now() >= deadline) hide() }
    fun remainingMillis() = (deadline - now()).coerceAtLeast(0L)
}

@Composable
fun rememberVideoControlsVisibility(key: Any?): VideoControlsVisibility {
    val controls = remember(key) { VideoControlsVisibility() }
    LaunchedEffect(controls, controls.visible, controls.deadline) {
        if (controls.visible) {
            delay(controls.remainingMillis())
            controls.expire()
        }
    }
    return controls
}

/** Observe mouse movement without consuming taps or child control gestures. */
fun Modifier.videoControlsMouse(controls: VideoControlsVisibility): Modifier = pointerInput(controls) {
    awaitPointerEventScope {
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (event.type == PointerEventType.Press && controls.visible) controls.show()
            if (event.type == PointerEventType.Move && event.changes.any {
                it.type == PointerType.Mouse && it.position != it.previousPosition
            }) controls.show()
        }
    }
}
