package com.aura.amp.data

import com.aura.amp.i18n.tr

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import com.aura.amp.ui.components.AuraNotification
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

object AuraNotificationManager {
    private const val CHANNEL_ID = "aura_app_notifications"
    private const val CHANNEL_NAME = "Aura Music & Server Updates"
    private const val NOTIF_FILE = "aura_notifications.json"

    private val _notifications = MutableStateFlow<List<AuraNotification>>(emptyList())
    val notifications: StateFlow<List<AuraNotification>> = _notifications.asStateFlow()

    fun init(context: Context) {
        createNotificationChannel(context)
        loadStoredNotifications(context)
    }

    private fun createNotificationChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                CHANNEL_NAME,
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = tr("Notifications for AMC downloads, followed artists and AuraConnect TV updates")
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
        timeLabel: String = "Just now"
    ) {
        val newNotif = AuraNotification(
            id = "notif_" + System.currentTimeMillis(),
            title = title,
            message = message,
            time = timeLabel,
            iconEmoji = iconEmoji
        )

        val updated = (listOf(newNotif) + _notifications.value).take(50)
        _notifications.value = updated
        saveStoredNotifications(context, updated)

        // Post System Notification in Status Bar
        try {
            val sysNotifManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val builder = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(title)
                .setContentText(message)
                .setStyle(NotificationCompat.BigTextStyle().bigText(message))
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setAutoCancel(true)

            sysNotifManager.notify((System.currentTimeMillis() % 10000).toInt(), builder.build())
        } catch (_: Exception) {}
    }

    fun clearAll(context: Context) {
        _notifications.value = emptyList()
        saveStoredNotifications(context, emptyList())
    }

    private fun loadStoredNotifications(context: Context) {
        try {
            val file = File(context.filesDir, NOTIF_FILE)
            if (!file.exists()) {
                // Initial welcome notification if empty
                val initial = listOf(
                    AuraNotification("1", "AuraAmp Aktiv", "Welcome! Notifications for downloads and new music are on.", "Just now", "🎧")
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
                        iconEmoji = obj.optString("iconEmoji", "🔔")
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
                })
            }
            file.writeText(arr.toString())
        } catch (_: Exception) {}
    }
}
