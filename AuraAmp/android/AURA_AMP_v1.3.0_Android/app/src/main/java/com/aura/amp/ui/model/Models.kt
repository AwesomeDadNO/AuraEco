package com.aura.amp.ui.model

/**
 * Data models for AuraAmp v2 UI and state management.
 */
data class Track(
    val id: String,
    val title: String,
    val artist: String,
    val album: String = "",
    val coverUrl: String = "",
    val previewUrl: String = "",
    val streamUrl: String = "",
    val origin: String = "deezer",
    val durationSeconds: Int = 0,
    val isLiked: Boolean = false,
    val isDownloaded: Boolean = false,
    /** True when this row represents an album (its [id] is a Deezer album id), not a single track. */
    val isAlbum: Boolean = false
)

data class Playlist(
    val id: String,
    val name: String,
    val subtitle: String = "",
    val trackCount: Int = 0,
    val coverUrl: String = ""
)

data class UserStats(
    val listeningHours: Int = 20,
    val periodLabel: String = "last 24 hours"
)
