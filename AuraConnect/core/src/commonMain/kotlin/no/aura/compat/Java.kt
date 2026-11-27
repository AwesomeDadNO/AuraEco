@file:OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class, kotlin.uuid.ExperimentalUuidApi::class)

package no.aura.compat

import kotlin.io.encoding.Base64 as KBase64
import kotlin.time.Clock
import kotlin.time.TimeSource

/*
 * Small common-Kotlin stand-ins for the java.* calls the TV app's integrations make, with the same names, so the ported
 * code reads the same on Android, desktop and iPad. Each one behaves like its Java counterpart for the calls used here.
 */

object System {
    private val start = TimeSource.Monotonic.markNow()
    fun currentTimeMillis(): Long = Clock.System.now().toEpochMilliseconds()
    fun nanoTime(): Long = start.elapsedNow().inWholeNanoseconds
}

/** application/x-www-form-urlencoded, like java.net.URLEncoder (space -> '+'). */
object URLEncoder {
    @Suppress("UNUSED_PARAMETER")
    fun encode(text: String, charset: String = "UTF-8"): String = buildString {
        for (b in text.encodeToByteArray()) {
            val c = b.toInt() and 0xFF
            when {
                c in 'a'.code..'z'.code || c in 'A'.code..'Z'.code || c in '0'.code..'9'.code || c.toChar() in ".-*_" -> append(c.toChar())
                c == ' '.code -> append('+')
                else -> { append('%'); append(HEX[c shr 4]); append(HEX[c and 15]) }
            }
        }
    }
    private const val HEX = "0123456789ABCDEF"
}

object URLDecoder {
    @Suppress("UNUSED_PARAMETER")
    fun decode(text: String, charset: String = "UTF-8"): String {
        val out = ArrayList<Byte>(text.length)
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                c == '+' -> { out.add(' '.code.toByte()); i++ }
                c == '%' -> {
                    val v = text.substring(i + 1, minOf(i + 3, text.length)).takeIf { it.length == 2 }?.toIntOrNull(16)
                        ?: throw IllegalArgumentException("Bad escape in URL")
                    out.add(v.toByte()); i += 3
                }
                else -> { c.toString().encodeToByteArray().forEach(out::add); i++ }
            }
        }
        return out.toByteArray().decodeToString()
    }
}

/** java.util.Base64's encoder/decoder shapes. Decoders accept text with or without padding, like Java's. */
object Base64 {
    class Encoder internal constructor(private val codec: KBase64, private val pad: Boolean) {
        fun withoutPadding() = Encoder(codec, false)
        fun encodeToString(bytes: ByteArray): String =
            codec.withPadding(if (pad) KBase64.PaddingOption.PRESENT else KBase64.PaddingOption.ABSENT).encode(bytes)
        fun encode(bytes: ByteArray): ByteArray = encodeToString(bytes).encodeToByteArray()
    }
    class Decoder internal constructor(private val codec: KBase64) {
        fun decode(text: String): ByteArray = codec.withPadding(KBase64.PaddingOption.PRESENT_OPTIONAL).decode(text)
        fun decode(bytes: ByteArray): ByteArray = decode(bytes.decodeToString())
    }
    fun getEncoder() = Encoder(KBase64.Default, true)
    fun getUrlEncoder() = Encoder(KBase64.UrlSafe, true)
    fun getMimeEncoder() = Encoder(KBase64.Mime, true)
    fun getDecoder() = Decoder(KBase64.Default)
    fun getUrlDecoder() = Decoder(KBase64.UrlSafe)
    fun getMimeDecoder() = Decoder(KBase64.Mime)
}

object UUID {
    class Value internal constructor(private val text: String) { override fun toString() = text }
    fun randomUUID(): Value = Value(kotlin.uuid.Uuid.random().toString())
}

/** Cryptographically secure random bytes from the platform (SecureRandom on the JVM, SecRandomCopyBytes on iOS). */
expect fun secureRandomBytes(size: Int): ByteArray

class SecureRandom {
    fun nextBytes(bytes: ByteArray) { secureRandomBytes(bytes.size).copyInto(bytes) }
    fun nextInt(bound: Int): Int {
        require(bound > 0)
        while (true) {
            val b = secureRandomBytes(4)
            val v = ((b[0].toInt() and 0x7F) shl 24) or ((b[1].toInt() and 0xFF) shl 16) or ((b[2].toInt() and 0xFF) shl 8) or (b[3].toInt() and 0xFF)
            val r = v % bound
            if (v - r + (bound - 1) >= 0) return r
        }
    }
}

