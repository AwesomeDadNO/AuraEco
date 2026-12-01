package no.aura.box

/**
 * The smart home on AuraCore (Home Assistant, Philips Hue, Matter, Google Nest) as the shared UI sees it.
 * Android and desktop supply it through [AuraExtensions.smartHome] while AuraBox is paired with AuraCore.
 */
interface SmartHomeLink {
    /** GET /api/v1/home: rooms, devices, scenes and recent events, or null when AuraCore cannot be reached. */
    suspend fun snapshot(): Map<String, Any?>?

    /** POST /api/v1/home/action. Returns false when AuraCore refused or could not be reached. */
    suspend fun action(id: String, action: String, value: Double? = null): Boolean
    suspend fun actionOption(id: String, action: String, option: String): Boolean = false

    /** Home events (doorbell, person, motion, sound) as they happen; returns when the stream ends. */
    suspend fun events(onEvent: suspend (Map<String, Any?>) -> Unit): Int
}
