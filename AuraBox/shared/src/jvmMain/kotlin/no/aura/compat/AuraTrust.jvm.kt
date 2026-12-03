package no.aura.compat

import java.net.InetSocketAddress
import java.net.Socket
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.Certificate
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509ExtendedTrustManager
import javax.net.ssl.X509TrustManager
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

internal actual val platformCanPin: Boolean = true

/** The JVM side of [AuraTrust]: the system's trust, plus AuraCore's pinned keys. */
internal object JvmAuraTrust {
    private val system: X509TrustManager by lazy {
        TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(null as KeyStore?) }
            .trustManagers.first { it is X509TrustManager } as X509TrustManager
    }

    @OptIn(ExperimentalEncodingApi::class)
    fun pinOf(cert: Certificate): String =
        Base64.Default.encode(MessageDigest.getInstance("SHA-256").digest(cert.publicKey.encoded))

    private fun checkPinned(chain: Array<out Certificate>?, host: String?, port: Int): Boolean {
        val expected = AuraTrust.pin(host, port) ?: return false
        val cert = chain?.firstOrNull() as? X509Certificate ?: throw CertificateException("Missing AuraCore certificate")
        cert.checkValidity()
        if (pinOf(cert) != expected) throw CertificateException("Unexpected AuraCore certificate")
        return true
    }

    val manager: X509ExtendedTrustManager = object : X509ExtendedTrustManager() {
        private val ext get() = system as? X509ExtendedTrustManager
        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String, socket: Socket?) {
            val session = (socket as? SSLSocket)?.handshakeSession
            val remote = socket?.remoteSocketAddress as? InetSocketAddress
            if (checkPinned(chain, session?.peerHost ?: remote?.hostString, session?.peerPort ?: remote?.port ?: -1)) return
            ext?.checkServerTrusted(chain, authType, socket) ?: system.checkServerTrusted(chain, authType)
        }
        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String, engine: SSLEngine?) {
            if (checkPinned(chain, engine?.peerHost, engine?.peerPort ?: -1)) return
            ext?.checkServerTrusted(chain, authType, engine) ?: system.checkServerTrusted(chain, authType)
        }
        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) =
            system.checkServerTrusted(chain, authType)
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String, socket: Socket?) =
            ext?.checkClientTrusted(chain, authType, socket) ?: system.checkClientTrusted(chain, authType)
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String, engine: SSLEngine?) =
            ext?.checkClientTrusted(chain, authType, engine) ?: system.checkClientTrusted(chain, authType)
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = system.checkClientTrusted(chain, authType)
        override fun getAcceptedIssuers(): Array<X509Certificate> = system.acceptedIssuers
    }

    val context: SSLContext by lazy { SSLContext.getInstance("TLS").apply { init(null, arrayOf(manager), null) } }

    /** The usual host name check, except for AuraCore's own key. */
    fun verifier(usual: HostnameVerifier) = HostnameVerifier { host, session ->
        if (AuraTrust.pin(host, session.peerPort) == null) usual.verify(host, session)
        else runCatching { checkPinned(session.peerCertificates, host, session.peerPort) }.getOrDefault(false)
    }

    private val installed = AtomicBoolean(false)
    fun install() {
        if (!installed.compareAndSet(false, true)) return
        HttpsURLConnection.setDefaultSSLSocketFactory(context.socketFactory)
        HttpsURLConnection.setDefaultHostnameVerifier(verifier(HttpsURLConnection.getDefaultHostnameVerifier()))
    }
}

internal actual fun installPlatformTrust() = JvmAuraTrust.install()
