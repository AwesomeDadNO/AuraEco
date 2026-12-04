package no.aura.connect.storage

import java.io.File
import java.util.Properties

/**
 * File-backed persistent storage for JVM and Android (zero Android Context required by default;
 * apps may also supply a custom [SecureStorage] backed by Android Keystore / macOS Keychain).
 */
actual class LocalSecureStorage actual constructor(namespace: String) : SecureStorage {
    private val file: File = run {
        val base = System.getProperty("aura.connect.storage.dir")
            ?: (System.getProperty("user.home")?.let { "$it/.auraconnect" })
            ?: System.getProperty("java.io.tmpdir", "/tmp")
        val dir = File(base).apply { mkdirs() }
        val safeName = namespace.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        File(dir, "$safeName.properties")
    }

    private val lock = Any()
    private val props = Properties().also { p ->
        if (file.exists()) {
            runCatching { file.inputStream().use { p.load(it) } }
        }
    }

    override fun get(key: String): String? = synchronized(lock) {
        props.getProperty(key)
    }

    override fun put(key: String, value: String) = synchronized(lock) {
        props.setProperty(key, value)
        flushLocked()
    }

    override fun remove(key: String) = synchronized(lock) {
        props.remove(key)
        flushLocked()
    }

    override fun keys(): Set<String> = synchronized(lock) {
        props.stringPropertyNames().toSet()
    }

    private fun flushLocked() {
        runCatching {
            file.parentFile?.mkdirs()
            file.outputStream().use { props.store(it, "AuraConnect Secure Storage") }
            file.setReadable(false, false)
            file.setReadable(true, true)
            file.setWritable(false, false)
            file.setWritable(true, true)
        }
    }
}
