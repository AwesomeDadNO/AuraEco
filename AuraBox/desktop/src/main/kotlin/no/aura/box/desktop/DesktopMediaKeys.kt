package no.aura.box.desktop

import androidx.compose.runtime.*
import com.sun.jna.Callback
import com.sun.jna.CallbackReference
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef.HWND
import com.sun.jna.platform.win32.WinDef.LRESULT
import com.sun.jna.platform.win32.WinUser.WindowProc
import java.awt.EventQueue
import java.awt.Window
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.io.File
import no.aura.box.jvm.JvmExtensions

internal fun interface MacMediaCallback : Callback {
    fun handle(command: Int)
}

internal interface MacMediaLibrary : Library {
    fun aura_media_start(callback: MacMediaCallback)
    fun aura_media_state(title: String, artist: String, duration: Double, position: Double, playing: Int)
    fun aura_media_stop()
}

private val macCallback = MacMediaCallback { command ->
    EventQueue.invokeLater { (DesktopPlatform.extensions as JvmExtensions).systemMusicCommand(command) }
}

@Composable
internal fun DesktopMediaKeys(window: Window, music: JvmExtensions) {
    val os = remember { System.getProperty("os.name") }
    val track = music.systemMusicState
    if (os.startsWith("Mac", ignoreCase = true)) {
        val library = remember {
            val dir = System.getProperty("compose.application.resources.dir") ?: return@remember null
            val path = File(dir, "libaurabox-media-keys.dylib")
            if (path.isFile) runCatching { Native.load(path.absolutePath, MacMediaLibrary::class.java) }.getOrNull() else null
        } ?: return
        DisposableEffect(library) {
            library.aura_media_start(macCallback)
            onDispose { library.aura_media_stop() }
        }
        LaunchedEffect(library, track?.title, track?.artist, track?.playing) {
            library.aura_media_state(track?.title.orEmpty(), track?.artist.orEmpty(),
                (track?.durationMs ?: 0L) / 1000.0, (track?.positionMs ?: 0L) / 1000.0, if (track?.playing == true) 1 else 0)
        }
    } else if (os.startsWith("Windows", ignoreCase = true)) {
        DisposableEffect(window, music) {
            var hook: WindowsMediaKeys? = null
            val listener = object : WindowAdapter() {
                override fun windowOpened(event: WindowEvent) {
                    if (hook == null) hook = runCatching { WindowsMediaKeys(window, music) }.getOrNull()
                }
            }
            window.addWindowListener(listener)
            if (window.isShowing) listener.windowOpened(WindowEvent(window, WindowEvent.WINDOW_OPENED))
            onDispose {
                window.removeWindowListener(listener)
                hook?.close()
            }
        }
    }
}

private class WindowsMediaKeys(window: Window, private val music: JvmExtensions) {
    private val user = User32.INSTANCE
    private val handle = HWND(Native.getWindowPointer(window))
    private val previous = Pointer(user.GetWindowLongPtr(handle, -4).toLong())
    private val callback = WindowProc { hwnd, message, wParam, lParam ->
        val command = if (message == 0x0319) when ((lParam.toInt() ushr 16) and 0x0fff) {
            14 -> 1 // APPCOMMAND_MEDIA_PLAY_PAUSE
            11 -> 2 // APPCOMMAND_MEDIA_NEXTTRACK
            12 -> 3 // APPCOMMAND_MEDIA_PREVIOUSTRACK
            46 -> 4 // APPCOMMAND_MEDIA_PLAY
            47 -> 5 // APPCOMMAND_MEDIA_PAUSE
            else -> 0
        } else 0
        if (command != 0 && music.systemMusicState != null) {
            EventQueue.invokeLater { music.systemMusicCommand(command) }
            LRESULT(1)
        } else user.CallWindowProc(previous, hwnd, message, wParam, lParam)
    }

    init {
        check(Pointer.nativeValue(previous) != 0L)
        check(Pointer.nativeValue(user.SetWindowLongPtr(handle, -4, CallbackReference.getFunctionPointer(callback))) != 0L)
    }

    fun close() {
        if (user.IsWindow(handle)) user.SetWindowLongPtr(handle, -4, previous)
    }
}
