package no.aura.amp.desktop.ui.components

import io.ktor.client.HttpClient
import io.ktor.client.engine.java.Java

internal actual fun createAuraImageHttpClient(): HttpClient = HttpClient(Java)
