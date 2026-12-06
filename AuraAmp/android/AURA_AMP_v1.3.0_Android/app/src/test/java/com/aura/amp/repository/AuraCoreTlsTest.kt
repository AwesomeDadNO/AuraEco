package com.aura.amp.repository

import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsServer
import java.io.File
import java.net.InetSocketAddress
import java.net.URL
import java.security.KeyStore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.HttpsURLConnection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AuraCoreTlsTest {
    @Test
    fun refusesCleartextAndEmbeddedCredentials() {
        for (address in listOf("http://127.0.0.1:8989/api/v1/link/me", "https://user@localhost/api/v1/link/me")) {
            assertThrows(IllegalArgumentException::class.java) {
                AuraCoreTls.openProtected(URL(address))
            }
            assertThrows(IllegalArgumentException::class.java) {
                AuraCoreTls.openPairing(URL(address), null)
            }
        }
    }

    @Test
    fun isolatesPinnedTrustAndDisablesRedirects() {
        val defaultFactory = HttpsURLConnection.getDefaultSSLSocketFactory()
        val defaultVerifier = HttpsURLConnection.getDefaultHostnameVerifier()
        val connection = AuraCoreTls.openPairing(URL("https://localhost:8989/api/link/claim"), "A".repeat(43) + "=")
        val authenticated = AuraCoreTls.openProtected(URL("https://localhost:8989/api/v1/link/me"))
        try {
            assertFalse(connection.instanceFollowRedirects)
            assertFalse(authenticated.instanceFollowRedirects)
            assertNotSame(defaultFactory, connection.sslSocketFactory)
            assertSame(defaultFactory, HttpsURLConnection.getDefaultSSLSocketFactory())
            assertSame(defaultVerifier, HttpsURLConnection.getDefaultHostnameVerifier())
        } finally {
            connection.disconnect()
            authenticated.disconnect()
        }
    }
    @get:Rule
    val temporaryDirectory = TemporaryFolder()

    @Test
    fun wrongPinFailsBeforeRequestHeadersReachTheServer() {
        val keyStoreFile = File(temporaryDirectory.root, "test-server.p12")
        val password = "temporary-test-key"
        val keytool = File(System.getProperty("java.home"), "bin/keytool")
        val generator = ProcessBuilder(
            keytool.path, "-genkeypair", "-alias", "test", "-keyalg", "EC", "-groupname", "secp256r1",
            "-dname", "CN=auracore-fixture", "-validity", "2", "-storetype", "PKCS12",
            "-keystore", keyStoreFile.path, "-storepass", password, "-noprompt",
        ).redirectErrorStream(true).start()
        if (!generator.waitFor(10, TimeUnit.SECONDS)) {
            generator.destroyForcibly()
            error("Test certificate generation timed out.")
        }
        check(generator.exitValue() == 0) { generator.inputStream.bufferedReader().readText() }

        val keyStore = KeyStore.getInstance("PKCS12").apply {
            keyStoreFile.inputStream().use { load(it, password.toCharArray()) }
        }
        val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
            init(keyStore, password.toCharArray())
        }
        val requests = AtomicInteger()
        val server = HttpsServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.httpsConfigurator = HttpsConfigurator(SSLContext.getInstance("TLS").apply {
            init(keys.keyManagers, null, null)
        })
        server.createContext("/") { request ->
            if (request.requestHeaders.getFirst("Authorization") == "Bearer fixture") requests.incrementAndGet()
            request.sendResponseHeaders(204, -1)
            request.close()
        }
        server.start()
        try {
            val url = URL("https://127.0.0.1:${server.address.port}/api/v1/link/me")
            val connections = listOf(
                AuraCoreTls.openPairing(url, "A".repeat(43) + "="),
                AuraCoreTls.openPairing(url, AuraCoreTls.pinOf(keyStore.getCertificate("test"))),
            )
            try {
                connections.forEach {
                    it.connectTimeout = 2_000
                    it.readTimeout = 2_000
                    it.setRequestProperty("Authorization", "Bearer fixture")
                }
                assertThrows(SSLHandshakeException::class.java) { connections[0].responseCode }
                assertEquals(0, requests.get())
                assertEquals(204, connections[1].responseCode)
                assertEquals(1, requests.get())
            } finally {
                connections.forEach(HttpsURLConnection::disconnect)
            }
        } finally {
            server.stop(0)
        }
    }

}
