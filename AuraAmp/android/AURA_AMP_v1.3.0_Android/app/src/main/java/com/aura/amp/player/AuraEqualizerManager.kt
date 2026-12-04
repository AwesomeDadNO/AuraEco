package com.aura.amp.player

import android.content.Context
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

data class EqBand(
    val index: Int,
    val centerFreqHz: Int,
    val label: String,
    val levelMb: Int,
)

data class EqPreset(
    val name: String,
    val levelsMb: List<Int>,
    val bassBoost: Int = 0,
    val isCustom: Boolean = false,
)

data class EqState(
    val enabled: Boolean = false,
    val attached: Boolean = false,
    val minLevelMb: Int = -1500,
    val maxLevelMb: Int = 1500,
    val bands: List<EqBand> = AuraEqualizerManager.defaultBands(),
    val builtInPresets: List<EqPreset> = AuraEqualizerManager.BUILT_IN_PRESETS,
    val customPresets: List<EqPreset> = emptyList(),
    val activePresetName: String = "Flat",
    val bassBoostStrength: Int = 0, // 0..1000
)

/**
 * Hardware-backed Android AudioFX Equalizer + BassBoost attached to ExoPlayer's audioSessionId.
 * Persists enabled state, band levels, bass boost, active preset, and user-created custom named presets.
 * Works safely even before playback starts (UI remains fully configurable and syncs immediately when audio starts).
 */
object AuraEqualizerManager {
    private const val TAG = "AuraEqualizer"
    private const val PREFS = "aura_eq_prefs"
    private const val KEY_ENABLED = "eq_enabled"
    private const val KEY_ACTIVE_PRESET = "eq_active_preset"
    private const val KEY_LEVELS = "eq_levels_mb"
    private const val KEY_BASS_BOOST = "eq_bass_boost"
    private const val KEY_CUSTOM_PRESETS = "eq_custom_presets"

    private val DEFAULT_FREQS_HZ = listOf(60, 230, 910, 3600, 14000)

    val BUILT_IN_PRESETS: List<EqPreset> = listOf(
        EqPreset("Flat", listOf(0, 0, 0, 0, 0), bassBoost = 0),
        EqPreset("Aura Hi-Fi", listOf(300, 150, 0, 250, 400), bassBoost = 250),
        EqPreset("Bass Boost", listOf(650, 450, 0, 100, 200), bassBoost = 650),
        EqPreset("Rock", listOf(450, 250, -150, 300, 450), bassBoost = 300),
        EqPreset("Pop", listOf(-100, 250, 450, 250, -100), bassBoost = 150),
        EqPreset("EDM / Dance", listOf(550, 350, 0, 250, 500), bassBoost = 550),
        EqPreset("Trance", listOf(450, 200, 100, 350, 500), bassBoost = 400),
        EqPreset("Metal", listOf(500, 150, -250, 350, 500), bassBoost = 350),
        EqPreset("Vocal", listOf(-200, 0, 450, 350, 100), bassBoost = 0),
        EqPreset("Acoustic", listOf(250, 150, 200, 250, 150), bassBoost = 100),
        EqPreset("Late Night", listOf(300, 100, -150, 150, 250), bassBoost = 200),
    )

    private val lock = Any()
    @Volatile private var initialized = false
    private var appContext: Context? = null
    private var currentSessionId: Int = 0
    private var equalizer: Equalizer? = null
    private var bassBoost: BassBoost? = null

    private val _state = MutableStateFlow(EqState())
    val state: StateFlow<EqState> = _state.asStateFlow()

    fun defaultBands(levels: List<Int> = List(DEFAULT_FREQS_HZ.size) { 0 }): List<EqBand> =
        DEFAULT_FREQS_HZ.mapIndexed { idx, hz ->
            EqBand(
                index = idx,
                centerFreqHz = hz,
                label = formatFreq(hz),
                levelMb = levels.getOrElse(idx) { 0 },
            )
        }

    fun init(context: Context) {
        val app = context.applicationContext
        synchronized(lock) {
            appContext = app
            if (initialized) return
            initialized = true
            loadFromPrefsLocked(app)
        }
    }

