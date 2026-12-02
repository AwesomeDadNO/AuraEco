package no.aura.compat

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.okhttp.OkHttp

// Media3 plays over HttpURLConnection, which trusts AuraCore's key once it is paired.
internal actual val platformMediaOverTls: Boolean = true

actual fun auraHttpClient(block: HttpClientConfig<*>.() -> Unit): HttpClient = HttpClient(OkHttp) {
    engine {
        config {
            sslSocketFactory(JvmAuraTrust.context.socketFactory, JvmAuraTrust.manager)
            hostnameVerifier(JvmAuraTrust.verifier(okhttp3.OkHttpClient().hostnameVerifier))
        }
    }
    block()
}
