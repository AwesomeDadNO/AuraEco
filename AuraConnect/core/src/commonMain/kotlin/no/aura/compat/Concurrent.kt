package no.aura.compat

/** Runs [block] holding [lock]'s monitor (JVM) or a recursive lock (iOS). Same meaning as kotlin.synchronized. */
expect inline fun <R> synchronized(lock: Any, block: () -> R): R

/** Where a callback runs (the UI thread, a serial loop, …). */
fun interface Executor {
    fun execute(command: () -> Unit)
}

/** A thread-safe map with java.util.concurrent.ConcurrentHashMap's calls. Views ([keys], [values], [entries]) are snapshots. */
class ConcurrentHashMap<K, V> : MutableMap<K, V> {
    private val map = HashMap<K, V>()
    override val size get() = synchronized(this) { map.size }
    override fun isEmpty() = synchronized(this) { map.isEmpty() }
    override fun containsKey(key: K) = synchronized(this) { map.containsKey(key) }
    override fun containsValue(value: V) = synchronized(this) { map.containsValue(value) }
    override fun get(key: K): V? = synchronized(this) { map[key] }
    override fun put(key: K, value: V): V? = synchronized(this) { map.put(key, value) }
    override fun remove(key: K): V? = synchronized(this) { map.remove(key) }
    fun remove(key: K, value: V): Boolean = synchronized(this) { if (map[key] == value && map.containsKey(key)) { map.remove(key); true } else false }
    override fun putAll(from: Map<out K, V>) = synchronized(this) { map.putAll(from) }
    override fun clear() = synchronized(this) { map.clear() }
    fun putIfAbsent(key: K, value: V): V? = synchronized(this) { map[key] ?: run { map[key] = value; null } }
    fun computeIfAbsent(key: K, create: (K) -> V): V = synchronized(this) { map.getOrPut(key) { create(key) } }
    fun compute(key: K, update: (K, V?) -> V?): V? = synchronized(this) {
        val v = update(key, map[key]); if (v == null) map.remove(key) else map[key] = v; v
    }
    fun merge(key: K, value: V, combine: (V, V) -> V?): V? = synchronized(this) {
        val old = map[key]; val v = if (old == null) value else combine(old, value)
        if (v == null) map.remove(key) else map[key] = v; v
    }
    override val keys: MutableSet<K> get() = synchronized(this) { LinkedHashSet(map.keys) }
    override val values: MutableCollection<V> get() = synchronized(this) { ArrayList(map.values) }
    override val entries: MutableSet<MutableMap.MutableEntry<K, V>> get() = synchronized(this) { LinkedHashMap(map).entries }
    override fun toString() = synchronized(this) { map.toString() }

    companion object {
        fun <T> newKeySet(): MutableSet<T> = ConcurrentSet()
    }
}

class ConcurrentSet<T> : MutableSet<T> {
    private val set = LinkedHashSet<T>()
    override val size get() = synchronized(this) { set.size }
    override fun isEmpty() = synchronized(this) { set.isEmpty() }
    override fun contains(element: T) = synchronized(this) { element in set }
    override fun containsAll(elements: Collection<T>) = synchronized(this) { set.containsAll(elements) }
    override fun add(element: T) = synchronized(this) { set.add(element) }
    override fun addAll(elements: Collection<T>) = synchronized(this) { set.addAll(elements) }
    override fun remove(element: T) = synchronized(this) { set.remove(element) }
    override fun removeAll(elements: Collection<T>) = synchronized(this) { set.removeAll(elements.toSet()) }
    override fun retainAll(elements: Collection<T>) = synchronized(this) { set.retainAll(elements.toSet()) }
    override fun clear() = synchronized(this) { set.clear() }
    override fun iterator(): MutableIterator<T> = synchronized(this) { LinkedHashSet(set) }.iterator()
}

class AtomicBoolean(initial: Boolean = false) {
    private var value = initial
    fun get() = synchronized(this) { value }
    fun set(v: Boolean) = synchronized(this) { value = v }
    fun getAndSet(v: Boolean) = synchronized(this) { value.also { value = v } }
    fun compareAndSet(expect: Boolean, update: Boolean) = synchronized(this) { if (value == expect) { value = update; true } else false }
}
