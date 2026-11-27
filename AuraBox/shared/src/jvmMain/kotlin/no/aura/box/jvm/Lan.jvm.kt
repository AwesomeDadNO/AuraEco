package no.aura.box.jvm

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

internal actual suspend fun lanBroadcastProbe(payload: ByteArray, port: Int, windowMs: Long): List<Pair<String, String>> = withContext(Dispatchers.IO) {
    DatagramSocket().use { socket ->
        socket.broadcast = true
        socket.soTimeout = 450
        socket.send(DatagramPacket(payload, payload.size, InetAddress.getByName("255.255.255.255"), port))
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
