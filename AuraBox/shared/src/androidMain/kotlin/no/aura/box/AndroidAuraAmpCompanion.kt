package no.aura.box

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class AndroidAuraAmpCompanion(
    context: Context,
    private val forTv: Boolean = context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK),
) : AuraAmpCompanion {
    private val app = context.applicationContext
    private val packages = app.packageManager

    override suspend fun installed(): Boolean = withContext(Dispatchers.IO) { launchIntent() != null }

    override suspend fun widget(): AuraAmpWidgetState? = withContext(Dispatchers.IO) {
        if (forTv || packages.checkSignatures(app.packageName, phonePackage) != PackageManager.SIGNATURE_MATCH) {
            return@withContext null
        }
        runCatching {
            app.contentResolver.query(playbackUri, playbackColumns, null, null, null)?.use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                val title = cursor.getString(cursor.getColumnIndexOrThrow("title"))?.take(256).orEmpty()
                if (title.isBlank()) return@use null
                AuraAmpWidgetState(
                    title, cursor.getString(cursor.getColumnIndexOrThrow("artist"))?.take(256).orEmpty(),
                    cursor.getInt(cursor.getColumnIndexOrThrow("playing")) == 1,
                )
            }
        }.getOrNull()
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
        val playbackUri: Uri = Uri.parse("content://com.aura.amp.companion/playback")
        val playbackColumns = arrayOf("title", "artist", "playing")
    }
}
