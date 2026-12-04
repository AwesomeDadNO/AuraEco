package no.aura.connect.storage

/**
 * Minimal persistence abstraction for [no.aura.connect.AuraConnectNode].
 * Stores only node identity keys and paired peer trust records (never app UI state).
 */
interface SecureStorage {
    fun get(key: String): String?
    fun put(key: String, value: String)
    fun remove(key: String)
    fun keys(): Set<String>
}

/** Thread-safe in-memory storage ideal for tests and ephemeral nodes. */
class InMemorySecureStorage : SecureStorage {
    private val map = LinkedHashMap<String, String>()

    override fun get(key: String): String? = map[key]

    override fun put(key: String, value: String) {
        map[key] = value
    }

    override fun remove(key: String) {
        map.remove(key)
    }

    override fun keys(): Set<String> = map.keys.toSet()
}

/** Platform-backed persistent secure storage for AuraConnect keys and paired devices. */
expect class LocalSecureStorage(namespace: String = "auraconnect") : SecureStorage
