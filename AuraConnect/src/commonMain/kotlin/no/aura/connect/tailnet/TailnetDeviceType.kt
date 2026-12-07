package no.aura.connect.tailnet

/** Tailnet access follows the device class. The app identity is registered separately in AuraCore. */
enum class TailnetDeviceType(val coreType: String, val tag: String) {
    Desktop("DESKTOP", "tag:desktop"),
    Mobile("PHONE", "tag:mobile"),
    Tablet("TABLET", "tag:tablet");

    companion object {
        fun forAndroid(smallestWidthDp: Int, television: Boolean): TailnetDeviceType =
            if (television || smallestWidthDp >= 600) Tablet else Mobile

        fun acceptsTag(tag: String): Boolean = entries.any { it.tag == tag }

        fun fromCoreType(type: String): TailnetDeviceType? = when (type.trim().uppercase()) {
            "DESKTOP", "DESKTOP_MACOS", "DESKTOP_LINUX", "DESKTOP_WINDOWS" -> Desktop
            "PHONE", "MOBILE", "ANDROID", "IOS", "AMP", "REMOTE", "HOME" -> Mobile
            "TABLET", "TV", "ANDROID_TV", "TVOS" -> Tablet
            else -> null
        }
    }
}
