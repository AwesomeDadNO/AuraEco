package no.aura.box.desktop

import java.nio.file.Files
import java.util.Properties
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import no.aura.box.AuraAmpWidgetState
import no.aura.box.AuraAmpUpcomingTrack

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
            fields.setProperty("artwork", "https://example.invalid/cover.jpg")
            fields.setProperty("transport", "1")
            Files.newOutputStream(snapshot).use { fields.store(it, null) }
            assertEquals(AuraAmpWidgetState("På vei hjem", "Aura", false, "https://example.invalid/cover.jpg", true),
                readAuraAmpWidget(directory, 11_000))
            fields.setProperty("artwork", "file:///private/cover.jpg")
            Files.newOutputStream(snapshot).use { fields.store(it, null) }
            assertNull(readAuraAmpWidget(directory, 11_000)?.artwork)
            assertNull(readAuraAmpWidget(directory, 23_000))
            fields.setProperty("playlist", "Workout")
            fields.setProperty("next1.title", "Unshatter")
            fields.setProperty("next1.artwork", "https://example.invalid/next.jpg")
            Files.newOutputStream(snapshot).use { fields.store(it, null) }
            val updated = readAuraAmpWidget(directory, 11_000)
            assertEquals("Workout", updated?.playlist)
            assertEquals(listOf(AuraAmpUpcomingTrack("Unshatter", "", "https://example.invalid/next.jpg")), updated?.upcoming)
            Files.write(snapshot, ByteArray(24_577))
            assertNull(readAuraAmpWidget(directory, 11_000))
        } finally {
            Files.deleteIfExists(snapshot)
            Files.deleteIfExists(directory)
        }
    }
}