    /** Called by AuraMediaService when ExoPlayer is created or its audio session ID changes. */
    fun attachToAudioSession(context: Context, audioSessionId: Int) {
        init(context)
        if (audioSessionId <= 0) return
        synchronized(lock) {
            if (currentSessionId == audioSessionId && equalizer != null) {
                applyToHardwareLocked()
                return
            }
            releaseHardwareLocked()
            currentSessionId = audioSessionId
            try {
                val eq = Equalizer(0, audioSessionId)
                equalizer = eq
                val range = eq.bandLevelRange
                val minMb = range.getOrNull(0)?.toInt() ?: -1500
                val maxMb = range.getOrNull(1)?.toInt() ?: 1500
                val numBands = eq.numberOfBands.toInt().coerceAtLeast(1)
                val savedLevels = _state.value.bands.map { it.levelMb }
                val hwBands = (0 until numBands).map { i ->
                    val hz = (eq.getCenterFreq(i.toShort()) / 1000).coerceAtLeast(20)
                    val mappedLevel = remapLevel(savedLevels, i, numBands).coerceIn(minMb, maxMb)
                    EqBand(index = i, centerFreqHz = hz, label = formatFreq(hz), levelMb = mappedLevel)
                }
                _state.value = _state.value.copy(
                    attached = true,
                    minLevelMb = minMb,
                    maxLevelMb = maxMb,
                    bands = hwBands,
                )
                try {
                    bassBoost = BassBoost(0, audioSessionId)
                } catch (e: Exception) {
                    Log.w(TAG, "BassBoost unavailable on session $audioSessionId: ${e.message}")
                    bassBoost = null
                }
                applyToHardwareLocked()
            } catch (e: Exception) {
                Log.w(TAG, "Equalizer attach failed for session $audioSessionId: ${e.message}")
                releaseHardwareLocked()
                _state.value = _state.value.copy(attached = false)
            }
        }
    }

    fun release() {
        synchronized(lock) {
            releaseHardwareLocked()
            currentSessionId = 0
            _state.value = _state.value.copy(attached = false)
        }
    }

    fun setEnabled(context: Context, enabled: Boolean) {
        init(context)
        synchronized(lock) {
            _state.value = _state.value.copy(enabled = enabled)
            applyToHardwareLocked()
            persistLocked(context.applicationContext)
        }
    }

    fun setBandLevel(context: Context, bandIndex: Int, levelMb: Int) {
        init(context)
        synchronized(lock) {
            val cur = _state.value
            if (bandIndex !in cur.bands.indices) return
            val clamped = levelMb.coerceIn(cur.minLevelMb, cur.maxLevelMb)
            val updatedBands = cur.bands.mapIndexed { idx, band ->
                if (idx == bandIndex) band.copy(levelMb = clamped) else band
            }
            _state.value = cur.copy(
                bands = updatedBands,
                activePresetName = "Custom",
            )
            applyToHardwareLocked()
            persistLocked(context.applicationContext)
        }
    }

    fun setBassBoost(context: Context, strength: Int) {
        init(context)
        synchronized(lock) {
            val cur = _state.value
            val clamped = strength.coerceIn(0, 1000)
            _state.value = cur.copy(
                bassBoostStrength = clamped,
                activePresetName = if (cur.activePresetName == "Flat" && clamped == 0) "Flat" else "Custom",
            )
            applyToHardwareLocked()
            persistLocked(context.applicationContext)
        }
    }

    fun applyPreset(context: Context, preset: EqPreset) {
        init(context)
        synchronized(lock) {
            val cur = _state.value
            val numBands = cur.bands.size
            val updatedBands = cur.bands.mapIndexed { idx, band ->
                val raw = remapLevel(preset.levelsMb, idx, numBands)
                band.copy(levelMb = raw.coerceIn(cur.minLevelMb, cur.maxLevelMb))
            }
            _state.value = cur.copy(
                enabled = true,
                bands = updatedBands,
                bassBoostStrength = preset.bassBoost.coerceIn(0, 1000),
                activePresetName = preset.name,
            )
            applyToHardwareLocked()
            persistLocked(context.applicationContext)
        }
    }

    fun saveCustomPreset(context: Context, rawName: String): EqPreset? {
        init(context)
        val cleanName = rawName.trim().take(32)
        if (cleanName.isBlank()) return null
        synchronized(lock) {
            val cur = _state.value
            val newPreset = EqPreset(
                name = cleanName,
                levelsMb = cur.bands.map { it.levelMb },
                bassBoost = cur.bassBoostStrength,
                isCustom = true,
            )
            val updated = cur.customPresets.filterNot { it.name.equals(cleanName, ignoreCase = true) } + newPreset
            _state.value = cur.copy(
                customPresets = updated,
                activePresetName = cleanName,
            )
            persistLocked(context.applicationContext)
            return newPreset
        }
    }

    fun deleteCustomPreset(context: Context, presetName: String) {
        init(context)
        synchronized(lock) {
            val cur = _state.value
            val updated = cur.customPresets.filterNot { it.name.equals(presetName, ignoreCase = true) }
            val nextActive = if (cur.activePresetName.equals(presetName, ignoreCase = true)) "Custom" else cur.activePresetName
            _state.value = cur.copy(
                customPresets = updated,
                activePresetName = nextActive,
            )
            persistLocked(context.applicationContext)
        }
    }

    fun resetFlat(context: Context) {
        applyPreset(context, BUILT_IN_PRESETS.first())
    }

    // ---- Internals ----

