package no.aura.box

// The unprefixed form is the verifier already used by AuraBox. AuraOS uses PBKDF2.
private val portablePin = Regex("(?:[0-9a-f]{24}:[0-9a-f]{64}|pbkdf2:[0-9a-f]{32}:[0-9a-f]{64})")

fun isPortableParentalPin(verifier: String): Boolean = portablePin.matches(verifier)

class ParentalPinAccess(
    val read: () -> String?,
    val set: (String) -> Boolean,
    val restore: (String) -> Boolean,
)
