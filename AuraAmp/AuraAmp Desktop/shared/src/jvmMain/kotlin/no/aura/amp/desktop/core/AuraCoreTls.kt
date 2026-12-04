package no.aura.amp.desktop.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import no.aura.connect.storage.SecureStorage
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.Socket
import java.net.URI
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.Certificate
import java.security.cert.X509Certificate
import java.util.Base64
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509ExtendedTrustManager
import javax.net.ssl.X509TrustManager

/**
 * Desktop port of AuraAmp Android's AuraCoreTls:
 * HTTPS public-key SHA-256 pinning for AuraCore on the home network / Tailscale.
 * Calls carrying the device token go over pinned HTTPS; signed media/cover links use [mediaBase]
 * so receivers (and libVLC/Coil) can fetch them seamlessly.
 */
object AuraCoreTls {
    @Volatile private var pins: Set<String> = emptySet()
    @Volatile private var installed = false
    @Volatile private var upgradeTried = false
    @Volatile private var cachedSslContext: SSLContext? = null
    @Volatile private var cachedHostnameVerifier: HostnameVerifier? = null

    private val system: X509TrustManager by lazy {
        TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
            init(null as KeyStore?)
        }.trustManagers.first { it is X509TrustManager } as X509TrustManager
    }

    fun pinOf(cert: Certificate): String =
        Base64.getEncoder().encodeToString(
            MessageDigest.getInstance("SHA-256").digest(cert.publicKey.encoded)
        )

    private fun pinned(chain: Array<out Certificate>?): Boolean =
        chain?.firstOrNull()?.let { runCatching { pinOf(it) in pins }.getOrDefault(false) } == true

    private val manager = object : X509ExtendedTrustManager() {
        private val ext get() = system as? X509ExtendedTrustManager
        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String, socket: Socket?) {
            if (pinned(chain)) return
            ext?.checkServerTrusted(chain, authType, socket) ?: system.checkServerTrusted(chain, authType)
        }

        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String, engine: SSLEngine?) {
            if (pinned(chain)) return
            ext?.checkServerTrusted(chain, authType, engine) ?: system.checkServerTrusted(chain, authType)
        }

        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
            if (!pinned(chain)) system.checkServerTrusted(chain, authType)
        }

        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String, socket: Socket?) =
            ext?.checkClientTrusted(chain, authType, socket) ?: system.checkClientTrusted(chain, authType)

        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String, engine: SSLEngine?) =
            ext?.checkClientTrusted(chain, authType, engine) ?: system.checkClientTrusted(chain, authType)

        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) =
            system.checkClientTrusted(chain, authType)

        override fun getAcceptedIssuers(): Array<X509Certificate> = system.acceptedIssuers
    }

    @Synchronized
    fun trust(pin: String) {
        if (pin.isBlank()) return
        if (pin !in pins) pins = pins + pin
        if (installed) return
        installed = true
        val context = SSLContext.getInstance("TLS").apply { init(null, arrayOf(manager), null) }
        val usual = HttpsURLConnection.getDefaultHostnameVerifier()
        val verifier = HostnameVerifier { host, session ->
            runCatching { pinned(session.peerCertificates) }.getOrDefault(false) || usual.verify(host, session)
        }
        cachedSslContext = context
        cachedHostnameVerifier = verifier
        HttpsURLConnection.setDefaultSSLSocketFactory(context.socketFactory)
        HttpsURLConnection.setDefaultHostnameVerifier(verifier)
    }

    /**
     * Explicitly applies our pinned SSLSocketFactory & HostnameVerifier to an individual [HttpURLConnection].
     * Essential on Android TV / Conscrypt where per-connection factories may otherwise bypass static defaults.
     */
    fun applyTo(conn: HttpURLConnection) {
        if (conn !is HttpsURLConnection) return
        val ctx = cachedSslContext
        val hv = cachedHostnameVerifier
        if (ctx != null) conn.sslSocketFactory = ctx.socketFactory
        if (hv != null) conn.hostnameVerifier = hv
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

    /**
     * Upgrades an existing plain HTTP pairing to pinned HTTPS if the AuraCore server now exposes TLS.
     */
    suspend fun upgrade(vault: SecureStorage) {
        if (upgradeTried) return
        upgradeTried = true
        val url = vault.get(KEY_SERVER_URL).orEmpty()
        val token = vault.get(KEY_ACCESS_TOKEN).orEmpty()
        if (url.isBlank() || token.isBlank() || !vault.get(KEY_TLS_PIN).isNullOrBlank()) return
        val twin = encryptedTwin(url) ?: return
        val serverId = vault.get(KEY_SERVER_ID).orEmpty()
        if (serverId.isNotBlank() && twin.serverId.isNotBlank() && twin.serverId != serverId) return
        trust(twin.pin)
        val works = withContext(Dispatchers.IO) {
            runCatching {
                val conn = (URI("${twin.url}/api/v1/link/me").toURL().openConnection() as HttpURLConnection).apply {
                    applyTo(this)
                    connectTimeout = 4_000
                    readTimeout = 4_000
                    instanceFollowRedirects = false
                    setRequestProperty("Authorization", "Bearer $token")
                }
                try {
                    conn.responseCode in 200..299
                } finally {
                    conn.disconnect()
                }
            }.getOrDefault(false)
        }
        if (works) {
            vault.put(KEY_SERVER_URL, twin.url)
            vault.put(KEY_PLAIN_URL, url)
            vault.put(KEY_TLS_PIN, twin.pin)
        }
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