    private fun applyToHardwareLocked() {
        val cur = _state.value
        equalizer?.let { eq ->
            try {
                eq.enabled = cur.enabled
                val hwBands = eq.numberOfBands.toInt()
                cur.bands.forEachIndexed { idx, band ->
                    if (idx < hwBands) {
                        eq.setBandLevel(idx.toShort(), band.levelMb.coerceIn(cur.minLevelMb, cur.maxLevelMb).toShort())
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed applying EQ settings: ${e.message}")
            }
        }
        bassBoost?.let { bb ->
            try {
                val active = cur.enabled && cur.bassBoostStrength > 0
                bb.enabled = active
                if (bb.strengthSupported) {
                    bb.setStrength(if (active) cur.bassBoostStrength.coerceIn(0, 1000).toShort() else 0)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed applying BassBoost: ${e.message}")
            }
        }
    }

    private fun releaseHardwareLocked() {
        try { equalizer?.release() } catch (_: Exception) {}
        try { bassBoost?.release() } catch (_: Exception) {}
        equalizer = null
        bassBoost = null
    }

    private fun loadFromPrefsLocked(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val enabled = prefs.getBoolean(KEY_ENABLED, false)
        val activePreset = prefs.getString(KEY_ACTIVE_PRESET, "Flat").orEmpty().ifBlank { "Flat" }
        val bass = prefs.getInt(KEY_BASS_BOOST, 0).coerceIn(0, 1000)

        val savedLevels = try {
            val arr = JSONArray(prefs.getString(KEY_LEVELS, "[]") ?: "[]")
            (0 until arr.length()).map { arr.optInt(it, 0) }
        } catch (_: Exception) { emptyList() }

        val customPresets = try {
            val arr = JSONArray(prefs.getString(KEY_CUSTOM_PRESETS, "[]") ?: "[]")
            (0 until arr.length()).mapNotNull { i ->
                val obj = arr.optJSONObject(i) ?: return@mapNotNull null
                val name = obj.optString("name").trim()
                if (name.isBlank()) return@mapNotNull null
                val lvlArr = obj.optJSONArray("levels") ?: JSONArray()
                val lvls = (0 until lvlArr.length()).map { lvlArr.optInt(it, 0) }
                EqPreset(
                    name = name,
                    levelsMb = if (lvls.isNotEmpty()) lvls else List(5) { 0 },
                    bassBoost = obj.optInt("bassBoost", 0).coerceIn(0, 1000),
                    isCustom = true,
                )
            }
        } catch (_: Exception) { emptyList() }

        val bands = if (savedLevels.isNotEmpty()) {
            defaultBands(List(DEFAULT_FREQS_HZ.size) { idx -> remapLevel(savedLevels, idx, DEFAULT_FREQS_HZ.size) })
        } else {
            defaultBands()
        }

        _state.value = EqState(
            enabled = enabled,
            attached = equalizer != null,
            bands = bands,
            builtInPresets = BUILT_IN_PRESETS,
            customPresets = customPresets,
            activePresetName = activePreset,
            bassBoostStrength = bass,
        )
    }

    private fun persistLocked(context: Context) {
        val cur = _state.value
        val levelsJson = JSONArray().apply { cur.bands.forEach { put(it.levelMb) } }
        val customJson = JSONArray().apply {
            cur.customPresets.forEach { preset ->
                put(JSONObject().apply {
                    put("name", preset.name)
                    put("bassBoost", preset.bassBoost)
                    put("levels", JSONArray().apply { preset.levelsMb.forEach { put(it) } })
                })
            }
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_ENABLED, cur.enabled)
            .putString(KEY_ACTIVE_PRESET, cur.activePresetName)
            .putString(KEY_LEVELS, levelsJson.toString())
            .putInt(KEY_BASS_BOOST, cur.bassBoostStrength)
            .putString(KEY_CUSTOM_PRESETS, customJson.toString())
            .apply()
    }

    private fun remapLevel(source: List<Int>, targetIndex: Int, targetCount: Int): Int {
        if (source.isEmpty()) return 0
        if (source.size == targetCount) return source[targetIndex]
        if (targetCount <= 1) return source.first()
        val pos = targetIndex.toFloat() * (source.size - 1) / (targetCount - 1)
        val lo = pos.toInt().coerceIn(0, source.lastIndex)
        val hi = (lo + 1).coerceIn(0, source.lastIndex)
        val frac = pos - lo
        return (source[lo] + (source[hi] - source[lo]) * frac).toInt()
    }

    private fun formatFreq(hz: Int): String =
        if (hz >= 1000) {
            val khz = hz / 1000.0
            if (khz == khz.toInt().toDouble()) "${khz.toInt()} kHz"
            else String.format("%.1f kHz", khz)
        } else {
            "$hz Hz"
        }
}
