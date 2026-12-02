package no.aura.compat

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.darwin.Darwin

// Not yet on iPad: checking AuraCore's key needs the Darwin engine's challenge handler. Until then the iPad talks to
// AuraCore over plain HTTP at home (and encrypted over Tailscale).
internal actual val platformCanPin: Boolean = false
internal actual val platformMediaOverTls: Boolean = false
internal actual fun installPlatformTrust() {}

actual fun auraHttpClient(block: HttpClientConfig<*>.() -> Unit): HttpClient = HttpClient(Darwin, block)
