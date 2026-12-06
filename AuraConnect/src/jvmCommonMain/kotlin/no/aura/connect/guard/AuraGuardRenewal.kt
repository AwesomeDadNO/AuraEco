package no.aura.connect.guard

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.concurrent.TimeUnit

/** Refreshes enrolled public certificates without replacing the device key. */
class AuraGuardRenewal {
    private val lock = Mutex()
    private var retryKey: String? = null
    private var retryAfter = 0L

    suspend fun current(
        endpoint: AuraGuardEndpoint,
        base: String,
        token: String,
        storageKey: String,
        load: () -> Map<String, Any?>?,
        save: (Map<String, Any?>, Map<String, Any?>) -> Boolean,
    ): Map<String, Any?>? {
        val first = load() ?: return null
        val firstExpiry = expiration(first) ?: return null
        if (firstExpiry - System.currentTimeMillis() > TimeUnit.HOURS.toMillis(6)) return first
        return lock.withLock {
            val current = load() ?: return@withLock null
            val expiry = expiration(current) ?: return@withLock null
            val remaining = expiry - System.currentTimeMillis()
            if (remaining <= 0) return@withLock null
            if (remaining > TimeUnit.HOURS.toMillis(6)) return@withLock current
            if (retryKey == storageKey && System.nanoTime() - retryAfter < 0) return@withLock current

            val port = AuraGuardEndpoint.port(current["Port"]) ?: return@withLock null
            val reply = endpoint.exchange(base, port, current + mapOf("Operation" to "renew", "Token" to token))
            val certificate = reply?.get("certificate") as? String
            if (certificate != null) {
                val renewed = current + ("DeviceCertificate" to certificate)
                if (save(current, renewed)) {
                    retryKey = null
                    return@withLock renewed
                }
            }

            retryKey = storageKey
            retryAfter = System.nanoTime() + TimeUnit.MINUTES.toNanos(1)
            load()?.takeIf { (expiration(it) ?: 0) > System.currentTimeMillis() }
        }
    }

    private fun expiration(identity: Map<String, Any?>): Long? {
        val encoded = identity["DeviceCertificate"] as? String ?: return null
        return runCatching {
            val der = Base64.getDecoder().decode(encoded)
            val certificate = CertificateFactory.getInstance("X.509").generateCertificate(der.inputStream())
            (certificate as X509Certificate).notAfter.time
        }.getOrNull()
    }
}
