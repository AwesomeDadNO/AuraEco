package no.aura.box.jvm

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.NetworkInterface

internal actual suspend fun lanBroadcastProbe(payload: ByteArray, port: Int, windowMs: Long): List<Pair<String, String>> = withContext(Dispatchers.IO) {
    DatagramSocket().use { socket ->
        socket.broadcast = true
        socket.soTimeout = 450
        // Interface broadcasts also work on networks that drop the limited broadcast.
        val destinations = linkedSetOf(InetAddress.getByName("255.255.255.255"), InetAddress.getByName("127.0.0.1"))
        runCatching {
            NetworkInterface.getNetworkInterfaces()?.toList()?.filter { it.isUp && !it.isLoopback }
                ?.flatMap { it.interfaceAddresses }?.mapNotNull { it.broadcast }?.let(destinations::addAll)
        }
        destinations.forEach { address ->
            // One disconnected interface must not prevent discovery on the others.
            try { socket.send(DatagramPacket(payload, payload.size, address, port)) }
            catch (_: java.io.IOException) { }
        }
        val out = mutableListOf<Pair<String, String>>()
        val end = System.currentTimeMillis() + windowMs
        while (System.currentTimeMillis() < end) {
            val buffer = ByteArray(512)
            val packet = DatagramPacket(buffer, buffer.size)
            try {
                socket.receive(packet)
                out += String(packet.data, 0, packet.length) to packet.address.hostAddress.orEmpty()
            } catch (_: java.net.SocketTimeoutException) { }
        }
        out
    }
}
