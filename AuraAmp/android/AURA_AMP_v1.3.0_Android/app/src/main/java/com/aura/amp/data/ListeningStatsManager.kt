package com.aura.amp.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

data class ListeningStatsSnapshot(
    val totalMinutes: Long = 0L,
    val thisWeekMinutes: Long = 0L,
)

data class RawListeningStatsState(
    val totalPlaybackMs: Long = 0L,
    val weekStartEpochDay: Long = 0L,
    val weekPlaybackMs: Long = 0L,
    val tracksPlayed: Int = 0,
)

/** Android persistence adapter for the shared Coretex listening-time counter. */
object ListeningStatsManager {
    private const val PREFS = "aura_listening_stats"
    private const val KEY_TOTAL_MS = "total_playback_ms"
    private const val KEY_WEEK_START = "week_start_epoch_day"
    private const val KEY_WEEK_MS = "week_playback_ms"
    private const val KEY_TRACKS_PLAYED = "tracks_played"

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

    @Synchronized
    fun recordTrackStarted(context: Context) {
        val preferences = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        preferences.edit().putInt(KEY_TRACKS_PLAYED, preferences.getInt(KEY_TRACKS_PLAYED, 0) + 1).apply()
    }

    @Synchronized
    fun readRawState(context: Context): RawListeningStatsState {
        initialize(context)
        val snap = stats.snapshot()
        val preferences = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val weekStart = preferences.getLong(KEY_WEEK_START, 0L).coerceAtLeast(0L)
        return RawListeningStatsState(
            totalPlaybackMs = snap.totalPlaybackMs.coerceAtLeast(0L),
            weekStartEpochDay = weekStart,
            weekPlaybackMs = snap.currentWeekPlaybackMs.coerceAtLeast(0L),
            tracksPlayed = preferences.getInt(KEY_TRACKS_PLAYED, 0).coerceAtLeast(0),
        )
    }

    @Synchronized
    fun mergeRemoteStats(
        context: Context,
        totalMs: Long,
        weekStartDay: Long,
        weekMs: Long,
        tracksPlayed: Int = 0,
    ): Boolean {
        initialize(context)
        val preferences = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val localTotal = preferences.getLong(KEY_TOTAL_MS, 0L).coerceAtLeast(0L)
        val localWeekStart = preferences.getLong(KEY_WEEK_START, 0L).coerceAtLeast(0L)
        val localWeekMs = preferences.getLong(KEY_WEEK_MS, 0L).coerceAtLeast(0L)
        val localTracks = preferences.getInt(KEY_TRACKS_PLAYED, 0).coerceAtLeast(0)

        val mergedTotal = maxOf(localTotal, totalMs.coerceAtLeast(0L))
        val mergedWeekStart = maxOf(localWeekStart, weekStartDay.coerceAtLeast(0L))
        val mergedWeekMs = when {
            weekStartDay > localWeekStart -> weekMs.coerceAtLeast(0L)
            weekStartDay == localWeekStart -> maxOf(localWeekMs, weekMs.coerceAtLeast(0L))
            else -> localWeekMs
        }
        val mergedTracks = maxOf(localTracks, tracksPlayed.coerceAtLeast(0))
        val changed = mergedTotal != localTotal ||
            mergedWeekStart != localWeekStart ||
            mergedWeekMs != localWeekMs ||
            mergedTracks != localTracks
        if (changed) {
            preferences.edit()
                .putLong(KEY_TOTAL_MS, mergedTotal)
                .putLong(KEY_WEEK_START, mergedWeekStart)
                .putLong(KEY_WEEK_MS, mergedWeekMs)
                .putInt(KEY_TRACKS_PLAYED, mergedTracks)
                .apply()
            publish(stats.snapshot())
        }
        return changed
    }

    private fun publish(value: AuraListeningStatsSnapshot) {
        _snapshot.value = ListeningStatsSnapshot(
            totalMinutes = value.totalPlaybackMs / 60_000L,
            thisWeekMinutes = value.currentWeekPlaybackMs / 60_000L,
        )
    }
}
