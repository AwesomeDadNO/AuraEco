package com.aura.amp.data

import com.aura.amp.i18n.tr

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.aura.amp.MainActivity
import com.aura.amp.R
import com.aura.amp.repository.DeezerApi
import com.aura.amp.ui.components.AuraNotification
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object AuraNotificationManager {
    private const val CHANNEL_ID = "aura_app_notifications"
    private const val CHANNEL_NAME = "Aura Music & New Releases"
    private const val NOTIF_FILE = "aura_notifications.json"
    private const val RELEASE_PREFS = "aura_release_alerts"
    private const val KEY_LAST_CHECK_MS = "last_release_check_ms"
    private const val CHECK_INTERVAL_MS = 30L * 60 * 1000L

    private val _notifications = MutableStateFlow<List<AuraNotification>>(emptyList())
    val notifications: StateFlow<List<AuraNotification>> = _notifications.asStateFlow()

    private val _unreadCount = MutableStateFlow(0)
    val unreadCount: StateFlow<Int> = _unreadCount.asStateFlow()

    fun init(context: Context) {
        createNotificationChannel(context)
        loadStoredNotifications(context)
    }

    fun hasNotificationPermission(context: Context): Boolean {
        val runtimeGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else true
        return runtimeGranted && NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    fun markAllRead() {
        _unreadCount.value = 0
    }

    private fun createNotificationChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                CHANNEL_NAME,
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = tr("Notifications for new releases from followed artists, downloads and AuraConnect updates")
            }
            val sysNotifManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            sysNotifManager.createNotificationChannel(channel)
        }
    }

    fun postNotification(
        context: Context,
        title: String,
        message: String,
        iconEmoji: String = "🔔",
        timeLabel: String = "Just now",
        artistName: String = "",
        albumId: String = "",
        coverUrl: String = "",
    ) {
        createNotificationChannel(context)
        val newNotif = AuraNotification(
            id = "notif_${System.currentTimeMillis()}_${(0..999).random()}",
            title = title,
            message = message,
            time = timeLabel,
            iconEmoji = iconEmoji,
            artistName = artistName,
            albumId = albumId,
            coverUrl = coverUrl,
        )

        val updated = (listOf(newNotif) + _notifications.value).take(50)
        _notifications.value = updated
        _unreadCount.value = (_unreadCount.value + 1).coerceAtMost(99)
        saveStoredNotifications(context, updated)

        // Post System Notification in Status Bar when permitted
        if (!hasNotificationPermission(context)) return
        try {
            val openIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val pendingIntent = PendingIntent.getActivity(
                context,
                newNotif.id.hashCode(),
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val sysNotifManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val builder = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(title)
                .setContentText(message)
                .setStyle(NotificationCompat.BigTextStyle().bigText(message))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setContentIntent(pendingIntent)
                .setAutoCancel(true)

            sysNotifManager.notify((System.currentTimeMillis() % 100000).toInt(), builder.build())
        } catch (_: Exception) {}
    }

    /**
     * Checks Deezer for new singles, EPs, and albums from artists the user follows.
     * - First check for an artist notifies about releases from the last 30 days and records all older releases as seen.
     * - Subsequent checks immediately notify on any unseen release!
     * Returns the number of new release alerts posted.
     */
    suspend fun checkFollowedArtistsNewReleases(context: Context, force: Boolean = false): Int = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        init(app)
        FollowManager.init(app)
        val followed = FollowManager.followedArtists.value
        if (followed.isEmpty()) return@withContext 0

        val prefs = app.getSharedPreferences(RELEASE_PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val lastCheck = prefs.getLong(KEY_LAST_CHECK_MS, 0L)
        if (!force && lastCheck > 0L && now - lastCheck < CHECK_INTERVAL_MS) {
            return@withContext 0
        }
        prefs.edit().putLong(KEY_LAST_CHECK_MS, now).apply()

        val cutoffDate = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(now - 30L * 24 * 60 * 60 * 1000L))
        var newAlerts = 0

        for (artist in followed.take(25)) {
            val deezerArtistId = artist.id.takeIf { it.isNotBlank() && it.all(Char::isDigit) }
                ?: DeezerApi.findArtistId(artist.name)
                ?: continue
            val releases = DeezerApi.latestArtistReleases(deezerArtistId, artist.name)
                .filter { it.id.isNotBlank() }
                .sortedByDescending { it.releaseDate }
            if (releases.isEmpty()) continue

            val seenKey = "seen_$deezerArtistId"
            val hadSeenBefore = prefs.contains(seenKey)
            val seenIds = prefs.getStringSet(seenKey, emptySet()).orEmpty().toMutableSet()

            val toNotify = if (!hadSeenBefore) {
                // First time checking this artist: notify on up to 2 releases from the last 30 days
                releases.filter { it.releaseDate.isNotBlank() && it.releaseDate >= cutoffDate }.take(2)
            } else {
                releases.filter { it.id !in seenIds }.take(3)
            }

            toNotify.forEach { rel ->
                val typeLabel = when (rel.type.lowercase()) {
                    "single" -> "Singel"
                    "ep" -> "EP"
                    else -> "Album"
                }
                val dateSuffix = if (rel.releaseDate.isNotBlank()) " • ${rel.releaseDate}" else ""
                postNotification(
                    context = app,
                    title = "Ny musikk fra ${artist.name}",
                    message = "«${rel.title}» ($typeLabel$dateSuffix) er ute nå!",
                    iconEmoji = "🎵",
                    timeLabel = rel.releaseDate.ifBlank { "Nå" },
                    artistName = artist.name,
                    albumId = rel.id,
                    coverUrl = rel.cover.ifBlank { artist.cover },
                )
                newAlerts++
            }

            // Record all fetched release IDs so we don't duplicate alerts
            seenIds.addAll(releases.map { it.id })
            prefs.edit().putStringSet(seenKey, seenIds).apply()
        }
        newAlerts
    }

    fun clearAll(context: Context) {
        _notifications.value = emptyList()
        _unreadCount.value = 0
        saveStoredNotifications(context, emptyList())
    }

    private fun loadStoredNotifications(context: Context) {
        try {
            val file = File(context.filesDir, NOTIF_FILE)
            if (!file.exists()) {
                val initial = listOf(
                    AuraNotification("1", "AuraAmp Aktiv", "Varsler for nye utgivelser fra fulgte artister og nedlastinger er aktivert.", "Nå", "🎧")
                )
                _notifications.value = initial
                saveStoredNotifications(context, initial)
                return
            }
            val jsonText = file.readText()
            val arr = JSONArray(jsonText)
            val list = mutableListOf<AuraNotification>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                list.add(
                    AuraNotification(
                        id = obj.optString("id"),
                        title = obj.optString("title"),
                        message = obj.optString("message"),
                        time = obj.optString("time", "Nylig"),
                        iconEmoji = obj.optString("iconEmoji", "🔔"),
                        artistName = obj.optString("artistName", ""),
                        albumId = obj.optString("albumId", ""),
                        coverUrl = obj.optString("coverUrl", ""),
                    )
                )
            }
            _notifications.value = list
        } catch (_: Exception) {}
    }

    private fun saveStoredNotifications(context: Context, list: List<AuraNotification>) {
        try {
            val file = File(context.filesDir, NOTIF_FILE)
            val arr = JSONArray()
            list.forEach { item ->
                arr.put(JSONObject().apply {
                    put("id", item.id)
                    put("title", item.title)
                    put("message", item.message)
                    put("time", item.time)
                    put("iconEmoji", item.iconEmoji)
                    put("artistName", item.artistName)
                    put("albumId", item.albumId)
                    put("coverUrl", item.coverUrl)
                })
            }
            file.writeText(arr.toString())
        } catch (_: Exception) {}
    }
}
