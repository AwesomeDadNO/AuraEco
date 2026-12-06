package no.aura.box

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class AndroidAuraAmpCompanion(
    context: Context,
    private val forTv: Boolean = context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK),
) : AuraAmpCompanion {
    private val app = context.applicationContext
    private val packages = app.packageManager
    private val targetPackage = if (forTv) tvPackage else phonePackage
    private val playbackUri = Uri.parse("content://$targetPackage.companion/playback")

    private fun trustedCompanion() = packages.checkSignatures(app.packageName, targetPackage) == PackageManager.SIGNATURE_MATCH

    override suspend fun installed(): Boolean = withContext(Dispatchers.IO) { launchIntent() != null }

    override suspend fun widget(): AuraAmpWidgetState? = withContext(Dispatchers.IO) {
        if (!trustedCompanion()) return@withContext null
        runCatching {
            app.contentResolver.query(playbackUri, playbackColumns, null, null, null)?.use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                val title = cursor.getString(cursor.getColumnIndexOrThrow("title"))?.take(256).orEmpty()
                if (title.isBlank()) return@use null
                fun text(column: String) = cursor.getColumnIndex(column).takeIf { it >= 0 }?.let(cursor::getString)
                fun longVal(column: String) = cursor.getColumnIndex(column).takeIf { it >= 0 }?.let(cursor::getLong) ?: 0L
                fun intVal(column: String) = cursor.getColumnIndex(column).takeIf { it >= 0 }?.let(cursor::getInt) ?: 0
                val upcoming = (1..2).mapNotNull { index ->
                    val track = text("next${index}_title")?.take(256)?.takeIf(String::isNotBlank) ?: return@mapNotNull null
                    AuraAmpUpcomingTrack(
                        title = track,
                        artist = text("next${index}_artist").orEmpty().take(256),
                        artwork = auraAmpArtwork(text("next${index}_artwork")),
                        durationMs = longVal("next${index}_duration_ms"),
                    )
                }
                AuraAmpWidgetState(
                    title = title,
                    artist = cursor.getString(cursor.getColumnIndexOrThrow("artist"))?.take(256).orEmpty(),
                    playing = cursor.getInt(cursor.getColumnIndexOrThrow("playing")) == 1,
                    artwork = auraAmpArtwork(cursor.getColumnIndex("artwork").takeIf { it >= 0 }?.let(cursor::getString)),
                    canControl = cursor.getColumnIndex("transport").let { it >= 0 && cursor.getInt(it) == 1 },
                    upcoming = upcoming,
                    playlist = text("playlist")?.take(256)?.takeIf(String::isNotBlank),
                    positionMs = longVal("position_ms"),
                    durationMs = longVal("duration_ms"),
                    playlistTrackCount = intVal("playlist_count"),
                )
            }
        }.getOrNull()
    }

    override suspend fun control(action: AuraAmpAction): Boolean = withContext(Dispatchers.IO) {
        trustedCompanion() && runCatching {
            app.contentResolver.call(playbackUri, action.command, null, Bundle.EMPTY)?.getBoolean("accepted") == true
        }.getOrDefault(false)
    }

    override fun open(): Boolean {
        val intent = launchIntent() ?: return false
        return runCatching { app.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
    }

    private fun launchIntent(): Intent? =
        if (forTv) packages.getLeanbackLaunchIntentForPackage(tvPackage)
        else packages.getLaunchIntentForPackage(phonePackage)

    private companion object {
        const val phonePackage = "com.aura.amp"
        const val tvPackage = "no.aura.amp.tv"
        val playbackColumns = arrayOf(
            "title", "artist", "playing", "artwork", "transport", "playlist",
            "position_ms", "duration_ms", "playlist_count",
            "next1_title", "next1_artist", "next1_artwork", "next1_duration_ms",
            "next2_title", "next2_artist", "next2_artwork", "next2_duration_ms",
        )
    }
}
