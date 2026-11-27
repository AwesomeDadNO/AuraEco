package no.aura.os.v2.ultramax

/** Where the UltraMax code lives. Never returns the code for display: callers only get an [UltraCode] to send it. */
interface UltraCodeStore {
    fun load(): UltraCode?
    fun save(code: UltraCode): Boolean
    fun clear()
    val isSet: Boolean get() = load() != null
}

class MemoryUltraCodeStore(private var code: UltraCode? = null) : UltraCodeStore {
    override fun load() = code
    override fun save(code: UltraCode): Boolean { this.code = code; return true }
    override fun clear() { code = null }
    override fun toString() = "MemoryUltraCodeStore(${if (code == null) "empty" else "set"})"
}

