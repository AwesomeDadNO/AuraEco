package core.security.sentinel

import ui.sentinel.SentinelMode
import ui.sentinel.SentinelJarvisPage
import java.security.KeyFactory
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.spec.SecretKeySpec

// Private inherited stdin/stdout only. No port, HTTP server, cloud client or bearer token.
fun main() {
    val input = System.`in`.bufferedReader()
    var service: SentinelJarvisService? = null
    var integration: AuraCoreSentinelIntegration? = null
    var events = 0L
    var lastEvent = ""
    fun decode(value: String) = String(Base64.getDecoder().decode(value), Charsets.UTF_8)
    fun quote(value: String): String = buildString {
        append('"')
        value.forEach { c -> when (c) {
            '"' -> append("\\\""); '\\' -> append("\\\\"); '\n' -> append("\\n"); '\r' -> append("\\r"); '\t' -> append("\\t")
            else -> if (c.code < 32) append("\\u%04x".format(c.code)) else append(c)
        } }
        append('"')
    }
    try {
        while (true) {
            val line = input.readLine() ?: break
            if (line.length > 200_000) break
            try {
                val parts = line.split('\t')
                val args = parts.drop(1).map(::decode)
                when (parts[0]) {
                    "INIT" -> {
                        check(service == null && args.size == 2)
                        val key = Base64.getDecoder().decode(args[0])
                        require(key.size == 32)
                        val bridge = AuraGuardBridge()
                        val memory = BehavioralBaselineStore(args[1], bridge, SecretKeySpec(key, "AES"))
                        key.fill(0)
                        service = SentinelJarvisService(args[1], bridge, memory)
                        integration = AuraCoreSentinelIntegration(service)
                        integration.toggleService(true)
                    }
                    "STATUS" -> check(args.isEmpty())
                    "ENABLE" -> {
                        require(args.size == 1 && args[0] in listOf("true", "false"))
                        checkNotNull(integration).toggleService(args[0] == "true")
                    }
                    "MODE" -> { require(args.size == 1); checkNotNull(integration).setMode(SentinelMode.valueOf(args[0])) }
                    "PAIR" -> {
                        require(args.size == 4)
                        val sentinel = checkNotNull(service)
                        if (sentinel.running) {
                            require(args[0].matches(Regex("[A-Za-z0-9._-]{1,128}")))
                            require(args[1].matches(Regex("[A-Za-z0-9._-]{1,64}")))
                            require(args[2].matches(Regex("[0-9a-fA-F:.]{1,64}")))
                            val encoded = Base64.getDecoder().decode(args[3])
                            require(encoded.size <= 2048)
                            val publicKey = listOf("EC", "Ed25519").firstNotNullOfOrNull { algorithm ->
                                runCatching { KeyFactory.getInstance(algorithm).generatePublic(X509EncodedKeySpec(encoded)) }.getOrNull()
                            } ?: error("Unsupported enrolled identity")
                            checkNotNull(integration).onAuraConnectPaired(args[0], args[1], args[2], publicKey)
                        }
                    }
                    "EVENT" -> {
                        require(args.size == 3)
                        val sentinel = checkNotNull(service)
                        if (sentinel.running) {
                            events++
                            lastEvent = args[0].take(128)
                            // Unauthenticated source addresses are observations, never trusted device identities.
                            sentinel.baselineStore.recordAndScore(TrafficSample(
                                "source-" + java.security.MessageDigest.getInstance("SHA-256").digest(args[1].toByteArray()).take(12).joinToString("") { "%02x".format(it) },
                                "AuraGuard", 0, 0,
                                failedHandshakes = if (args[0].contains("locked") || args[0].contains("quarantin")) 3 else 0,
                            ))
                        }
                    }
                    else -> error("Unknown command")
                }
                val current = checkNotNull(integration)
                current.refreshDashboard()
                val state = current.dashboardState.value
                println("{\"running\":${state.serviceRunning},\"mode\":${quote(state.mode.name)},\"protected_devices\":${state.protectedDevices},\"quarantined_devices\":${state.quarantinedDevices},\"blocked_threats\":${state.blockedThreats},\"event_count\":$events,\"last_event\":${quote(lastEvent)},\"page\":${quote(SentinelJarvisPage.renderHtml(state))}}")
                System.out.flush()
            } catch (_: Exception) {
                println("{\"error\":\"Jarvis rejected the request\"}")
                System.out.flush()
            }
        }
    } finally { service?.close() }
}
