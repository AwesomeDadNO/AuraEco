package com.aura.amp.repository

import android.content.Context
import android.util.Base64
import com.aura.amp.data.UserPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.Socket
import java.net.URL
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.Certificate
import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509ExtendedTrustManager
import javax.net.ssl.X509TrustManager

/**
 * HTTPS to AuraCore on the home network. AuraCore has its own certificate (not from a certificate authority), so
 * AuraAmp remembers AuraCore's key (its "pin", base64 SHA-256 of the public key) when pairing and from then on trusts
 * a certificate holding that key, on any address: only that AuraCore has the private key. Every other site is checked
 * the normal way. Calls carrying the device token go over HTTPS; music and cover links (signed, no token) stay on the
 * plain address, because Chromecast and other receivers cannot check AuraCore's key.
 */
object AuraCoreTls {
    @Volatile private var pins: Set<String> = emptySet()
    @Volatile private var loaded = false
    @Volatile private var upgradeTried = false

    private val system: X509TrustManager by lazy {
        TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(null as KeyStore?) }
            .trustManagers.first { it is X509TrustManager } as X509TrustManager
    }

    fun pinOf(cert: Certificate): String =
        Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(cert.publicKey.encoded), Base64.NO_WRAP)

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
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = system.checkClientTrusted(chain, authType)
        override fun getAcceptedIssuers(): Array<X509Certificate> = system.acceptedIssuers
    }

    private var installed = false

    @Synchronized
    fun trust(pin: String) {
        if (pin !in pins) pins = pins + pin
        if (installed) return
        installed = true
        val context = SSLContext.getInstance("TLS").apply { init(null, arrayOf(manager), null) }
        val usual = HttpsURLConnection.getDefaultHostnameVerifier()
        HttpsURLConnection.setDefaultSSLSocketFactory(context.socketFactory)
        HttpsURLConnection.setDefaultHostnameVerifier(HostnameVerifier { host, session ->
            runCatching { pinned(session.peerCertificates) }.getOrDefault(false) || usual.verify(host, session)
        })
    }

    /** Trusts the key saved with the pairing; called whenever the AuraCore address is read. */
    fun load(context: Context) {
        if (loaded) return
        loaded = true
        UserPreferences.getAuraCorePin(context).takeIf { it.isNotBlank() }?.let(::trust)
    }

    private fun validPin(pin: String) = pin.length == 44 && pin.endsWith("=") &&
        pin.all { it.isLetterOrDigit() || it == '+' || it == '/' || it == '=' }

    class Encrypted(val url: String, val pin: String, val serverId: String)

    /**
     * Asks AuraCore (at its plain address) for its encrypted port and key. null: no HTTPS on that server, or the
     * address is already https.
     */
    suspend fun encryptedTwin(plainUrl: String): Encrypted? = withContext(Dispatchers.IO) {
        val clean = plainUrl.trim().trimEnd('/')
        if (!clean.startsWith("http://")) return@withContext null
        runCatching {
            val conn = (URL("$clean/api/v1/link/info").openConnection() as HttpURLConnection).apply {
                connectTimeout = 4000; readTimeout = 4000; instanceFollowRedirects = false
                setRequestProperty("Accept", "application/json")
            }
            try {
                if (conn.responseCode !in 200..299) return@runCatching null
                val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
                val tls = json.optJSONObject("tls") ?: return@runCatching null
                val pin = tls.optString("pin").takeIf(::validPin) ?: return@runCatching null
                val port = tls.optInt("port").takeIf { it in 1..65535 } ?: return@runCatching null
                val host = URL(clean).host ?: return@runCatching null
                val literal = if (':' in host && !host.startsWith("[")) "[$host]" else host
                Encrypted("https://$literal:$port", pin, json.optString("server_id"))
            } finally { conn.disconnect() }
        }.getOrNull()
    }

    /**
     * A pairing from before AuraCore had HTTPS: once per start, see whether the server has an encrypted port now,
     * check that the device token works there, and move the pairing over to it with the key it holds.
     */
    suspend fun upgrade(context: Context) {
        if (upgradeTried) return
        upgradeTried = true
        val url = UserPreferences.getAuraCoreServerUrl(context)
        val token = UserPreferences.getAuraCoreAccessToken(context)
        if (url.isBlank() || token.isBlank() || UserPreferences.getAuraCorePin(context).isNotBlank()) return
        val twin = encryptedTwin(url) ?: return
        val serverId = UserPreferences.getAuraCoreServerId(context)
        if (serverId.isNotBlank() && twin.serverId.isNotBlank() && twin.serverId != serverId) return
        trust(twin.pin)
        val works = withContext(Dispatchers.IO) {
            runCatching {
                val conn = (URL("${twin.url}/api/v1/link/me").openConnection() as HttpURLConnection).apply {
                    connectTimeout = 4000; readTimeout = 4000; instanceFollowRedirects = false
                    setRequestProperty("Authorization", "Bearer $token")
                }
                try { conn.responseCode in 200..299 } finally { conn.disconnect() }
            }.getOrDefault(false)
        }
        if (works) UserPreferences.setAuraCoreEncrypted(context, twin.url, url, twin.pin)
    }

    /** The plain address for music and cover links, given the address calls go to. */
    fun mediaBase(context: Context, base: String): String =
        UserPreferences.getAuraCorePlainUrl(context).takeIf { it.isNotBlank() && base.startsWith("https://") } ?: base
}
