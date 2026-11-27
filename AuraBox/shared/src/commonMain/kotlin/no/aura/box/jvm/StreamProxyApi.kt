package no.aura.box.jvm

/**
 * A loopback-only HTTP relay for media-server streams and artwork: the player gets `http://127.0.0.1:<port>/<random>`
 * and the relay adds the server's token headers, so the token never reaches the player. java.net sockets on
 * Android/desktop, ktor-network on iPad.
 */
internal expect class StreamProxy() {
    fun serve(url: String, headers: Map<String, String>): String
}
