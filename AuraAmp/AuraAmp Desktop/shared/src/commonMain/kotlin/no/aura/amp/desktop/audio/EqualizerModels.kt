package no.aura.amp.desktop.audio

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

val EQ_BAND_LABELS = listOf(
    "60 Hz", "170 Hz", "310 Hz", "600 Hz", "1 kHz",
    "3 kHz", "6 kHz", "12 kHz", "14 kHz", "16 kHz",
)

data class EqualizerPreset(
    val id: String,
    val name: String,
    val preampDb: Float = 0f,
    val bands: List<Float> = List(10) { 0f },
    val isBuiltIn: Boolean = false,
)

data class EqualizerState(
    val enabled: Boolean = false,
    val activePresetId: String = "eq_flat",
    val preampDb: Float = 0f,
    val bands: List<Float> = List(10) { 0f },
    val customPresets: List<EqualizerPreset> = emptyList(),
) {
    val allPresets: List<EqualizerPreset>
        get() = builtInEqualizerPresets() + customPresets
}

fun builtInEqualizerPresets(): List<EqualizerPreset> = listOf(
    EqualizerPreset("eq_flat", "Flat", 0f, listOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f), isBuiltIn = true),
    EqualizerPreset("eq_bass", "Bass Boost", 1.5f, listOf(6.0f, 5.2f, 3.8f, 1.8f, 0.2f, -0.5f, 0.0f, 1.0f, 1.5f, 1.5f), isBuiltIn = true),
    EqualizerPreset("eq_vocal", "Vokal / Klarhet", 0.5f, listOf(-2.0f, -1.0f, 0.5f, 2.5f, 4.5f, 4.0f, 2.5f, 1.0f, 0.0f, -0.5f), isBuiltIn = true),
    EqualizerPreset("eq_hifi", "Studio Hi-Fi", 1.0f, listOf(2.8f, 2.0f, 0.8f, 0.0f, 0.4f, 1.2f, 2.2f, 3.0f, 3.2f, 2.5f), isBuiltIn = true),
    EqualizerPreset("eq_acoustic", "Akustisk", 0.5f, listOf(2.0f, 1.8f, 1.2f, 0.5f, 1.5f, 1.8f, 2.2f, 2.5f, 2.0f, 1.2f), isBuiltIn = true),
    EqualizerPreset("eq_electronic", "Elektronisk", 1.5f, listOf(5.0f, 4.0f, 1.5f, -0.8f, -1.0f, 1.2f, 2.5f, 4.0f, 4.5f, 4.0f), isBuiltIn = true),
    EqualizerPreset("eq_rock", "Rock", 1.0f, listOf(4.2f, 3.0f, 1.2f, -1.2f, -0.5f, 1.8f, 3.5f, 4.2f, 4.0f, 3.2f), isBuiltIn = true),
    EqualizerPreset("eq_night", "Nattmodus", -1.5f, listOf(-3.5f, -2.0f, 0.5f, 2.0f, 2.5f, 1.5f, 0.0f, -1.5f, -2.5f, -3.0f), isBuiltIn = true),
)

interface EqualizerStore {
    val state: StateFlow<EqualizerState>

    fun setEnabled(enabled: Boolean)
    fun setPreamp(preampDb: Float)
    fun setBand(index: Int, gainDb: Float)
    fun selectPreset(presetId: String)
    fun saveCustomPreset(name: String): EqualizerPreset?
    fun deleteCustomPreset(presetId: String)
    fun resetFlat()
}

class InMemoryEqualizerStore(
    initial: EqualizerState = EqualizerState(),
) : EqualizerStore {
    private val _state = MutableStateFlow(initial)
    override val state: StateFlow<EqualizerState> = _state.asStateFlow()

    override fun setEnabled(enabled: Boolean) {
        _state.value = _state.value.copy(enabled = enabled)
    }

    override fun setPreamp(preampDb: Float) {
        _state.value = _state.value.copy(
            enabled = true,
            activePresetId = "custom_unsaved",
            preampDb = preampDb.coerceIn(-12f, 12f),
        )
    }

    override fun setBand(index: Int, gainDb: Float) {
        val cur = _state.value
        if (index !in 0..9) return
        val updated = cur.bands.toMutableList().apply {
            while (size < 10) add(0f)
            this[index] = gainDb.coerceIn(-12f, 12f)
        }
        _state.value = cur.copy(
            enabled = true,
            activePresetId = "custom_unsaved",
            bands = updated,
        )
    }

    override fun selectPreset(presetId: String) {
        val preset = _state.value.allPresets.firstOrNull { it.id == presetId } ?: return
        _state.value = _state.value.copy(
            enabled = presetId != "eq_flat" || _state.value.enabled,
            activePresetId = preset.id,
            preampDb = preset.preampDb,
            bands = preset.bands.take(10).let { if (it.size == 10) it else it + List(10 - it.size) { 0f } },
        )
    }

    override fun saveCustomPreset(name: String): EqualizerPreset? {
        val clean = name.trim()
        if (clean.isBlank()) return null
        val cur = _state.value
        val id = "eq_user_${clean.lowercase().filter(Char::isLetterOrDigit).take(14)}_${cur.customPresets.size + 1}"
        val preset = EqualizerPreset(
            id = id,
            name = clean,
            preampDb = cur.preampDb,
            bands = cur.bands,
            isBuiltIn = false,
        )
        _state.value = cur.copy(
            enabled = true,
            activePresetId = id,
            customPresets = cur.customPresets.filterNot { it.name.equals(clean, ignoreCase = true) } + preset,
        )
        return preset
    }

    override fun deleteCustomPreset(presetId: String) {
        val cur = _state.value
        val remaining = cur.customPresets.filterNot { it.id == presetId }
        _state.value = cur.copy(
            customPresets = remaining,
            activePresetId = if (cur.activePresetId == presetId) "custom_unsaved" else cur.activePresetId,
        )
    }

    override fun resetFlat() {
        _state.value = _state.value.copy(
            activePresetId = "eq_flat",
            preampDb = 0f,
            bands = List(10) { 0f },
        )
    }
}
