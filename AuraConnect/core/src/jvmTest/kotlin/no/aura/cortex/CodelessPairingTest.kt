package no.aura.cortex

import java.net.InetAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Two real AuraConnect devices over TCP on 127.0.0.1: one-tap (codeless) pairing with numeric comparison. */
class CodelessPairingTest {
    private class Node(val name: String, type: AuraConnect.DeviceType, policy: AuraGuard.GuardPolicy = AuraGuard.GuardPolicy()) {
        val id = "$name-id"
        val guard = AuraGuard().apply { configure(JcaGuardCrypto(), AuraGuard.InMemoryStorage(), policy) }
        val connect = AuraConnect(guard)
        private val loopThread = Executors.newSingleThreadExecutor()
        val transport = TcpTransport(0, InetAddress.getByName("127.0.0.1"), 0) { 256 * 1024 }
        val port: Int
        init {
            transport.open()
            port = transport.localEndpoint()!!.second
            connect.configure(transport, AuraConnect.DeviceIdentity(id, name, type),
                loop = no.aura.compat.Executor { loopThread.execute(it) })
        }
        fun discovered(type: AuraConnect.DeviceType) = AuraConnect.DiscoveredDevice(id, name, "127.0.0.1:$port", type)
        fun close() { transport.close(); loopThread.shutdownNow() }
    }

    private val nodes = mutableListOf<Node>()
    private fun node(name: String, type: AuraConnect.DeviceType, policy: AuraGuard.GuardPolicy = AuraGuard.GuardPolicy()) =
        Node(name, type, policy).also { nodes += it }

    @AfterTest fun tearDown() = nodes.forEach { it.close() }

    private fun pair(phone: Node, tv: Node): Result<AuraConnect.PairedDevice> {
        val done = CountDownLatch(1)
        var result: Result<AuraConnect.PairedDevice>? = null
        phone.connect.pairCodeless(tv.discovered(AuraConnect.DeviceType.TV)) { result = it; done.countDown() }
        assertTrue(done.await(20, TimeUnit.SECONDS), "pairing timed out")
        return result!!
    }

    @Test fun codelessPairingShowsSameNumberAndGivesControlBothWays() {
        val phone = node("Phone", AuraConnect.DeviceType.PHONE)
        val tv = node("TV", AuraConnect.DeviceType.TV)
        var phoneSas: String? = null
        var request: AuraConnect.PairingRequest? = null
        phone.connect.onConfirmSas = { sas, decide -> phoneSas = sas; decide(true) }
        tv.connect.onApprovePairing = { req, decide -> request = req; decide(Approval.Approve("main", Permission.DEFAULT_CONTROLLER)) }

        val paired = pair(phone, tv).getOrThrow()
        assertEquals("TV-id", paired.deviceId)
        val req = assertNotNull(request)
        assertTrue(req.codeless)
        assertEquals(6, req.sas.length)
        assertEquals(phoneSas, req.sas, "both screens must show the same check number")

        // Any-to-any: each side can call the other's playback commands.
        tv.connect.registerSimpleCommand("playback.status", Permission.PLAYBACK_STATUS) { mapOf("who" to "tv") }
        phone.connect.registerSimpleCommand("playback.status", Permission.PLAYBACK_STATUS) { mapOf("who" to "phone") }
        fun call(from: Node, to: String): CommandResult {
            val latch = CountDownLatch(1); var r: CommandResult? = null
            from.connect.call(to, "playback.status") { r = it; latch.countDown() }
            assertTrue(latch.await(20, TimeUnit.SECONDS)); return r!!
        }
        assertEquals("tv", call(phone, "TV-id").data["who"])
        assertEquals("phone", call(tv, "Phone-id").data["who"])
    }

    @Test fun showingACodeAfterACodelessAttemptAllowsManualPairing() {
        val sender = node("Mac", AuraConnect.DeviceType.DESKTOP)
        val target = node("TV", AuraConnect.DeviceType.TV)
        sender.connect.onConfirmSas = { _, decide -> decide(false) }
        assertTrue(pair(sender, target).isFailure)

        val code = target.connect.startAdvertisingAsReceiver().code
        assertTrue(code.matches(Regex("[0-9]{6}")), "expected a manual pairing code")
        sender.connect.onConfirmSas = { _, decide -> decide(true) }
        target.connect.onApprovePairing = { request, decide ->
            decide(if (!request.codeless) Approval.Approve("main", Permission.DEFAULT_CONTROLLER) else Approval.Deny)
        }
        val done = CountDownLatch(1)
        var result: Result<AuraConnect.PairedDevice>? = null
        sender.connect.pairWithDevice(target.discovered(AuraConnect.DeviceType.TV), code) {
            result = it
            done.countDown()
        }
        assertTrue(done.await(20, TimeUnit.SECONDS))
        assertEquals(target.id, result!!.getOrThrow().deviceId)
    }

