package no.aura.corelink

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import no.aura.connect.storage.SecureStorage
import kotlin.time.TimeSource
import kotlin.time.Duration.Companion.seconds

/** Per-connection intent; registration and policy changes never use caller-selected device IDs. */
internal class CoreGuardAutomation(
    private val vault: SecureStorage,
    private val peer: () -> CoreGuardTransport.Peer?,
    private val enrolled: () -> Boolean,
    private val status: suspend () -> CoreResult,
    private val offer: suspend () -> CoreResult,
    private val enroll: suspend (CoreJson) -> Boolean,
    private val policy: suspend (Boolean) -> CoreResult,
    private val changed: (Boolean) -> Unit,
) {
    private val lock = Mutex()
    private fun key() = peer()?.let { "auraguard.preference.${it.serverId}.${it.fingerprint}" }
    private fun readWanted() = key()?.let { vault.get(it) != "off" } ?: true
    var wanted by mutableStateOf(readWanted()); private set
    var registered by mutableStateOf(enrolled()); private set
    var busy by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set
    private var attempted: kotlin.time.TimeMark? = null
    fun reload() { wanted = readWanted(); registered=enrolled() }
    private fun save(enabled: Boolean): Boolean = key()?.let { name ->
        runCatching { vault.put(name,if(enabled) "on" else "off"); vault.get(name)==if(enabled) "on" else "off" }.getOrDefault(false)
    } ?: false
    suspend fun ensure(force: Boolean = false): CoreResult = lock.withLock {
        if (!wanted) return@withLock CoreResult.Ok(mapOf("enabled" to false))
        if (enrolled() && error == null && !force) return@withLock CoreResult.Ok(mapOf("enabled" to true))
        if (!force && attempted?.elapsedNow()?.let { it < 30.seconds } == true && error != null) return@withLock CoreResult.Error(503,error!!)
        val original = peer() ?: return@withLock CoreResult.Error(403,"AuraGuard requires a trusted AuraCore key.")
        attempted = TimeSource.Monotonic.markNow()
        busy = true
        try {
            if (!enrolled()) {
                val available = status()
                if (available is CoreResult.Error) return@withLock fail(available)
                if ((available as CoreResult.Ok).data["guard_available"] != true) return@withLock fail(CoreResult.Error(503,"AuraGuard is not ready on AuraCore. Update or restart AuraCore."))
                val bundle = offer()
                if (bundle is CoreResult.Error) return@withLock fail(bundle)
                if (peer() != original || !enroll((bundle as CoreResult.Ok).data)) return@withLock fail(CoreResult.Error(503,"AuraGuard could not activate. The connection has not been marked protected."))
            }
            if (peer() != original) return@withLock fail(CoreResult.Error(409,"AuraCore connection changed."))
            val result = policy(true)
            if (result is CoreResult.Error) return@withLock fail(result)
            error = null
            registered=enrolled()
            changed(force)
            CoreResult.Ok(mapOf("enabled" to true))
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { fail(CoreResult.Error(503,"AuraGuard could not activate. Try again.")) }
        finally { registered=enrolled(); busy = false }
    }
    private fun fail(result: CoreResult.Error): CoreResult.Error { error = result.description; return result }
    suspend fun setEnabled(enabled: Boolean): CoreResult {
        if (enabled) {
            val saved = lock.withLock {
                if (!save(true)) false else {wanted=true;error=null;attempted=null;true}
            }
            if (!saved) return CoreResult.Error(500,"Could not save AuraGuard preference.")
            return ensure(force=true)
        }
        return lock.withLock {
            if (enrolled()) {
                val response=policy(false)
                if (response is CoreResult.Error) return@withLock fail(response)
            }
            if (!save(false)) {
                if (enrolled()) policy(true)
                return@withLock fail(CoreResult.Error(500,"Could not save AuraGuard preference."))
            }
            wanted=false;error=null;attempted=null;registered=enrolled();changed(true)
            CoreResult.Ok(mapOf("enabled" to false))
        }
    }
}
