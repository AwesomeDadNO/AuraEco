package no.aura.connect.modules.bundles

import kotlinx.serialization.Serializable

/** Stored under `AuraSnapshot.modules["amp"]`. */
@Serializable
data class AuraAmpBundle(
    val preferredAudioQuality: String = "FLAC",
    val topWidgets: List<String> = listOf("now_playing", "pinned_playlist", "queue", "output_device"),
    val pinnedPlaylistId: String? = null,
    val likedTrackIds: List<String> = emptyList(),
    val followedArtistIds: List<String> = emptyList(),
    val totalPlaybackMs: Long = 0L,
    val weekPlaybackMs: Long = 0L,
    val weekStartEpochDay: Long = 0L,
    val tracksPlayed: Int = 0,
    val updatedAt: Long = 0L,
) {
    companion object {
        const val MODULE_KEY: String = "amp"
    }
}

/** Stored under `AuraSnapshot.modules["box"]`. */
@Serializable
data class AuraBoxBundle(
    val enabledTabs: List<String> = listOf("home", "movies", "series", "sports", "music"),
    val sportsFavoriteLeagues: List<String> = emptyList(),
    val sportsFavoriteTeams: List<String> = emptyList(),
    val preferredSubtitleLang: String = "nor",
    val updatedAt: Long = 0L,
) {
    companion object {
        const val MODULE_KEY: String = "box"
    }
}

/** Stored under `AuraSnapshot.modules["home"]` (Smart home / Matter / local devices). */
@Serializable
data class AuraHomeBundle(
    val rooms: List<HomeRoom> = emptyList(),
    val scenes: List<HomeScene> = emptyList(),
    val pinnedDashboardEntities: List<String> = emptyList(),
    val cameraGridOrder: List<String> = emptyList(),
    val allowedGuestRoomIds: List<String> = emptyList(),
    val updatedAt: Long = 0L,
) {
    companion object {
        const val MODULE_KEY: String = "home"
    }
}

@Serializable
data class HomeRoom(
    val id: String,
    val name: String,
    val icon: String,
    val sortOrder: Int,
    val speakerIds: List<String> = emptyList(),
)

@Serializable
data class HomeScene(
    val id: String,
    val name: String,
    val icon: String,
    val actionsJson: String,
)

/** Stored under `AuraSnapshot.modules["speakers"]` (Multi-zone & synced multi-room speakers). */
@Serializable
data class AuraSpeakerBundle(
    val speakers: List<SavedSpeakerConfig> = emptyList(),
    val groups: List<SavedSpeakerGroup> = emptyList(),
    val updatedAt: Long = 0L,
) {
    companion object {
        const val MODULE_KEY: String = "speakers"
    }
}

@Serializable
data class SavedSpeakerConfig(
    val deviceId: String,
    val displayName: String,
    val roomId: String? = null,
    val activeOutputId: String? = null,
    val outputKind: String = "JACK_3_5MM",
    val defaultVolume: Float = 0.75f,
    val latencyOffsetMs: Int = 35,
)

@Serializable
data class SavedSpeakerGroup(
    val id: String,
    val name: String,
    val memberDeviceIds: List<String>,
    val syncMode: String = "SYNCED_MULTIROOM",
)
