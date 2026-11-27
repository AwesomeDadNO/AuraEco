package com.aura.amp.ui.components

import com.aura.amp.ui.model.Track
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

object ContextMenuNavigator {
    private val _currentTrack = MutableStateFlow<Track?>(null)
    val currentTrack: StateFlow<Track?> = _currentTrack.asStateFlow()

    /** The user playlist the menu was opened from, so it can offer "Remove from this playlist". */
    private val _playlistId = MutableStateFlow<String?>(null)
    val playlistId: StateFlow<String?> = _playlistId.asStateFlow()

    fun open(track: Track, fromPlaylistId: String? = null) {
        _playlistId.value = fromPlaylistId
        _currentTrack.value = track
    }

    fun close() {
        _currentTrack.value = null
        _playlistId.value = null
    }
}
