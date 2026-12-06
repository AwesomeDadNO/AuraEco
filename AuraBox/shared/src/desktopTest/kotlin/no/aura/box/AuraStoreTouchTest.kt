package no.aura.box.jvm

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.Density
import no.aura.box.AuraStoreBuiltInPlugin
import kotlin.test.Test
import kotlin.test.assertTrue

@OptIn(ExperimentalComposeUiApi::class)
class AuraStoreTouchTest {
    private class Prefs : JvmPrefs {
        override fun getString(key: String): String? = null
        override fun putString(key: String, value: String?) = true
    }

    @Test fun storeRefreshBetweenFingerDownAndUpDoesNotCancelTabClick() {
        val prefs = Prefs()
        val api = AuraStoreApi(prefs)
        val scene = ImageComposeScene(400, 900, Density(1f)) {
            api.Content(emptyList(), AuraStoreBuiltInPlugin(false, { true }, {}), null)
        }
        try {
            scene.render(0)
            scene.sendPointerEvent(PointerEventType.Press, Offset(160f, 20f))
            api.select(prefs)
            scene.render(100_000_000)
            scene.sendPointerEvent(PointerEventType.Release, Offset(160f, 20f))
            val pixel = scene.render(200_000_000).toComposeImageBitmap().toPixelMap()[160, 4]
            assertTrue(pixel.red > .8f && pixel.green > .2f && pixel.green < .65f, "Installed tab did not remain selected after a store refresh: $pixel")
        } finally { scene.close() }
    }
}
