package no.aura.connect.storage

import platform.Foundation.NSUserDefaults

/** iOS persistent storage backed by scoped NSUserDefaults suite (or replaceable with Keychain [SecureStorage]). */
actual class LocalSecureStorage actual constructor(namespace: String) : SecureStorage {
    private val prefix = "no.aura.connect.$namespace."
    private val defaults = NSUserDefaults.standardUserDefaults

    override fun get(key: String): String? = defaults.stringForKey(prefix + key)

    override fun put(key: String, value: String) {
        defaults.setObject(value, forKey = prefix + key)
        defaults.synchronize()
    }

    override fun remove(key: String) {
        defaults.removeObjectForKey(prefix + key)
        defaults.synchronize()
    }

    override fun keys(): Set<String> {
        val dict = defaults.dictionaryRepresentation()
        return dict.keys
            .mapNotNull { it as? String }
            .filter { it.startsWith(prefix) }
            .map { it.removePrefix(prefix) }
            .toSet()
    }
}
