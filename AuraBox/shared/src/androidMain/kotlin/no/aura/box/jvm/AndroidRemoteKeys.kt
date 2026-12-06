package no.aura.box.jvm

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.View
import android.view.inspector.WindowInspector
import android.view.inputmethod.EditorInfo
import no.aura.connect.modules.remote.RemoteKey
import java.lang.ref.WeakReference

/**
 * The TV's keys for a paired remote (a phone, tablet or computer). Keys go to AuraBox's own screen, the way the
 * TV remote's do. Volume and HOME work everywhere; media keys go to whatever plays when another app is in front.
 * An app cannot press keys inside other apps on Android, so arrows and OK only steer AuraBox itself.
 */
internal class AndroidRemoteKeys(private val app: Application) : RemoteKeys {
    @Volatile private var front: WeakReference<Activity>? = null

    init {
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) { front = WeakReference(activity) }
            override fun onActivityPaused(activity: Activity) { if (front?.get() === activity) front = null }
            override fun onActivityCreated(activity: Activity, state: Bundle?) {}
            override fun onActivityStarted(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }

    /** The activity already on screen when this was made (it was resumed before anyone listened). */
    fun attach(activity: Activity) { if (front == null && !activity.isFinishing) front = WeakReference(activity) }

    private val audio get() = app.getSystemService(AudioManager::class.java)

    override fun press(key: String, hold: Boolean): Boolean {
        val rk = RemoteKey.entries.firstOrNull { it.name.equals(key, ignoreCase = true) }
        when (rk) {
            RemoteKey.VOLUME_UP -> return volume(AudioManager.ADJUST_RAISE)
            RemoteKey.VOLUME_DOWN -> return volume(AudioManager.ADJUST_LOWER)
            RemoteKey.MUTE -> return volume(AudioManager.ADJUST_TOGGLE_MUTE)
            RemoteKey.HOME -> return runCatching {
                app.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                    .setPackage(app.packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
                true
            }.getOrDefault(false)
            else -> Unit
        }
        val code = rk?.let { KEYS[it] } ?: return false
        val activity = front?.get()
        if (activity == null) {
            // Another app is in front: media keys still reach what plays there.
            if (code !in MEDIA) return false
            val now = SystemClock.uptimeMillis()
            audio.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0))
            audio.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0))
            return true
        }
        activity.runOnUiThread {
            val now = SystemClock.uptimeMillis()
            val down = KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0)
            val longDown = if (hold) {
                KeyEvent(now, now + 500, KeyEvent.ACTION_DOWN, code, 1, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, KeyEvent.FLAG_LONG_PRESS)
            } else null
            val up = KeyEvent(now, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, code, 0)

            // VideoControls and modal dialogs on TV run inside separate Popup/Dialog windows;
            // dispatch to the topmost focused window root view first so playback overlays stay controllable.
            val popupTarget: View? = if (Build.VERSION.SDK_INT >= 29) {
                runCatching {
                    val roots = WindowInspector.getGlobalWindowViews().filter { it.isShown }
                    (roots.lastOrNull { it.hasWindowFocus() } ?: roots.lastOrNull())
                        ?.takeIf { it !== activity.window?.decorView }
                }.getOrNull()
            } else null

            if (popupTarget != null) {
                popupTarget.dispatchKeyEvent(down)
                if (longDown != null) popupTarget.dispatchKeyEvent(longDown)
                popupTarget.dispatchKeyEvent(up)
            } else {
                activity.dispatchKeyEvent(down)
                if (longDown != null) activity.dispatchKeyEvent(longDown)
                activity.dispatchKeyEvent(up)
            }
        }
        return true
    }

    private fun volume(direction: Int) = runCatching {
        audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, AudioManager.FLAG_SHOW_UI); true
    }.getOrDefault(false)

    /** Into the focused text field: its input connection first (Compose and EditText, any letter), keys as a fallback. */
    override fun type(text: String): Boolean {
        val activity = front?.get() ?: return false
        if (text.isEmpty()) return true
        activity.runOnUiThread {
            val view = activity.currentFocus ?: activity.window?.decorView?.findFocus()
            val input = view?.onCreateInputConnection(EditorInfo())
            if (input != null && input.commitText(text, 1)) return@runOnUiThread
            KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD).getEvents(text.toCharArray())
                ?.forEach { activity.dispatchKeyEvent(it) }
        }
        return true
    }

    override fun showing(): String? = if (front?.get() != null) "AuraBox" else null

    private companion object {
        val KEYS = mapOf(
            RemoteKey.UP to KeyEvent.KEYCODE_DPAD_UP, RemoteKey.DOWN to KeyEvent.KEYCODE_DPAD_DOWN,
            RemoteKey.LEFT to KeyEvent.KEYCODE_DPAD_LEFT, RemoteKey.RIGHT to KeyEvent.KEYCODE_DPAD_RIGHT,
            RemoteKey.OK to KeyEvent.KEYCODE_DPAD_CENTER, RemoteKey.BACK to KeyEvent.KEYCODE_BACK,
            RemoteKey.MENU to KeyEvent.KEYCODE_MENU, RemoteKey.SEARCH to KeyEvent.KEYCODE_SEARCH,
            RemoteKey.PLAY_PAUSE to KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, RemoteKey.REWIND to KeyEvent.KEYCODE_MEDIA_REWIND,
            RemoteKey.FORWARD to KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, RemoteKey.PREVIOUS to KeyEvent.KEYCODE_MEDIA_PREVIOUS,
            RemoteKey.NEXT to KeyEvent.KEYCODE_MEDIA_NEXT,
        )
        val MEDIA = setOf(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
            KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_MEDIA_NEXT)
    }
}
