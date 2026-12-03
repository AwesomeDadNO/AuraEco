package no.aura.box.jvm

/** AuraHome's tab in Settings → Plugins: stored per profile, so it follows the profile through AuraSync. */
internal class AuraHomeProfileSettings(private val prefs: JvmPrefs) {
    val doorbell get() = prefs.getBoolean(DoorbellKey, true)

    fun load() = PluginSettings(
        sections = listOf(
            PluginSection("alerts", "Alerts", "AuraHome needs AuraCore: it shows the rooms, lights, scenes and cameras AuraCore knows about.",
                listOf(PluginField("home.doorbell", "toggle", "Doorbell alerts",
                    "Show who is at the door on this screen when someone rings.", null, doorbell, true, emptyList()))),
        ),
        notice = null,
    )

    fun save(values: Map<String, Any?>): Pair<PluginSettings?, String?> {
        (values["home.doorbell"] as? Boolean)?.let { if (!prefs.putBoolean(DoorbellKey, it)) return null to null }
        return load() to null
    }

    companion object {
        const val DoorbellKey = "aurahome.doorbell"
    }
}
