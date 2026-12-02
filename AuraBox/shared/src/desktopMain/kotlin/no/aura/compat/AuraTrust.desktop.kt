package no.aura.compat

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.java.Java

// VLC plays with its own HTTPS code, which cannot check AuraCore's key: film and music links stay plain at home.
internal actual val platformMediaOverTls: Boolean = false

actual fun auraHttpClient(block: HttpClientConfig<*>.() -> Unit): HttpClient = HttpClient(Java) {
    // Java's HttpClient checks the host name inside the trust manager, which JvmAuraTrust passes on for other sites.
    engine { config { sslContext(JvmAuraTrust.context) } }
    block()
}
