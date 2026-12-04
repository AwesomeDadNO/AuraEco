package no.aura.box.desktop

import java.nio.file.Files
import java.util.Properties
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import no.aura.box.AuraAmpWidgetState

class AuraAmpWidgetTest {
    @Test
    fun widgetRequiresAFreshBoundedSnapshot() {
        val directory = Files.createTempDirectory("auraamp-widget-test")
        val snapshot = directory.resolve("now-playing.properties")
        try {
            val fields = Properties().apply {
                setProperty("version", "1")
                setProperty("publishedAtMs", "10000")
                setProperty("title", "På vei hjem")
                setProperty("artist", "Aura")
                setProperty("playing", "false")
            }
            Files.newOutputStream(snapshot).use { fields.store(it, null) }
            assertEquals(AuraAmpWidgetState("På vei hjem", "Aura", false), readAuraAmpWidget(directory, 11_000))
            assertNull(readAuraAmpWidget(directory, 23_000))
            Files.write(snapshot, ByteArray(8193))
            assertNull(readAuraAmpWidget(directory, 11_000))
        } finally {
            Files.deleteIfExists(snapshot)
            Files.deleteIfExists(directory)
        }
    }
}
