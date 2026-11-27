package no.aura.os.v2.tmdb


import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/** Wall-clock milliseconds on every platform. */
fun nowMs(): Long = kotlin.time.Clock.System.now().toEpochMilliseconds()

/** Small bounded LRU cache with per-entry expiry. Thread-safe. Memory is capped by [maxEntries]. */
class TtlCache<K, V : Any>(private val maxEntries: Int, private val clock: () -> Long = ::nowMs) {
    private class Entry<V>(val value: V, val expiresAt: Long)
    private val lock = SynchronizedObject()
    private val map = LinkedHashMap<K, Entry<V>>()

    fun get(key: K): V? = synchronized(lock) {
        val e = map.remove(key) ?: return null
        if (e.expiresAt <= clock()) return null
        map[key] = e // most recently used last
        e.value
    }
    fun put(key: K, value: V, ttlMs: Long) = synchronized(lock) {
        map.remove(key)
        map[key] = Entry(value, clock() + ttlMs)
        while (map.size > maxEntries) map.remove(map.keys.first())
    }
    fun clear() = synchronized(lock) { map.clear() }
    val size: Int get() = synchronized(lock) { map.size }
}
