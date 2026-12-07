package com.aura.amp.sonos

import android.content.Context
import android.net.wifi.WifiManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

data class SonosDevice(
    val id: String,
    val name: String,
    val model: String,
    val ip: String,
    val port: Int = 1400,
    val isCoordinator: Boolean = true,
)

/**
 * Android LAN Sonos controller and local audio streaming bridge:
 * - Discovers Sonos ZonePlayers via SSDP (UDP 239.255.255.250:1900) & subnet ping.
 * - UPnP/SOAP AVTransport & RenderingControl on port 1400.
 * - Compact HTTP server with Range/HEAD support for streaming local files or proxy streams.
 */
object AndroidSonosBridge {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val discovered = ConcurrentHashMap<String, SonosDevice>()
    private val _speakers = MutableStateFlow<List<SonosDevice>>(emptyList())
    val speakers: StateFlow<List<SonosDevice>> = _speakers.asStateFlow()

    private val _activeSpeaker = MutableStateFlow<SonosDevice?>(null)
    val activeSpeaker: StateFlow<SonosDevice?> = _activeSpeaker.asStateFlow()

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    @Volatile private var httpStreamServer: ServerSocket? = null
    @Volatile private var streamRunning = false
    @Volatile private var currentFile: File? = null
    @Volatile private var currentDirectUrl: String? = null
    @Volatile private var currentContentType: String = "audio/mpeg"

    private val executor = Executors.newCachedThreadPool { r ->
        Thread(r, "sonos-android-bridge").apply { isDaemon = true }
    }

    fun startDiscovery(context: Context) {
        scope.launch {
            runCatching {
                val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                val lock = wifi?.createMulticastLock("AuraAmpSonos")
                lock?.setReferenceCounted(true)
                lock?.acquire()
                try {
                    discoverViaSsdp()
                } finally {
                    runCatching { lock?.release() }
                }
            }
        }
    }

    private fun discoverViaSsdp() {
        val msg = "M-SEARCH * HTTP/1.1\r\n" +
            "HOST: 239.255.255.250:1900\r\n" +
            "MAN: \"ssdp:discover\"\r\n" +
            "MX: 2\r\n" +
            "ST: urn:schemas-upnp-org:device:ZonePlayer:1\r\n\r\n"

        runCatching {
            val group = InetAddress.getByName("239.255.255.250")
            MulticastSocket(null).use { socket ->
                socket.reuseAddress = true
                socket.soTimeout = 3000
                socket.bind(InetSocketAddress(0))
                val data = msg.toByteArray()
                val packet = DatagramPacket(data, data.size, group, 1900)
                socket.send(packet)

                val buf = ByteArray(4096)
                val deadline = System.currentTimeMillis() + 2500
                while (System.currentTimeMillis() < deadline) {
                    val resp = DatagramPacket(buf, buf.size)
                    try {
                        socket.receive(resp)
                        val text = String(resp.data, 0, resp.length)
                        val ip = resp.address.hostAddress ?: continue
                        parseAndRegister(ip, text)
                    } catch (_: Exception) {
                        break
                    }
                }
            }
        }
    }

    private fun parseAndRegister(ip: String, text: String) {
        scope.launch {
            val location = text.lines()
                .firstOrNull { it.startsWith("LOCATION:", ignoreCase = true) }
                ?.substringAfter(":")?.trim()

            var name = "Sonos ($ip)"
            var model = "Sonos"
            var udn = "sonos:$ip"

            if (!location.isNullOrBlank()) {
                runCatching {
                    val conn = URL(location).openConnection() as HttpURLConnection
                    conn.connectTimeout = 2000
                    conn.readTimeout = 2000
                    if (conn.responseCode == 200) {
                        val body = conn.inputStream.bufferedReader().use { it.readText() }
                        val rawName = body.substringAfter("<friendlyName>", "").substringBefore("</friendlyName>").trim()
                        val mName = body.substringAfter("<modelName>", "").substringBefore("</modelName>").trim()
                        val parsedUdn = body.substringAfter("<UDN>", "").substringBefore("</UDN>").trim()
                        if (rawName.isNotBlank()) name = rawName
                        if (mName.isNotBlank()) model = mName
                        if (parsedUdn.isNotBlank()) udn = parsedUdn
                    }
                    conn.disconnect()
                }
            }

            val dev = SonosDevice(
                id = udn,
                name = name,
                model = model,
                ip = ip,
                port = 1400,
            )
            discovered[dev.id] = dev
            _speakers.value = discovered.values.toList()
        }
    }

