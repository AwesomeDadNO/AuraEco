package no.aura.box

import kotlin.time.Clock
import no.aura.compat.synchronized

// The unprefixed form is the verifier already used by AuraBox. AuraOS uses PBKDF2.
private val portablePin = Regex("(?:[0-9a-f]{24}:[0-9a-f]{64}|pbkdf2:[0-9a-f]{32}:[0-9a-f]{64})")

fun isPortableParentalPin(verifier: String): Boolean = portablePin.matches(verifier)

/** Local cooldown for one verifier. Stored separately from the verifier so reopening the app keeps the limit. */
class PinAttempts(
    private val read: (String) -> String?,
    private val write: (String, String?) -> Unit,
    private val nowMillis: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    fun verify(scope: String, check: () -> Boolean): Boolean = synchronized(this) {
        val key = "pin.attempts.$scope"
        val state = read(key).orEmpty()
        val blockedUntil = state.substringAfter(':', "").toLongOrNull() ?: 0L
        val now = nowMillis()
        if (blockedUntil > now) {
            if (blockedUntil - now > CooldownMillis) write(key, "0:${now + CooldownMillis}")
            return@synchronized false
        }
        if (check()) {
            if (state.isNotEmpty()) write(key, null)
            return@synchronized true
        }

        val attempts = (state.substringBefore(':').toIntOrNull() ?: 0).coerceIn(0, MaxFailures - 1) + 1
        write(key, if (attempts == MaxFailures) "0:${now + CooldownMillis}" else attempts.toString())
        false
    }

    private companion object {
        const val MaxFailures = 5
        const val CooldownMillis = 30_000L
    }
}

class ParentalPinAccess(
    val read: () -> String?,
    val set: (String) -> Boolean,
    val restore: (String) -> Boolean,
)
