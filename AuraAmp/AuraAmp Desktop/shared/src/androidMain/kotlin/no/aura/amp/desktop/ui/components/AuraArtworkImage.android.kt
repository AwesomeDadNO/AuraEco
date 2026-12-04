package no.aura.amp.desktop.ui.components

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp

internal actual fun createAuraImageHttpClient(): HttpClient = HttpClient(OkHttp)