    @Synchronized
    fun startHttpStreamServer(): String? {
        if (httpStreamServer != null && streamRunning) {
            val port = httpStreamServer?.localPort ?: return null
            val ip = getLocalLanIpv4() ?: return null
            return "http://$ip:$port/stream.mp3"
        }

        try {
            val server = ServerSocket(0, 16)
            httpStreamServer = server
            streamRunning = true
            val port = server.localPort

            executor.execute {
                while (streamRunning && !server.isClosed) {
                    try {
                        val client = server.accept()
                        executor.execute { handleHttpClient(client) }
                    } catch (_: Exception) {
                        break
                    }
                }
            }

            val ip = getLocalLanIpv4() ?: "127.0.0.1"
            return "http://$ip:$port/stream.mp3"
        } catch (_: Exception) {
            return null
        }
    }

    @Synchronized
    fun stopHttpStreamServer() {
        streamRunning = false
        runCatching { httpStreamServer?.close() }
        httpStreamServer = null
        currentFile = null
    }

    fun setFileToStream(file: File) {
        currentFile = file
        currentContentType = if (file.name.endsWith(".flac", ignoreCase = true)) "audio/flac" else "audio/mpeg"
    }

    private fun handleHttpClient(client: Socket) {
        client.use { s ->
            s.soTimeout = 15000
            val input = s.getInputStream()
            val output = s.getOutputStream()
            val reader = input.bufferedReader()
            val requestLine = reader.readLine() ?: return
            val headers = mutableMapOf<String, String>()
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                val idx = line.indexOf(':')
                if (idx > 0) {
                    headers[line.substring(0, idx).trim().lowercase(Locale.ROOT)] = line.substring(idx + 1).trim()
                }
            }

            val file = currentFile
            val fileLen = file?.length() ?: -1L
            val isHead = requestLine.startsWith("HEAD")

            if (file == null || !file.exists() || !file.isFile) {
                val resp = "HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                output.write(resp.toByteArray(Charsets.ISO_8859_1))
                output.flush()
                return
            }

            val rangeHeader = headers["range"]
            val range = if (rangeHeader != null && fileLen > 0) parseRange(rangeHeader, fileLen) else null

            if (rangeHeader != null && range == null && fileLen > 0) {
                val resp = "HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */$fileLen\r\nContent-Length: 0\r\n\r\n"
                output.write(resp.toByteArray(Charsets.ISO_8859_1))
                output.flush()
                return
            }

            val start = range?.first ?: 0L
            val end = range?.second ?: (fileLen - 1)
            val count = (end - start + 1).coerceAtLeast(0)

            val headerText = buildString {
                if (range != null) {
                    append("HTTP/1.1 206 Partial Content\r\n")
                    append("Content-Range: bytes $start-$end/$fileLen\r\n")
                } else {
                    append("HTTP/1.1 200 OK\r\n")
                }
                append("Content-Type: $currentContentType\r\n")
                append("Accept-Ranges: bytes\r\n")
                append("Content-Length: $count\r\n")
                append("Connection: close\r\n")
                append("Server: AuraAmp-AndroidSonos/1.0\r\n\r\n")
            }
            output.write(headerText.toByteArray(Charsets.ISO_8859_1))
            output.flush()

            if (isHead) return

            RandomAccessFile(file, "r").use { raf ->
                raf.seek(start)
                val buf = ByteArray(64 * 1024)
                var remaining = count
                while (remaining > 0) {
                    val toRead = minOf(buf.size.toLong(), remaining).toInt()
                    val n = raf.read(buf, 0, toRead)
                    if (n <= 0) break
                    output.write(buf, 0, n)
                    remaining -= n
                }
            }
            output.flush()
        }
    }

    private fun parseRange(value: String, length: Long): Pair<Long, Long>? {
        val m = Regex("""^bytes=(\d*)-(\d*)$""").find(value.trim()) ?: return null
        val (a, b) = m.destructured
        if (length <= 0) return null
        return when {
            a.isEmpty() && b.isEmpty() -> null
            a.isEmpty() -> {
                val n = b.toLongOrNull() ?: return null
                (length - n).coerceAtLeast(0) to length - 1
            }
            else -> {
                val s = a.toLongOrNull() ?: return null
                val e = b.toLongOrNull()?.coerceAtMost(length - 1) ?: (length - 1)
                if (s >= length || e < s) null else s to e
            }
        }
    }

    fun playOnSpeaker(speaker: SonosDevice, file: File?, directUrl: String? = null, title: String) {
        val streamUrl = if (!directUrl.isNullOrBlank()) {
            currentDirectUrl = directUrl
            currentFile = null
            directUrl
        } else if (file != null && file.exists()) {
            setFileToStream(file)
            currentDirectUrl = null
            startHttpStreamServer()
        } else null

        if (streamUrl.isNullOrBlank()) return

        _activeSpeaker.value = speaker
        _isPlaying.value = true

        scope.launch {
            val setUriArgs = buildSetAVTransportUriArgs(streamUrl, title)
            sendSoapAction(speaker.ip, speaker.port, "AVTransport", "SetAVTransportURI", setUriArgs)
            val playArgs = "<InstanceID>0</InstanceID><Speed>1</Speed>"
            sendSoapAction(speaker.ip, speaker.port, "AVTransport", "Play", playArgs)
        }
    }

    fun pause() {
        val speaker = _activeSpeaker.value ?: return
        _isPlaying.value = false
        scope.launch {
            sendSoapAction(speaker.ip, speaker.port, "AVTransport", "Pause", "<InstanceID>0</InstanceID>")
        }
    }

    fun resume() {
        val speaker = _activeSpeaker.value ?: return
        _isPlaying.value = true
        scope.launch {
            sendSoapAction(speaker.ip, speaker.port, "AVTransport", "Play", "<InstanceID>0</InstanceID><Speed>1</Speed>")
        }
    }

    fun stop() {
        val speaker = _activeSpeaker.value ?: return
        _isPlaying.value = false
        _activeSpeaker.value = null
        scope.launch {
            sendSoapAction(speaker.ip, speaker.port, "AVTransport", "Stop", "<InstanceID>0</InstanceID>")
        }
    }

    fun setVolume(volume: Int) {
        val speaker = _activeSpeaker.value ?: return
        val clamped = volume.coerceIn(0, 100)
        scope.launch {
            val args = "<InstanceID>0</InstanceID><Channel>Master</Channel><DesiredVolume>$clamped</DesiredVolume>"
            sendSoapAction(speaker.ip, speaker.port, "RenderingControl", "SetVolume", args)
        }
    }

    private fun sendSoapAction(ip: String, port: Int, service: String, action: String, argsXml: String): Boolean {
        return runCatching {
            val endpoint = "http://$ip:$port/MediaRenderer/$service/Control"
            val body = """<?xml version="1.0" encoding="utf-8"?>""" +
                """<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">""" +
                """<s:Body><u:$action xmlns:u="urn:schemas-upnp-org:service:$service:1">$argsXml</u:$action></s:Body></s:Envelope>"""

            val conn = URL(endpoint).openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.connectTimeout = 3000
            conn.readTimeout = 3000
            conn.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"")
            conn.setRequestProperty("SOAPAction", "\"urn:schemas-upnp-org:service:$service:1#$action\"")

            val bytes = body.toByteArray(Charsets.UTF_8)
            conn.setRequestProperty("Content-Length", bytes.size.toString())
            conn.outputStream.use { it.write(bytes) }

            val code = conn.responseCode
            conn.disconnect()
            code in 200..299
        }.getOrDefault(false)
    }

    private fun buildSetAVTransportUriArgs(streamUrl: String, title: String): String {
        val meta = """<DIDL-Lite xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/" xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/">""" +
            """<item id="1" parentID="0" restricted="1"><dc:title>$title</dc:title><upnp:class>object.item.audioItem.musicTrack</upnp:class></item></DIDL-Lite>"""
        val escapedMeta = meta.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        return "<InstanceID>0</InstanceID><CurrentURI>$streamUrl</CurrentURI><CurrentURIMetaData>$escapedMeta</CurrentURIMetaData>"
    }

    private fun getLocalLanIpv4(): String? = runCatching {
        DatagramSocket().use { s ->
            s.connect(InetAddress.getByName("192.168.10.1"), 9)
            (s.localAddress as? Inet4Address)?.hostAddress?.takeIf { it != "0.0.0.0" }
        }
    }.getOrNull() ?: runCatching {
        NetworkInterface.getNetworkInterfaces().asSequence()
            .flatMap { it.inetAddresses.asSequence() }
            .filterIsInstance<Inet4Address>()
            .firstOrNull { !it.isLoopbackAddress && !it.isLinkLocalAddress && !it.hostAddress.startsWith("100.") }
            ?.hostAddress
    }.getOrNull()
}
