@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package no.aura.compat

import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.Foundation.NSRecursiveLock
import platform.Security.SecRandomCopyBytes
import platform.Security.errSecSuccess
import platform.Security.kSecRandomDefault

// One recursive lock for every `synchronized` block. Kotlin/Native has no per-object monitors; the blocks this code
// guards are short and never wait on another thread, so a shared lock is correct and cannot deadlock.
@PublishedApi internal val globalLock = NSRecursiveLock()

actual inline fun <R> synchronized(lock: Any, block: () -> R): R {
    globalLock.lock()
    try { return block() } finally { globalLock.unlock() }
}

actual fun secureRandomBytes(size: Int): ByteArray {
    val out = ByteArray(size)
    if (size == 0) return out
    val status = out.usePinned { SecRandomCopyBytes(kSecRandomDefault, size.toULong(), it.addressOf(0)) }
    check(status == errSecSuccess) { "No secure random source" }
    return out
}
