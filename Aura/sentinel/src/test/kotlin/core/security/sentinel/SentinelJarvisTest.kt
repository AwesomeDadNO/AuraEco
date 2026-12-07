package core.security.sentinel

import java.io.File
import java.security.KeyPairGenerator
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SentinelJarvisTest {

    @Test
    fun `stopped and dry run service cannot quarantine devices`() {
        val db = File.createTempFile("sentinel-switch-", ".db").apply { deleteOnExit() }
        SentinelJarvisService(db.absolutePath).use { sentinel ->
            val integration = AuraCoreSentinelIntegration(sentinel)
            val kp = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
            sentinel.onboardDevice("kill-switch", "AuraBox", kp.public)
            sentinel.processTraffic(TrafficSample("kill-switch", "AuraBox", 100, 4444, failedHandshakes = 5))
            assertFalse(sentinel.guardBridge.isQuarantined("kill-switch"))
            sentinel.start()
            integration.manualQuarantineDevice("kill-switch")
            assertFalse(sentinel.guardBridge.isQuarantined("kill-switch"))
            sentinel.stop()
            integration.setMode(ui.sentinel.SentinelMode.LIVE)
            integration.manualQuarantineDevice("kill-switch")
            assertFalse(sentinel.guardBridge.isQuarantined("kill-switch"))
        }
    }

    @Test
    fun `no external http or cloud sdks in sentinel package`() {
        val srcDir = File("src/main/kotlin/core/security/sentinel")
        val forbidden = listOf("java.net.http", "okhttp", "retrofit", "ktor.client", "https://", "http://")
        srcDir.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { file ->
            val text = file.readText().lowercase()
            forbidden.forEach { token ->
                assertFalse(text.contains(token), "Forbidden external endpoint/SDK '$token' in ${file.name}")
            }
        }
    }

    @Test
    fun `anomaly detection catches simulated port scan and MITM`() {
        val db = File.createTempFile("sentinel-test-", ".db").apply { deleteOnExit() }
        SentinelJarvisService(db.absolutePath).use { sentinel ->
            sentinel.start()
            val kp = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
            sentinel.configureMode(ui.sentinel.SentinelMode.LIVE)
            sentinel.onboardDevice("dev-box-1", "AuraBox", kp.public)

            repeat(3) {
                val ok = sentinel.processTraffic(TrafficSample("dev-box-1", "AuraBox", 1_000_000L, 8443, 0))
                assertFalse(ok.isThreat)
            }

            // Simulate port scan across 5 ports + MITM failed handshakes
            listOf(22, 23, 445, 3389, 5900).forEach { port ->
                sentinel.networkShield.inspectPortAccess("dev-box-1", port)
            }
            val mitm = sentinel.processTraffic(TrafficSample("dev-box-1", "AuraBox", 25_000_000L, 4444, failedHandshakes = 5))
            assertTrue(mitm.isThreat)
            assertTrue(sentinel.guardBridge.isQuarantined("dev-box-1"))
        }
    }

    @Test
    fun `instant key revocation in AuraGuard isolates device and closes active socket`() {
        val bridge = AuraGuardBridge()
        val kp = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
        val cert = bridge.registerDevice("dev-amp-1", "AuraAmp", kp.public)
        assertTrue(bridge.verifyCertificate(cert))
        assertTrue(bridge.hasActiveSession("dev-amp-1"))

        val s1 = bridge.rotateSessionKey("dev-amp-1", "test-rekey")
        assertEquals(2L, s1.epoch)
        assertEquals(32, s1.sessionKey.encoded.size)

        val payload = "auraguard-hybrid-pqc-check".toByteArray()
        val sig = bridge.signLocalPayload(payload)
        assertEquals(3373, sig.size)
        assertFalse(bridge.verifyLocalPayload(payload, ByteArray(128)))
        assertFalse(bridge.verifyLocalPayload("tampered".toByteArray(), sig))
        val corrupt = sig.copyOf().apply { this[64] = (this[64].toInt() xor 1).toByte() }
        assertFalse(bridge.verifyLocalPayload(payload, corrupt))
        assertTrue(bridge.verifyLocalPayload(payload, sig))

        val server = java.net.ServerSocket(0)
        val client = java.net.Socket("127.0.0.1", server.localPort)
        bridge.registerTransport("dev-amp-1", client)

        bridge.revokeAndIsolate("dev-amp-1", "compromised_key")
        assertTrue(client.isClosed)
        server.close()

        assertTrue(bridge.isQuarantined("dev-amp-1"))
        assertFalse(bridge.hasActiveSession("dev-amp-1"))
        assertFalse(bridge.verifyCertificate(cert))
        assertEquals(DeviceTrustState.QUARANTINED, bridge.trustState("dev-amp-1"))
    }

    @Test
    fun `self patch auto-rolls back when health check fails`() = kotlinx.coroutines.test.runTest {
        val bridge = AuraGuardBridge()
        val cfgFile = File.createTempFile("auracore-test-cfg-", ".properties").apply {
            deleteOnExit()
            writeText("tls.min=1.3\npqc.enabled=true\ncipher.suite=chacha20\n")
        }
        var healthy = false
        val pipeline = SelfPatchingPipeline(
            guardBridge = bridge,
            configFile = cfgFile,
            healthCheck = { healthy }
        )

        val results = pipeline.runAuditAndPatchAsync(
            listOf(SecurityFinding("F-01", "Tighten cipher", "cipher.suite", "broken-experimental")),
            watchdogWindowMs = 50L
        )
        assertEquals(1, results.size)
        assertTrue(results.first().rolledBack)
        assertFalse(results.first().applied)
        assertTrue(results.first().snapshotSha256.isNotEmpty())
        assertEquals("chacha20", pipeline.currentConfig()["cipher.suite"])

        healthy = true
        val okResults = pipeline.runAuditAndPatchAsync(
            listOf(SecurityFinding("F-02", "Enable strict PQC", "cipher.suite", "x25519-mlkem768")),
            watchdogWindowMs = 50L
        )
        assertTrue(okResults.first().applied)
        assertFalse(okResults.first().rolledBack)
        assertEquals("x25519-mlkem768", pipeline.currentConfig()["cipher.suite"])
    }

    @Test
    fun `adguard dns blocks malware, qos throttles backup, and os firewall quarantines`() {
        val db = File.createTempFile("sentinel-step4-", ".db").apply { deleteOnExit() }
        val bridge = AuraGuardBridge()
        val store = BehavioralBaselineStore(db.absolutePath, bridge)
        val dns = LocalAdGuardDnsEngine(bridge, store)

        val blockedCalls = mutableListOf<String>()
        val qosCalls = mutableListOf<Triple<String, QoSPriority, Boolean>>()
        val fakeBackend = object : PlatformNetworkBackend {
            override fun blockDevice(deviceId: String, ipAddress: String, port: Int?): Boolean {
                blockedCalls.add("$deviceId@$ipAddress")
                return true
            }
            override fun unblockDevice(deviceId: String): Boolean = true
            override fun applyQoS(deviceId: String, priority: QoSPriority, throttleBackup: Boolean): Boolean {
                qosCalls.add(Triple(deviceId, priority, throttleBackup))
                return true
            }
            override fun configureLocalDns(listenPort: Int): Boolean = true
        }

        val shield = NetworkOptimizerAndShield(bridge, fakeBackend, dns)
        shield.registerDeviceIp("dev-backup", "192.168.1.50")
        shield.registerDeviceIp("dev-box", "192.168.1.51")

        // (a) AdGuard DNS blocks malware domain and feeds BehavioralBaselineStore
        assertFalse(shield.inspectDnsQuery("dev-box", "malware.c2.local"))
        assertTrue(shield.inspectDnsQuery("dev-box", "aurasystems.local"))
        assertEquals(1, store.recentAnomalyCount())

        // (b) Backup starts, then AuraBox streams -> backup gets throttled
        assertEquals(QoSPriority.BACKGROUND_BACKUP, shield.assignQoS("dev-backup", "AuraCoreBackup"))
        assertFalse(shield.backupThrottled)
        assertEquals(QoSPriority.VIDEO_STREAM, shield.assignQoS("dev-box", "AuraBox"))
        assertTrue(shield.backupThrottled)
        assertTrue(qosCalls.any { it.first == "dev-backup" && it.third })

        // (c) OS firewall quarantine + DryRunCommandExecutor verification
        shield.quarantineOnNetwork("dev-backup", "ransomware_behavior", 445)
        assertTrue(bridge.isQuarantined("dev-backup"))
        assertEquals(listOf("dev-backup@192.168.1.50"), blockedCalls)

        val dryRun = DryRunCommandExecutor()
        assertTrue(WindowsNetworkBackend(dryRun).blockDevice("d1", "10.0.0.5", 445))
        assertTrue(LinuxNetworkBackend(dryRun).blockDevice("d1", "10.0.0.5", 445))
        assertTrue(MacOsNetworkBackend(dryRun).blockDevice("d1", "10.0.0.5", 445))
        assertTrue(dryRun.executedCommands.any { it.contains("netsh") })
        assertTrue(dryRun.executedCommands.any { it.contains("nft") })
        assertTrue(dryRun.executedCommands.any { it.contains("pfctl") })

        store.close()
    }

    @Test
    fun `auraconnect pairing attests device and dashboard supports manual quarantine`() {
        val db = File.createTempFile("sentinel-integ-", ".db").apply { deleteOnExit() }
        val fakeBackend = object : PlatformNetworkBackend {
            override fun blockDevice(deviceId: String, ipAddress: String, port: Int?): Boolean = true
            override fun unblockDevice(deviceId: String): Boolean = true
            override fun applyQoS(deviceId: String, priority: QoSPriority, throttleBackup: Boolean): Boolean = true
            override fun configureLocalDns(listenPort: Int): Boolean = true
        }
        val bridge = AuraGuardBridge()
        val shield = NetworkOptimizerAndShield(bridge, fakeBackend)
        SentinelJarvisService(db.absolutePath, guardBridge = bridge, networkShield = shield).use { sentinel ->
            sentinel.start()
            val integration = AuraCoreSentinelIntegration(sentinel)
            val kp = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()

            integration.onAuraConnectPaired("speaker-livingroom", "AuraSpeaker", "192.168.1.88", kp.public)
            assertEquals(1, integration.dashboardState.value.protectedDevices)
            assertFalse(integration.dashboardState.value.backupThrottled)

            integration.setMode(ui.sentinel.SentinelMode.LIVE)
            integration.manualQuarantineDevice("speaker-livingroom", "user_clicked_quarantine")
            assertEquals(0, integration.dashboardState.value.protectedDevices)
            assertEquals(1, integration.dashboardState.value.quarantinedDevices)
        }
    }

    @Test
    fun `jarvis ui page, toggle, mode switch, and local security report work offline`() {
        val db = File.createTempFile("sentinel-ui-", ".db").apply { deleteOnExit() }
        val fakeBackend = object : PlatformNetworkBackend {
            override fun blockDevice(deviceId: String, ipAddress: String, port: Int?): Boolean = true
            override fun unblockDevice(deviceId: String): Boolean = true
            override fun applyQoS(deviceId: String, priority: QoSPriority, throttleBackup: Boolean): Boolean = true
            override fun configureLocalDns(listenPort: Int): Boolean = true
        }
        val bridge = AuraGuardBridge()
        val shield = NetworkOptimizerAndShield(bridge, fakeBackend)
        SentinelJarvisService(db.absolutePath, guardBridge = bridge, networkShield = shield).use { sentinel ->
            val integration = AuraCoreSentinelIntegration(sentinel)
            assertEquals(ui.sentinel.SentinelNavBadge.OFF, integration.dashboardState.value.navItem().badge)

            integration.toggleService(true)
            integration.setMode(ui.sentinel.SentinelMode.LIVE)
            assertTrue(integration.dashboardState.value.serviceRunning)
            assertEquals(ui.sentinel.SentinelNavBadge.GREEN, integration.dashboardState.value.navItem().badge)

            val kp = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
            integration.onAuraConnectPaired("amp-desk", "AuraAmp", "192.168.1.90", kp.public, 1_500_000L)

            val report = integration.generateSecurityReport(24)
            assertTrue(report.toMarkdown().contains("Sentinel Jarvis Security Report (24h)"))
            assertTrue(report.toJson().contains("\"windowHours\":24"))

            val html = ui.sentinel.SentinelJarvisPage.renderHtml(integration.dashboardState.value)
            assertTrue(html.contains("#0B0D12"))
            assertTrue(html.contains("#FF7A00"))
            assertTrue(html.contains("Sentinel Jarvis: AKTIV"))
            assertTrue(html.contains("amp-desk (AuraAmp)"))

            integration.toggleService(false)
            assertFalse(integration.dashboardState.value.serviceRunning)
            assertEquals(ui.sentinel.SentinelNavBadge.OFF, integration.dashboardState.value.navItem().badge)
        }
    }
}