/** SHA-256 only (the one digest the code uses), in common Kotlin. */
class MessageDigest private constructor() {
    fun digest(data: ByteArray): ByteArray = Sha256.hash(data)
    companion object {
        fun getInstance(algorithm: String): MessageDigest {
            require(algorithm.equals("SHA-256", true)) { "Only SHA-256 is available" }
            return MessageDigest()
        }
        /** Constant-time comparison. */
        fun isEqual(a: ByteArray?, b: ByteArray?): Boolean {
            if (a == null || b == null) return a === b
            var diff = a.size xor b.size
            for (i in 0 until maxOf(a.size, b.size)) diff = diff or ((a.getOrElse(i) { 0 }.toInt()) xor (b.getOrElse(i) { 0 }.toInt()))
            return diff == 0
        }
    }
}

object Sha256 {
    private val K = intArrayOf(
        0x428a2f98, 0x71374491, -0x4a3f0431, -0x164a245b, 0x3956c25b, 0x59f111f1, -0x6dc07d5c, -0x54e3a12b,
        -0x27f85568, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, -0x7f214e02, -0x6423f959, -0x3e640e8c,
        -0x1b64963f, -0x1041b87a, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
        -0x67c1aeae, -0x57ce3993, -0x4ffcd838, -0x40a68039, -0x391ff40d, -0x2a586eb9, 0x06ca6351, 0x14292967,
        0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, -0x7e3d36d2, -0x6d8dd37b,
        -0x5d40175f, -0x57e599b5, -0x3db47490, -0x3893ae5d, -0x2e6d17e7, -0x2966f9dc, -0xbf1ca7b, 0x106aa070,
        0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
        0x748f82ee, 0x78a5636f, -0x7b3787ec, -0x7338fdf8, -0x6f410006, -0x5baf9315, -0x41065c09, -0x398e870e,
    )

    fun hash(data: ByteArray): ByteArray {
        val h = intArrayOf(0x6a09e667, -0x4498517b, 0x3c6ef372, -0x5ab00ac6, 0x510e527f, -0x64fa9774, 0x1f83d9ab, 0x5be0cd19)
        val bitLen = data.size.toLong() * 8
        val padded = ByteArray(((data.size + 9 + 63) / 64) * 64)
        data.copyInto(padded)
        padded[data.size] = 0x80.toByte()
        for (i in 0 until 8) padded[padded.size - 1 - i] = (bitLen ushr (8 * i)).toByte()
        val w = IntArray(64)
        for (chunk in padded.indices step 64) {
            for (i in 0 until 16) {
                val o = chunk + 4 * i
                w[i] = ((padded[o].toInt() and 0xFF) shl 24) or ((padded[o + 1].toInt() and 0xFF) shl 16) or
                    ((padded[o + 2].toInt() and 0xFF) shl 8) or (padded[o + 3].toInt() and 0xFF)
            }
            for (i in 16 until 64) {
                val s0 = w[i - 15].rotateRight(7) xor w[i - 15].rotateRight(18) xor (w[i - 15] ushr 3)
                val s1 = w[i - 2].rotateRight(17) xor w[i - 2].rotateRight(19) xor (w[i - 2] ushr 10)
                w[i] = w[i - 16] + s0 + w[i - 7] + s1
            }
            var a = h[0]; var b = h[1]; var c = h[2]; var d = h[3]; var e = h[4]; var f = h[5]; var g = h[6]; var hh = h[7]
            for (i in 0 until 64) {
                val s1 = e.rotateRight(6) xor e.rotateRight(11) xor e.rotateRight(25)
                val ch = (e and f) xor (e.inv() and g)
                val t1 = hh + s1 + ch + K[i] + w[i]
                val s0 = a.rotateRight(2) xor a.rotateRight(13) xor a.rotateRight(22)
                val maj = (a and b) xor (a and c) xor (b and c)
                val t2 = s0 + maj
                hh = g; g = f; f = e; e = d + t1; d = c; c = b; b = a; a = t1 + t2
            }
            h[0] += a; h[1] += b; h[2] += c; h[3] += d; h[4] += e; h[5] += f; h[6] += g; h[7] += hh
        }
        return ByteArray(32) { i -> (h[i / 4] ushr (24 - 8 * (i % 4))).toByte() }
    }

    fun hmac(key: ByteArray, data: ByteArray): ByteArray {
        val k = if (key.size > 64) hash(key) else key
        val block = k.copyOf(64)
        val inner = ByteArray(64) { (block[it].toInt() xor 0x36).toByte() }
        val outer = ByteArray(64) { (block[it].toInt() xor 0x5c).toByte() }
        return hash(outer + hash(inner + data))
    }
}

