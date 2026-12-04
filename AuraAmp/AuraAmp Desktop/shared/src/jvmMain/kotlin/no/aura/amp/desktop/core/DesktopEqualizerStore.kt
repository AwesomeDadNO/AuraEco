package no.aura.amp.desktop.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import no.aura.amp.desktop.audio.EqualizerPreset
import no.aura.amp.desktop.audio.EqualizerState
import no.aura.amp.desktop.audio.EqualizerStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Persists the user's 10-band Equalizer settings and custom named presets in `<dataDir>/equalizer.json`.
 */
class DesktopEqualizerStore(
    private val file: File = File(DesktopStorage.dataDir, "equalizer.json"),
) : EqualizerStore {
    private val _state = MutableStateFlow(loadFromDisk())
    override val state: StateFlow<EqualizerState> = _state.asStateFlow()

    override fun setEnabled(enabled: Boolean) {
        _state.value = _state.value.copy(enabled = enabled)
        saveToDisk()
    }

    override fun setPreamp(preampDb: Float) {
        _state.value = _state.value.copy(
            enabled = true,
            activePresetId = "custom_unsaved",
            preampDb = preampDb.coerceIn(-12f, 12f),
        )
        saveToDisk()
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
        saveToDisk()
    }

    override fun selectPreset(presetId: String) {
        val preset = _state.value.allPresets.firstOrNull { it.id == presetId } ?: return
        _state.value = _state.value.copy(
            enabled = presetId != "eq_flat" || _state.value.enabled,
            activePresetId = preset.id,
            preampDb = preset.preampDb,
            bands = preset.bands.take(10).let { if (it.size == 10) it else it + List(10 - it.size) { 0f } },
        )
        saveToDisk()
    }

    override fun saveCustomPreset(name: String): EqualizerPreset? {
        val clean = name.trim()
        if (clean.isBlank()) return null
        val cur = _state.value
        val id = "eq_user_${System.currentTimeMillis()}_${clean.lowercase().filter(Char::isLetterOrDigit).take(10)}"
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
        saveToDisk()
        return preset
    }

    override fun deleteCustomPreset(presetId: String) {
        val cur = _state.value
        _state.value = cur.copy(
            customPresets = cur.customPresets.filterNot { it.id == presetId },
            activePresetId = if (cur.activePresetId == presetId) "custom_unsaved" else cur.activePresetId,
        )
        saveToDisk()
    }

    override fun resetFlat() {
        _state.value = _state.value.copy(
            activePresetId = "eq_flat",
            preampDb = 0f,
            bands = List(10) { 0f },
        )
        saveToDisk()
    }

    private fun loadFromDisk(): EqualizerState {
        if (!file.isFile) return EqualizerState()
        return runCatching {
            val root = JSONObject(file.readText(Charsets.UTF_8))
            val bandsArr = root.optJSONArray("bands") ?: JSONArray()
            val bands = (0 until 10).map { idx ->
                bandsArr.optDouble(idx, 0.0).toFloat().coerceIn(-12f, 12f)
            }
            val customArr = root.optJSONArray("customPresets") ?: JSONArray()
            val customs = (0 until customArr.length()).mapNotNull { i ->
                val o = customArr.optJSONObject(i) ?: return@mapNotNull null
                val id = o.optString("id").takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val name = o.optString("name").takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val bArr = o.optJSONArray("bands") ?: JSONArray()
                val b = (0 until 10).map { j -> bArr.optDouble(j, 0.0).toFloat().coerceIn(-12f, 12f) }
                EqualizerPreset(
                    id = id,
                    name = name,
                    preampDb = o.optDouble("preampDb", 0.0).toFloat().coerceIn(-12f, 12f),
                    bands = b,
                    isBuiltIn = false,
                )
            }
            EqualizerState(
                enabled = root.optBoolean("enabled", false),
                activePresetId = root.optString("activePresetId", "eq_flat"),
                preampDb = root.optDouble("preampDb", 0.0).toFloat().coerceIn(-12f, 12f),
                bands = bands,
                customPresets = customs,
            )
        }.getOrDefault(EqualizerState())
    }

    private fun saveToDisk() {
        runCatching {
            file.parentFile?.mkdirs()
            val s = _state.value
            val root = JSONObject().apply {
                put("enabled", s.enabled)
                put("activePresetId", s.activePresetId)
                put("preampDb", s.preampDb.toDouble())
                put("bands", JSONArray().apply { s.bands.forEach { put(it.toDouble()) } })
                put(
                    "customPresets",
                    JSONArray().apply {
                        s.customPresets.forEach { p ->
                            put(
                                JSONObject().apply {
                                    put("id", p.id)
                                    put("name", p.name)
                                    put("preampDb", p.preampDb.toDouble())
                                    put("bands", JSONArray().apply { p.bands.forEach { put(it.toDouble()) } })
                                }
                            )
                        }
                    }
                )
            }
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(root.toString(2), Charsets.UTF_8)
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        }
    }
}