    @Test fun removingAPairingNotifiesBothSidesAfterTheirDeviceIsGone() {
        val sender = node("Mac", AuraConnect.DeviceType.DESKTOP)
        val target = node("TV", AuraConnect.DeviceType.TV)
        sender.connect.onConfirmSas = { _, decide -> decide(true) }
        target.connect.onApprovePairing = { _, decide -> decide(Approval.Approve("main", Permission.DEFAULT_CONTROLLER)) }
        pair(sender, target).getOrThrow()

        val removed = CountDownLatch(2)
        var senderStillPaired = true
        var targetStillPaired = true
        sender.connect.onDeviceUnpaired = { id ->
            senderStillPaired = sender.connect.pairedDevices().any { it.deviceId == id }
            removed.countDown()
        }
        target.connect.onDeviceUnpaired = { id ->
            targetStillPaired = target.connect.pairedDevices().any { it.deviceId == id }
            removed.countDown()
        }
        sender.connect.unpair(target.id)
        assertTrue(removed.await(20, TimeUnit.SECONDS))
        assertFalse(senderStillPaired)
        assertFalse(targetStillPaired)
        assertEquals(target.id, pair(sender, target).getOrThrow().deviceId)
    }

    @Test fun mismatchedNumberOnThePhoneStopsPairing() {
        val phone = node("Phone", AuraConnect.DeviceType.PHONE)
        val tv = node("TV", AuraConnect.DeviceType.TV)
        phone.connect.onConfirmSas = { _, decide -> decide(false) }
        tv.connect.onApprovePairing = { _, decide -> decide(Approval.Approve("main", Permission.DEFAULT_CONTROLLER)) }
        assertTrue(pair(phone, tv).isFailure)
        assertTrue(tv.connect.pairedDevices().isEmpty())
        assertTrue(phone.connect.pairedDevices().isEmpty())
    }

    @Test fun declinedOnTheTvStopsPairing() {
        val phone = node("Phone", AuraConnect.DeviceType.PHONE)
        val tv = node("TV", AuraConnect.DeviceType.TV)
        phone.connect.onConfirmSas = { _, decide -> decide(true) }
        tv.connect.onApprovePairing = { _, decide -> decide(Approval.Deny) }
        assertTrue(pair(phone, tv).isFailure)
        assertTrue(tv.connect.pairedDevices().isEmpty())
    }

    @Test fun codelessCanBeTurnedOff() {
        val phone = node("Phone", AuraConnect.DeviceType.PHONE)
        val tv = node("TV", AuraConnect.DeviceType.TV, AuraGuard.GuardPolicy(allowCodelessPairing = false))
        phone.connect.onConfirmSas = { _, decide -> decide(true) }
        var asked = false
        tv.connect.onApprovePairing = { _, decide -> asked = true; decide(Approval.Approve("main", Permission.DEFAULT_CONTROLLER)) }
        assertTrue(pair(phone, tv).isFailure)
        assertFalse(asked)
    }

    @Test fun codelessRequestsAreRateLimited() {
        val tv = node("TV", AuraConnect.DeviceType.TV, AuraGuard.GuardPolicy(maxCodelessRequests = 2))
        tv.connect.onApprovePairing = { _, decide -> decide(Approval.Deny) }
        repeat(2) {
            val phone = node("Phone$it", AuraConnect.DeviceType.PHONE)
            phone.connect.onConfirmSas = { _, decide -> decide(true) }
            assertTrue(pair(phone, tv).isFailure)
        }
        var asked = false
        tv.connect.onApprovePairing = { _, decide -> asked = true; decide(Approval.Deny) }
        val third = node("Phone3", AuraConnect.DeviceType.PHONE)
        third.connect.onConfirmSas = { _, decide -> decide(true) }
        assertTrue(pair(third, tv).isFailure)
        assertFalse(asked, "a locked-out TV must not even show the approval dialog")
    }
}
