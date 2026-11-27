package no.aura.compat

actual inline fun <R> synchronized(lock: Any, block: () -> R): R = kotlin.synchronized(lock, block)

private val random = java.security.SecureRandom()
actual fun secureRandomBytes(size: Int): ByteArray = ByteArray(size).also(random::nextBytes)
