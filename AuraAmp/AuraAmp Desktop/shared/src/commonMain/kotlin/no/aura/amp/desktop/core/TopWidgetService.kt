package no.aura.amp.desktop.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Modular, user-configurable widgets for the top bar (`ContextHeaderRow`).
 * Default 4 core widgets keep the top bar calm, spacious, and free of `...` truncation:
 *  1. `UP_NEXT` ("Kø · N spor") — drives the right-pane Queue panel
 *  2. `AUDIO_OUTPUT` ("Spiller på · Enhet") — combines RemotePlay & Output Device switching
 *  3. `ACTIVE_SOURCE` ("Mine favoritter" / pinned playlist) — drives the right-pane pinned playlist
 *  4. `CHARTS` ("Toppliste · Norge") — drives the right-pane Låter / Album chart view
 * Additional widgets live cleanly inside the `+ Tilpass` drawer.
 */
enum class TopWidgetType(
    val id: String,
    val label: String,
    val description: String,
) {
    UP_NEXT(
        id = "w_up_next",
        label = "Queue",
        description = "Shows next track and opens interactive queue in the right pane",
    ),
    AUDIO_OUTPUT(
        id = "w_audio_output",
        label = "Playing On",
        description = "Combines RemotePlay and audio output switching",
    ),
    ACTIVE_SOURCE(
        id = "w_active_source",
        label = "My Favorites",
        description = "Opens favorites or your pinned playlist in the right pane",
    ),
    CHARTS(
        id = "w_charts",
        label = "Top Charts",
        description = "Opens Top Songs & Albums directly in the right pane",
    ),
    MINI_PLAYER(
        id = "w_mini_player",
        label = "Mini Player",
        description = "Artist, track, and quick jump to active playback",
    ),
    REMOTE_PLAY(
        id = "w_remote_play",
        label = "RemotePlay Session",
        description = "Direct shortcut to the full RemotePlay listening session",
    ),
    LYRICS(
        id = "w_lyrics",
        label = "Lyrics",
        description = "Shows current lyric line and opens synced lyrics",
    ),
    DISCOVER_MIX(
        id = "w_discover_mix",
        label = "Discover / Mix",
        description = "One click to start a shuffled mix from your library",
    ),
    RECENT_SOURCE(
        id = "w_recent_source",
        label = "Recently Played",
        description = "Jump back to previous source, album, or artist",
    ),
    SERVER_STATUS(
        id = "w_server_status",
        label = "Server & Sources",
        description = "AuraCore, Eclipse, and media servers",
    ),
    HOME_TRENDING(
        id = "w_home_trending",
        label = "Home / Browse",
        description = "Return to the main overview",
    ),
}

fun defaultTopWidgets(): List<TopWidgetType> = listOf(
    TopWidgetType.UP_NEXT,
    TopWidgetType.AUDIO_OUTPUT,
    TopWidgetType.ACTIVE_SOURCE,
    TopWidgetType.CHARTS,
)

interface TopWidgetStore {
    val widgets: StateFlow<List<TopWidgetType>>

    fun addWidget(type: TopWidgetType)
    fun removeWidget(type: TopWidgetType)
    fun moveWidget(type: TopWidgetType, delta: Int)
    fun resetDefaults()
}

class InMemoryTopWidgetStore(
    initial: List<TopWidgetType> = defaultTopWidgets(),
) : TopWidgetStore {
    private val _widgets = MutableStateFlow(initial)
    override val widgets: StateFlow<List<TopWidgetType>> = _widgets.asStateFlow()

    override fun addWidget(type: TopWidgetType) {
        if (type in _widgets.value) return
        _widgets.value = _widgets.value + type
    }

    override fun removeWidget(type: TopWidgetType) {
        if (_widgets.value.size <= 1) return
        _widgets.value = _widgets.value.filterNot { it == type }
    }

    override fun moveWidget(type: TopWidgetType, delta: Int) {
        val list = _widgets.value.toMutableList()
        val idx = list.indexOf(type)
        if (idx < 0) return
        val target = (idx + delta).coerceIn(0, list.lastIndex)
        if (target == idx) return
        list.removeAt(idx)
        list.add(target, type)
        _widgets.value = list
    }

    override fun resetDefaults() {
        _widgets.value = defaultTopWidgets()
    }
}
