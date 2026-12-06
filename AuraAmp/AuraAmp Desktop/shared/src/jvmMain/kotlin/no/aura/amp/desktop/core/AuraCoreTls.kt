package no.aura.amp.desktop.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest
import java.security.cert.Certificate
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Base64
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.X509TrustManager

/**
 * Desktop port of AuraAmp Android's AuraCoreTls:
 * HTTPS public-key SHA-256 pinning for AuraCore on the home network / Tailscale.
 * Calls carrying the device token go over pinned HTTPS; signed media/cover links use [mediaBase]
 * so receivers (and libVLC/Coil) can fetch them seamlessly.
 */
object AuraCoreTls {
    fun pinOf(cert: Certificate): String = Base64.getEncoder().encodeToString(
        MessageDigest.getInstance("SHA-256").digest(cert.publicKey.encoded)
    )

    internal fun sameOrigin(first: URI, second: URI): Boolean =
        first.userInfo == null && second.userInfo == null && first.host != null && second.host != null &&
            first.scheme.equals(second.scheme, ignoreCase = true) && first.host.equals(second.host, ignoreCase = true) &&
            effectivePort(first) == effectivePort(second)

    private fun effectivePort(uri: URI): Int =
        if (uri.port != -1) uri.port else if (uri.scheme.equals("https", ignoreCase = true)) 443 else 80

    fun openProtected(uri: URI, pin: String?): HttpsURLConnection {
        require(uri.scheme.equals("https", ignoreCase = true) && uri.host != null && uri.userInfo == null) {
            "AuraCore credentials require HTTPS. Pair again with a secure AuraCore address."
        }
        return (uri.toURL().openConnection() as HttpsURLConnection).apply {
            instanceFollowRedirects = false
            if (!pin.isNullOrBlank()) {
                require(validPin(pin)) { "Invalid AuraCore certificate fingerprint." }
                sslSocketFactory = pinnedFactory(pin)
                hostnameVerifier = HostnameVerifier { host, session ->
                    host.equals(uri.host, ignoreCase = true) &&
                        runCatching { pinOf(session.peerCertificates.first()) == pin }.getOrDefault(false)
                }
            }
        }
    }

    @Volatile private var cachedFactory: Pair<String, SSLSocketFactory>? = null

    @Synchronized
    private fun pinnedFactory(pin: String): SSLSocketFactory {
        cachedFactory?.takeIf { it.first == pin }?.let { return it.second }
        val manager = object : X509TrustManager {
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                val leaf = chain.firstOrNull() ?: throw CertificateException("Missing AuraCore certificate.")
                leaf.checkValidity()
                if (pinOf(leaf) != pin) throw CertificateException("AuraCore certificate fingerprint mismatch.")
            }

            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {
                throw CertificateException("Client certificate validation is unavailable.")
            }

            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val factory = SSLContext.getInstance("TLS").apply { init(null, arrayOf(manager), null) }.socketFactory
        cachedFactory = pin to factory
        return factory
    }

    fun validPin(pin: String): Boolean =
        pin.length == 44 && pin.endsWith("=") && pin.all { it.isLetterOrDigit() || it == '+' || it == '/' || it == '=' }

    data class Encrypted(val url: String, val pin: String, val serverId: String)

    /**
     * Asks AuraCore (at its plain HTTP address) for its encrypted port and public-key pin.
     */
    suspend fun encryptedTwin(plainUrl: String): Encrypted? = withContext(Dispatchers.IO) {
        val clean = plainUrl.trim().trimEnd('/')
        if (!clean.startsWith("http://")) return@withContext null
        runCatching {
            val conn = (URI("$clean/api/v1/link/info").toURL().openConnection() as HttpURLConnection).apply {
                connectTimeout = 4_000
                readTimeout = 4_000
                instanceFollowRedirects = false
                setRequestProperty("Accept", "application/json")
            }
            try {
                if (conn.responseCode !in 200..299) return@runCatching null
                val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
                val tls = json.optJSONObject("tls") ?: return@runCatching null
                val pin = tls.optString("pin").takeIf(::validPin) ?: return@runCatching null
                val port = tls.optInt("port").takeIf { it in 1..65535 } ?: return@runCatching null
                val host = URI(clean).host ?: return@runCatching null
                val literal = if (':' in host && !host.startsWith("[")) "[$host]" else host
                Encrypted("https://$literal:$port", pin, json.optString("server_id"))
            } finally {
                conn.disconnect()
            }
        }.getOrNull()
    }

    fun mediaBase(plainUrl: String?, base: String): String =
        plainUrl?.takeIf { it.isNotBlank() && base.startsWith("https://") } ?: base

    internal const val KEY_SERVER_URL = "auracore.url"
    internal const val KEY_PLAIN_URL = "auracore.plainUrl"
    internal const val KEY_ACCESS_TOKEN = "auracore.token"
    internal const val KEY_SERVER_ID = "auracore.serverId"
    internal const val KEY_SERVER_NAME = "auracore.serverName"
    internal const val KEY_TLS_PIN = "auracore.tlsPin"
}
