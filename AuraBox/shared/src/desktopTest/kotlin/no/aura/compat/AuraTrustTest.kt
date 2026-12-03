package no.aura.compat

import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsServer
import kotlinx.coroutines.runBlocking
import java.net.InetSocketAddress
import java.net.URL
import java.security.KeyStore
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** A stand-in AuraCore: its own self-signed certificate (a throwaway test key, valid for 127.0.0.1 only). */
class AuraTrustTest {
    @OptIn(ExperimentalEncodingApi::class)
    private val keystore = Base64.Default.decode(
        "MIID/AIBAzCCA6YGCSqGSIb3DQEHAaCCA5cEggOTMIIDjzCCASYGCSqGSIb3DQEHAaCCARcEggETMIIBDzCCAQsGCyqGSIb3DQEMCgECoIG9MIG6MGYGCSqGSIb3DQEFDTBZMDgGCSqGSIb3DQEFDDArBBQI7maTNaoiPrzAdxEG9SrfJTVbhAICJxACASAwDAYIKoZIhvcNAgkFADAdBglghkgBZQMEASoEED91+vFsPUpH/kVrSx9nraIEULQUVFEFCcyV10Bu6iOZaqathur7MjjU2MCeFAULnKYLHoWcXyPD19pILGEm0jET/POZKoQD6LDgqwSRuKcrkR3EO4jydzDAKuKJJURMHuQWMTwwFwYJKoZIhvcNAQkUMQoeCABjAG8AcgBlMCEGCSqGSIb3DQEJFTEUBBJUaW1lIDE3OTYyMTQ2OTM5NDgwggJhBgkqhkiG9w0BBwagggJSMIICTgIBADCCAkcGCSqGSIb3DQEHATBmBgkqhkiG9w0BBQ0wWTA4BgkqhkiG9w0BBQwwKwQUsJoKqQdshmOcWleBnt3SGzZa9AMCAicQAgEgMAwGCCqGSIb3DQIJBQAwHQYJYIZIAWUDBAEqBBCqmzZhG9pEYXVleHW82qy2gIIB0DvCMIagntySFFDz1hf7ePdLXlwkBAp8Wwv9cf/NibGtlL2VKIONvd/gd6fNQRZ7SW3aPSrs+i6IZundnsM/+2BwbTQWukvW0YBrGrisR/A1Yd80u3+GI1Sw8p7r9j3noFcBQ853ZuV938KhcfUdSl4q0d8yoi3KxWgSCUyZAB1x9zkIYYbybQ11tUnQS2LiZ34XvqUVZwCmJwI9QUU41i6Bklg+KxgFvOQL1KOCXWiv3OZR+GdvjQsH1wxr9UtSBPHyiY2MxdoCtwnRESVgwAkO/+B4rcBpMJLsyfVPD4rkAAJ53Gk+Aho4bbKpiAND71uUIMXw9lxSrM/emtVGWYVljwCeNg7nwp37DSjr01udB6Yzfkjjms+Lsih5wxTy3Fmx1ebre/AgNyGg9FnLOaI694HVvzA5qt0uwgNFz3oMw6CTeDMwM3nUiQ6kqUunp39drMyxnwAhXtg2rn7Wkfx6UoiqSZiBLHBuiCyRkpwlwVv5A7H8sdX7r8fAcmkvhSOKcopMy7ZM6KGTAzEE/y7Wfjp0MHNUxavakMZJmCWhWIhowswP7slRnsfe6j99+HrEw6/eWWt6skYERplP1QztsF6Bo70jeQD3ROjgORluME0wMTANBglghkgBZQMEAgEFAAQgAYuJQrMwdcb7wnw+HtAs0e/fiKEty7tBcCyZWK4zUMoEFIXJbMOm8E7OfDXzNcvpJ4fL94phAgInEA==")

    @Test
    fun trustsOnlyThePairedKey() = runBlocking {
        val store = KeyStore.getInstance("PKCS12").apply { load(keystore.inputStream(), "aura-test".toCharArray()) }
        val pin = JvmAuraTrust.pinOf(store.getCertificate("core"))
        val tls = SSLContext.getInstance("TLS").apply {
            init(KeyManagerFactory.getInstance("PKIX").apply { init(store, "aura-test".toCharArray()) }.keyManagers, null, null)
        }
        val server = HttpsServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            httpsConfigurator = HttpsConfigurator(tls)
            createContext("/api/v1/link/me") { it.sendResponseHeaders(200, 2); it.responseBody.use { b -> b.write("{}".toByteArray()) } }
            start()
        }
        try {
            val port = server.address.port
            // Not paired yet: a certificate nobody vouches for is refused, as before.
            assertEquals(0, Http.send("GET", "https://127.0.0.1:$port/api/v1/link/me").code)
            val origin = "https://127.0.0.1:$port"
            AuraTrust.setPin(origin, "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=")
            assertEquals(0, Http.send("GET", "https://127.0.0.1:$port/api/v1/link/me").code, "another key must not help")
            // Both transports recognize the same paired HTTPS endpoint.
            AuraTrust.setPin(origin, pin)
            assertEquals(200, Http.send("GET", "https://127.0.0.1:$port/api/v1/link/me").code)
            assertEquals(0, Http.send("GET", "https://localhost:$port/api/v1/link/me").code)
            assertNull(AuraTrust.pin("127.0.0.1", port + 1))
            val conn = URL("https://127.0.0.1:$port/api/v1/link/me").openConnection() as HttpsURLConnection
            assertEquals(200, conn.responseCode)
            conn.disconnect()
            assertEquals(pin, AuraTrust.pin("127.0.0.1", port))
        } finally {
            AuraTrust.setPin("https://127.0.0.1:${server.address.port}", null)
            server.stop(0)
        }
    }
}
