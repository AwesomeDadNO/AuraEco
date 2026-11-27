package com.aura.amp.data

import com.aura.amp.ui.model.Track
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class ArtistRef(val name: String, val cover: String, val id: String = "")

/** Sub-pages under an artist ("Show all"). */
enum class ArtistSection { POPULAR, DISCOGRAPHY, VIDEOS, EVENTS }

/** A detail page shown over the tabs. */
sealed class Detail {
    data class Artist(val name: String, val cover: String, val id: String = "") : Detail()
    data class Album(val album: Track) : Detail()
    data class ArtistMore(val name: String, val cover: String, val section: ArtistSection, val filter: String = "", val id: String = "") : Detail()
}

/**
 * Back stack for detail pages (artist ↔ album ↔ "Show all" pages), so Back always returns to where you came from.
 * Selecting a bottom-nav tab clears it.
 */
object DetailNavigator {
    private val _stack = MutableStateFlow<List<Detail>>(emptyList())
    val stack: StateFlow<List<Detail>> = _stack.asStateFlow()

    fun push(d: Detail) {
        // Re-opening the page that's already on top is a no-op.
        if (_stack.value.lastOrNull() == d) return
        _stack.value = _stack.value + d
    }

    fun openAlbum(album: Track) = push(Detail.Album(album))

    fun pop(): Boolean {
        if (_stack.value.isEmpty()) return false
        _stack.value = _stack.value.dropLast(1)
        return true
    }

    fun clear() { _stack.value = emptyList() }
}

/** Kept for existing callers: opening an artist pushes it on the [DetailNavigator] stack. */
object ArtistNavigator {
    private val _current = MutableStateFlow<ArtistRef?>(null)
    val current: StateFlow<ArtistRef?> = _current.asStateFlow()

    fun open(name: String, cover: String = "", id: String = "") {
        if (name.isBlank()) return
        DetailNavigator.push(Detail.Artist(name, cover, id))
    }

    fun close() { DetailNavigator.pop() }
}