/** "%02x" for every byte. */
fun ByteArray.hex(): String = joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

/** "%.1f" without String.format (which common Kotlin lacks). */
fun Double.oneDecimal(): String {
    val tenths = kotlin.math.round(this * 10).toLong()
    val sign = if (tenths < 0) "-" else ""
    val abs = kotlin.math.abs(tenths)
    return "$sign${abs / 10}.${abs % 10}"
}

/** Minimal java.net.URI: parse, components and [resolve] for http(s) URLs. */
class URI(text: String) {
    val scheme: String?
    val rawAuthority: String?
    val host: String?
    val port: Int
    val rawPath: String
    val rawQuery: String?
    val rawFragment: String?
    private val original = text

    init {
        require(text.none { it == ' ' || it.code < 0x20 }) { "Illegal character in URI" }
        var rest = text
        rawFragment = rest.substringAfter('#', "").takeIf { '#' in rest }
        rest = rest.substringBefore('#')
        rawQuery = rest.substringAfter('?', "").takeIf { '?' in rest }
        rest = rest.substringBefore('?')
        val schemeMatch = Regex("^([A-Za-z][A-Za-z0-9+.-]*):").find(rest)
        scheme = schemeMatch?.groupValues?.get(1)
        if (schemeMatch != null) rest = rest.substring(schemeMatch.value.length)
        if (rest.startsWith("//")) {
            rest = rest.substring(2)
            val end = rest.indexOf('/').let { if (it < 0) rest.length else it }
            rawAuthority = rest.substring(0, end)
            rest = rest.substring(end)
            val hostPort = rawAuthority.substringAfterLast('@')
            if (hostPort.startsWith("[")) {
                host = hostPort.substringBefore(']') + "]"
                port = hostPort.substringAfter("]:", "").toIntOrNull() ?: -1
            } else {
                host = hostPort.substringBefore(':').takeIf { it.isNotEmpty() }
                port = if (':' in hostPort) hostPort.substringAfter(':').toIntOrNull() ?: throw IllegalArgumentException("Bad port") else -1
            }
        } else { rawAuthority = null; host = null; port = -1 }
        rawPath = rest
    }

    val rawUserInfo: String? get() = rawAuthority?.takeIf { '@' in it }?.substringBeforeLast('@')
    val userInfo: String? get() = rawUserInfo?.let { runCatching { URLDecoder.decode(it.replace("+", "%2B")) }.getOrDefault(it) }
    val fragment: String? get() = rawFragment?.let { runCatching { URLDecoder.decode(it.replace("+", "%2B")) }.getOrDefault(it) }
    val path: String get() = runCatching { URLDecoder.decode(rawPath.replace("+", "%2B")) }.getOrDefault(rawPath)
    val query: String? get() = rawQuery?.let { q -> runCatching { URLDecoder.decode(q.replace("+", "%2B")) }.getOrDefault(q) }
    fun isAbsolute() = scheme != null

    fun resolve(ref: String): URI {
        val r = URI(ref)
        if (r.scheme != null) return r
        val base = (scheme?.let { "$it:" } ?: "") + (rawAuthority?.let { "//$it" } ?: "")
        val suffix = (r.rawQuery?.let { "?$it" } ?: "") + (r.rawFragment?.let { "#$it" } ?: "")
        if (r.rawAuthority != null) return URI((scheme?.let { "$it:" } ?: "") + ref)
        val path = when {
            r.rawPath.isEmpty() -> return URI(base + rawPath + (r.rawQuery?.let { "?$it" } ?: rawQuery?.let { "?$it" } ?: "") + (r.rawFragment?.let { "#$it" } ?: ""))
            r.rawPath.startsWith("/") -> r.rawPath
            else -> rawPath.substringBeforeLast('/', "") + "/" + r.rawPath
        }
        return URI(base + normalize(path) + suffix)
    }

    private fun normalize(path: String): String {
        val out = ArrayList<String>()
        val parts = path.split('/')
        parts.forEachIndexed { i, p ->
            when (p) {
                "." -> if (i == parts.lastIndex) out.add("")
                ".." -> { if (out.size > 1) out.removeAt(out.lastIndex); if (i == parts.lastIndex) out.add("") }
                else -> out.add(p)
            }
        }
        return out.joinToString("/").let { if (path.startsWith("/") && !it.startsWith("/")) "/$it" else it }
    }

    override fun toString() = original
    override fun equals(other: Any?) = other is URI && other.original == original
    override fun hashCode() = original.hashCode()
}
