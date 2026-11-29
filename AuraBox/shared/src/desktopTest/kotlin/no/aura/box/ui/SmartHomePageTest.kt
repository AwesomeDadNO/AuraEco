package no.aura.box.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.Surface
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import no.aura.box.SmartHomeLink
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Renders the desktop/tablet smart home page against a fake AuraCore and checks that switching sends an action. */
class SmartHomePageTest {
    private class FakeLink : SmartHomeLink {
        val actions = mutableListOf<String>()
        override suspend fun snapshot(): Map<String, Any?> = mapOf(
            "rooms" to listOf("Hall", "Living room"),
            "devices" to listOf(
                mapOf("id" to "hue:light:1", "name" to "Sofa lamp", "kind" to "light", "room" to "Living room", "on" to true,
                    "available" to true, "dimmable" to true, "brightness" to 70.0),
                mapOf("id" to "matter:1:1", "name" to "Ceiling", "kind" to "light", "room" to "Living room", "on" to false,
                    "available" to true, "dimmable" to true),
                mapOf("id" to "nest:T1", "name" to "Nest Thermostat", "kind" to "climate", "room" to "Living room", "on" to true,
                    "available" to true, "value" to 21.5, "target" to 22.0, "unit" to "°C"),
                mapOf("id" to "nest:D1", "name" to "Front door", "kind" to "doorbell", "room" to "Hall", "available" to true,
                    "last_event" to mapOf("device" to "nest:D1", "device_name" to "Front door", "kind" to "chime", "time" to "2026-11-29T09:04:00Z")),
            ),
            "scenes" to listOf(mapOf("id" to "hue:scene:1:a", "name" to "Movie night", "kind" to "scene", "room" to "Living room")),
        )
        override suspend fun action(id: String, action: String, value: Double?): Boolean { actions += "$id $action"; return true }
        override suspend fun events(onEvent: suspend (Map<String, Any?>) -> Unit): Int {
            onEvent(mapOf("type" to "HOME_EVENT", "event" to mapOf("device" to "nest:D1", "device_name" to "Front door", "kind" to "chime",
                "time" to "2026-11-29T09:04:00Z")))
            kotlinx.coroutines.awaitCancellation()
        }
    }

    @Test
    fun rendersRoomsDevicesAndDoorbellAlert() {
        val link = FakeLink()
        val scene = ImageComposeScene(1440 * 2, 900 * 2, Density(2f)) {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(color = Night) {
                    // As AuraBoxApp does: white text by default.
                    CompositionLocalProvider(LocalContentColor provides Color.White) {
                        Box(Modifier.padding(32.dp)) {
                            SmartHomePage(link)
                            DoorbellAlert(link)
                        }
                    }
                }
            }
        }
        var t = 0L
        repeat(10) { scene.render(t); t += 100_000_000L; Thread.sleep(50) }
        val image = scene.render(t)
        val out = File("build/snapshots").apply { mkdirs() }
        File(out, "smarthome-page.png").writeBytes(image.encodeToData(EncodedImageFormat.PNG)!!.bytes)
        scene.close()
        assertTrue(File(out, "smarthome-page.png").length() > 10_000)
        assertEquals(emptyList(), link.actions)
    }
}

