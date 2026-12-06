package no.aura.home

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AuraHomeTest {

    @Test
    fun `no external http or cloud sdks in aurahome`() {
        val src = File("src/main/kotlin/no/aura/home")
        src.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { f ->
            val text = f.readText().lowercase()
            assertFalse(text.contains("https://"))
            assertFalse(text.contains("http://"))
        }
    }

    @Test
    fun `local encrypted sqlite state, cinema mode trigger, and realtime_control routing work`() {
        val db = File.createTempFile("aurahome-test-", ".db").apply { deleteOnExit() }
        val dispatched = mutableListOf<SealedHomeCommand>()
        AuraHomeEngine(db.absolutePath, adapterDispatcher = { cmd ->
            dispatched.add(cmd)
            true
        }).use { engine ->
            engine.upsertDevice(HomeDevice("light-stue", "Stue", "Taklys", DeviceKind.LIGHT, LocalAdapter.MATTER_LOCAL, isOn = true, level = 100))
            engine.upsertDevice(HomeDevice("lock-ytterdor", "Gang", "Ytterdør", DeviceKind.DOOR_LOCK, LocalAdapter.LAN_BRIDGE, locked = false))

            assertTrue(engine.triggerCinemaMode("light-stue", "lock-ytterdor"))

            val devices = engine.listDevices().associateBy { it.id }
            assertEquals(15, devices["light-stue"]?.level)
            assertTrue(devices["lock-ytterdor"]?.locked == true)

            val lockCmd = dispatched.first { it.deviceId == "lock-ytterdor" }
            assertEquals("REALTIME_CONTROL", lockCmd.qosTag)
            assertTrue(engine.decryptCommand(lockCmd).contains("LOCK:VERIFY"))

            val html = AuraHomeUi.renderHtml(devices.values.toList(), cinemaModeActive = true)
            assertTrue(html.contains("#0B0D12"))
            assertTrue(html.contains("#FF7A00"))
            assertTrue(html.contains("Kinomodus: AKTIV"))
        }
    }
}
