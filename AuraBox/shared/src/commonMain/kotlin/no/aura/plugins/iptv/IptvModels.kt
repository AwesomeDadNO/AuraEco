package no.aura.plugins.iptv

enum class IptvSourceType(val id: String, val label: String) {
    M3U("m3u", "M3U / M3U8 spilleliste"),
    XTREAM("xtream", "Xtream Codes API"),
    HDHOMERUN("hdhomerun", "HDHomeRun (Lokal TV-tuner)");

    companion object {
        fun fromId(id: String?): IptvSourceType = entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: M3U
    }
}

data class IptvChannel(
    val id: String,
    val name: String,
    val logoUrl: String? = null,
    val streamUrl: String,
    val group: String = "Generelt",
    val tvgId: String? = null,
    val channelNumber: Int = 0,
)

data class IptvProgram(
    val title: String,
    val description: String? = null,
    val startEpochSec: Long = 0,
    val endEpochSec: Long = 0,
) {
    val progressFraction: Float
        get() {
            val now = kotlin.time.Clock.System.now().epochSeconds
            if (endEpochSec <= startEpochSec || now < startEpochSec) return 0f
            if (now >= endEpochSec) return 1f
            return (now - startEpochSec).toFloat() / (endEpochSec - startEpochSec).toFloat()
        }
}

data class IptvChannelWithEpg(
    val channel: IptvChannel,
    val currentProgram: IptvProgram? = null,
    val nextProgram: IptvProgram? = null,
)
