package no.aura.cortex

import java.net.InetAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A phone steering AuraBox on a TV: keys and text arrive, and a device without control rights is refused. */
class AuraRemoteTest {
    private class Node(name: String, val type: AuraConnect.DeviceType) {
        val id = "$name-id"
        val connect = AuraConnect(AuraGuard().apply { configure(JcaGuardCrypto(), AuraGuard.InMemoryStorage(), AuraGuard.GuardPolicy()) })
        private val loop = Executors.newSingleThreadExecutor()
        val transport = TcpTransport(0, InetAddress.getByName("127.0.0.1"), 0) { 256 * 1024 }
        val port: Int
        init {
            transport.open()
            port = transport.localEndpoint()!!.second
            connect.configure(transport, AuraConnect.DeviceIdentity(id, name, type), loop = no.aura.compat.Executor { loop.execute(it) })
        }
        fun discovered() = AuraConnect.DiscoveredDevice(id, id.removeSuffix("-id"), "127.0.0.1:$port", type)
        fun close() { transport.close(); loop.shutdownNow() }
    }

    private val nodes = mutableListOf<Node>()
    @AfterTest fun tearDown() = nodes.forEach { it.close() }

    private fun pair(controller: Node, tv: Node, grant: Set<Permission>) {
        controller.connect.onConfirmSas = { _, decide -> decide(true) }
        tv.connect.onApprovePairing = { _, decide -> decide(Approval.Approve("main", grant)) }
        val done = CountDownLatch(1)
        var ok = false
        controller.connect.pairCodeless(tv.discovered()) { ok = it.isSuccess; done.countDown() }
        assertTrue(done.await(20, TimeUnit.SECONDS) && ok, "pairing")
    }

    private fun <T> wait(block: ((T) -> Unit) -> Unit): T {
        val latch = CountDownLatch(1)
        var v: Any? = null
        block { v = it; latch.countDown() }
        assertTrue(latch.await(20, TimeUnit.SECONDS), "timed out")
        @Suppress("UNCHECKED_CAST") return v as T
    }

    @Test fun phoneSteersTheTv() {
        val tv = Node("TV", AuraConnect.DeviceType.TV).also { nodes += it }
        val phone = Node("Phone", AuraConnect.DeviceType.PHONE).also { nodes += it }
        val pad = Node("Pad", AuraConnect.DeviceType.TABLET).also { nodes += it }
        val pressed = mutableListOf<String>()
        var typed = ""
        AuraRemoteTarget(tv.connect, press = { key, _ -> pressed += key; true }, type = { typed = it; true },
            showing = { "Home" }).register()
        pair(phone, tv, Permission.DEFAULT_CONTROLLER)
        pair(pad, tv, setOf(Permission.PLAYBACK_STATUS)) // may watch, not steer

        val remote = AuraRemoteControl(phone.connect)
        assertEquals(listOf("TV-id"), remote.targets().map { it.deviceId })
        val info = wait<AuraRemoteControl.Info?> { remote.hello("TV-id", it) }
        assertEquals("Home", info?.showing)
        assertTrue(info!!.text)

        assertTrue(wait<CommandResult> { remote.press("TV-id", AuraRemoteKey.DOWN, onResult = it) }.ok)
        assertTrue(wait<CommandResult> { remote.press("TV-id", AuraRemoteKey.OK, onResult = it) }.ok)
        assertTrue(wait<CommandResult> { remote.type("TV-id", "dune", it) }.ok)
        assertEquals(listOf(AuraRemoteKey.DOWN, AuraRemoteKey.OK), pressed)
        assertEquals("dune", typed)

        val refused = wait<CommandResult> { AuraRemoteControl(pad.connect).press("TV-id", AuraRemoteKey.OK, onResult = it) }
        assertFalse(refused.ok)
        assertEquals(CallError.NOT_ALLOWED, refused.error)
        assertEquals(2, pressed.size)
    }
}
