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
        label = "Kø",
        description = "Viser neste låt og åpner interaktiv kø i høyre felt",
    ),
    AUDIO_OUTPUT(
        id = "w_audio_output",
        label = "Spiller på",
        description = "Samler RemotePlay og lydutgang (Mac / Stue-TV / DAC)",
    ),
    ACTIVE_SOURCE(
        id = "w_active_source",
        label = "Mine favoritter",
        description = "Åpner favoritter eller festet spilleliste i høyre felt",
    ),
    CHARTS(
        id = "w_charts",
        label = "Toppliste · Norge",
        description = "Åpner toppliste med Låter / Album rett i høyre felt",
    ),
    MINI_PLAYER(
        id = "w_mini_player",
        label = "Mini-spiller",
        description = "Artist, låt og raskt hopp til aktiv avspilling",
    ),
    REMOTE_PLAY(
        id = "w_remote_play",
        label = "RemotePlay-økt",
        description = "Direkte snarvei til full RemotePlay-lyttesesjon",
    ),
    LYRICS(
        id = "w_lyrics",
        label = "Sangtekst",
        description = "Viser gjeldende tekstlinje og åpner synkronisert tekst",
    ),
    DISCOVER_MIX(
        id = "w_discover_mix",
        label = "Oppdag / Miks",
        description = "Ett klikk for å starte en tilfeldig miks fra biblioteket",
    ),
    RECENT_SOURCE(
        id = "w_recent_source",
        label = "Sist spilt",
        description = "Hopp tilbake til forrige kilde, album eller artist",
    ),
    SERVER_STATUS(
        id = "w_server_status",
        label = "Server & kilder",
        description = "AuraCore, Eclipse og medieservere",
    ),
    HOME_TRENDING(
        id = "w_home_trending",
        label = "Hjem / Utforsk",
        description = "Tilbake til hovedsiden",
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
