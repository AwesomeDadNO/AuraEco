package no.aura.amp.desktop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import com.sun.jna.Callback
import com.sun.jna.Library
import com.sun.jna.Native
import java.awt.EventQueue
import java.io.File

internal fun interface MacMediaCallback : Callback {
    fun handle(command: Int)
}

internal interface MacMediaLibrary : Library {
    fun aura_media_start(callback: MacMediaCallback)
    fun aura_media_state(title: String, artist: String, duration: Double, position: Double, playing: Int)
    fun aura_media_stop()
}

private var activeCommandHandler: ((Int) -> Unit)? = null
private val macMediaCallback = MacMediaCallback { command ->
    EventQueue.invokeLater { activeCommandHandler?.invoke(command) }
}

/**
 * Connects macOS media keys (Play/Pause, Next, Previous) and Control Center Now Playing info
 * via the compiled `libauraamp-media-keys.dylib` native helper (same pattern as AuraBox).
 */
@Composable
internal fun DesktopMediaKeys(
    title: String,
    artist: String,
    durationMs: Long,
    positionMs: Long,
    isPlaying: Boolean,
    onTogglePlay: () -> Unit,
    onPlay: () -> Unit,
    onPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
) {
    val isMac = remember { System.getProperty("os.name").startsWith("Mac", ignoreCase = true) }
    if (!isMac) return

    val library = remember {
        val dir = System.getProperty("compose.application.resources.dir") ?: return@remember null
        val path = File(dir, "libauraamp-media-keys.dylib")
        if (path.isFile) runCatching { Native.load(path.absolutePath, MacMediaLibrary::class.java) }.getOrNull() else null
    } ?: return

    LaunchedEffect(onTogglePlay, onPlay, onPause, onNext, onPrevious) {
        activeCommandHandler = { command ->
            when (command) {
                1 -> onTogglePlay()
                2 -> onNext()
                3 -> onPrevious()
                4 -> onPlay()
                5 -> onPause()
            }
        }
    }

    DisposableEffect(library) {
        library.aura_media_start(macMediaCallback)
        onDispose {
            activeCommandHandler = null
            library.aura_media_stop()
        }
    }

    LaunchedEffect(library, title, artist, durationMs, isPlaying, (positionMs / 1000L)) {
        library.aura_media_state(
            title = title,
            artist = artist,
            duration = (durationMs.coerceAtLeast(0L)) / 1000.0,
            position = (positionMs.coerceAtLeast(0L)) / 1000.0,
            playing = if (isPlaying) 1 else 0,
        )
    }
}
