package no.aura.box.ipad

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import no.aura.box.AuraAmpCompanion
import no.aura.box.AuraAmpWidgetState
import no.aura.box.auraAmpArtwork
import platform.Foundation.NSFileManager
import platform.Foundation.NSNumber
import platform.Foundation.NSURL
import platform.Foundation.NSUserDefaults
import platform.UIKit.UIApplication
import kotlin.time.Clock

private const val appGroup = "group.com.aura.amp.widget"
private const val snapshotKey = "widget.playback.v1"
private const val snapshotMaxAgeSeconds = 3_600

internal object IosAuraAmpCompanion : AuraAmpCompanion {
    private val playerUrl = NSURL(string = "auraamp-companion://player")

    override suspend fun installed(): Boolean = withContext(Dispatchers.Main) {
        UIApplication.sharedApplication.canOpenURL(playerUrl)
    }

    override fun open(): Boolean {
        val application = UIApplication.sharedApplication
        if (!application.canOpenURL(playerUrl)) return false
        application.openURL(playerUrl, options = emptyMap<Any?, Any>(), completionHandler = null)
        return true
    }

    override suspend fun widget(): AuraAmpWidgetState? {
        return withContext(Dispatchers.Default) {
            if (NSFileManager.defaultManager.containerURLForSecurityApplicationGroupIdentifier(appGroup) == null)
                return@withContext null
            val snapshot = NSUserDefaults(suiteName = appGroup).dictionaryForKey(snapshotKey) ?: return@withContext null
            val title = (snapshot["title"] as? String)?.takeIf { it.isNotBlank() && it.length <= 160 && it.none(Char::isISOControl) }
                ?: return@withContext null
            val artist = (snapshot["artist"] as? String)?.takeIf { it.length <= 160 && it.none(Char::isISOControl) }
                ?: return@withContext null
            val updatedAt = (snapshot["updatedAt"] as? NSNumber)?.doubleValue ?: return@withContext null
            val playing = (snapshot["playing"] as? NSNumber)?.boolValue ?: return@withContext null
            val age = Clock.System.now().toEpochMilliseconds() / 1_000.0 - updatedAt
            if (age !in -30.0..snapshotMaxAgeSeconds.toDouble()) return@withContext null
            AuraAmpWidgetState(title, artist, playing, auraAmpArtwork(snapshot["artwork"] as? String))
        }
    }
}
