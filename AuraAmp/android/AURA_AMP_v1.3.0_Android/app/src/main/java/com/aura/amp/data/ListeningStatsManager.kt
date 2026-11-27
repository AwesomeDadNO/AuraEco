package com.aura.amp.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import no.aura.cortex.AuraListeningStats
import no.aura.cortex.AuraListeningStatsSnapshot
import no.aura.cortex.AuraListeningStatsStorage

data class ListeningStatsSnapshot(
    val totalMinutes: Long = 0L,
    val thisWeekMinutes: Long = 0L,
)

/** Android persistence adapter for the shared Coretex listening-time counter. */
object ListeningStatsManager {
    private const val PREFS = "aura_listening_stats"
    private const val KEY_TOTAL_MS = "total_playback_ms"
    private const val KEY_WEEK_START = "week_start_epoch_day"
    private const val KEY_WEEK_MS = "week_playback_ms"

    private lateinit var store: AuraListeningStatsStorage
    private lateinit var stats: AuraListeningStats
    private val _snapshot = MutableStateFlow(ListeningStatsSnapshot())
    val snapshot = _snapshot.asStateFlow()

    @Synchronized
    fun initialize(context: Context) {
        if (!::store.isInitialized) {
            val preferences = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            store = object : AuraListeningStatsStorage {
                override fun readTotalPlaybackMs(): Long = preferences.getLong(KEY_TOTAL_MS, 0L)
                override fun readWeekStartEpochDay(): Long = preferences.getLong(KEY_WEEK_START, Long.MIN_VALUE)
                override fun readWeekPlaybackMs(): Long = preferences.getLong(KEY_WEEK_MS, 0L)
                override fun write(totalPlaybackMs: Long, weekStartEpochDay: Long, weekPlaybackMs: Long) {
                    preferences.edit()
                        .putLong(KEY_TOTAL_MS, totalPlaybackMs)
                        .putLong(KEY_WEEK_START, weekStartEpochDay)
                        .putLong(KEY_WEEK_MS, weekPlaybackMs)
                        .apply()
                }
            }
            stats = AuraListeningStats(store)
        }
        publish(stats.snapshot())
    }

    @Synchronized
    fun recordPlaybackMillis(context: Context, milliseconds: Long) {
        initialize(context)
        publish(stats.recordPlayback(milliseconds))
    }

    @Synchronized
    fun refresh(context: Context) {
        initialize(context)
    }

    private fun publish(value: AuraListeningStatsSnapshot) {
        _snapshot.value = ListeningStatsSnapshot(
            totalMinutes = value.totalPlaybackMs / 60_000L,
            thisWeekMinutes = value.currentWeekPlaybackMs / 60_000L,
        )
    }
}
