package no.aura.box

import kotlin.concurrent.Volatile

/**
 * AuraStore's developer switch. Release builds never set [available], so they keep the v1 rule:
 * plugins only on public HTTPS domains. Debug and preview builds may show the switch, and with it on
 * AuraStore also reaches plugins on this computer and the home network, over http as well.
 */
object AuraStoreDeveloper {
    /** Set once at start by the app: true in debug and preview builds. */
    @Volatile var available = false

    /** The switch itself; AuraStore loads and saves it. Only has an effect while [available]. */
    @Volatile var localPlugins = false
        get() = field && available
}
