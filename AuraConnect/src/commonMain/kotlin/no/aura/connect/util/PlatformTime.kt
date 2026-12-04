package no.aura.connect.util

import kotlin.random.Random

/** Current UTC epoch time in milliseconds. */
expect fun currentTimeMillis(): Long

/** Generate a compact random correlation/message ID. */
fun generateMessageId(): String {
    val chars = "0123456789abcdef"
    val sb = StringBuilder(24)
    val bytes = Random.nextBytes(12)
    for (b in bytes) {
        val v = b.toInt() and 0xFF
        sb.append(chars[v ushr 4])
        sb.append(chars[v and 0x0F])
    }
    return sb.toString()
}
