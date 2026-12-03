package no.aura.amp.desktop.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import no.aura.amp.desktop.model.TrackItem
import no.aura.amp.desktop.model.paletteForKey
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.io.FilenameFilter

object LocalAudioLoader {
    val supportedExtensions = setOf("flac", "mp3", "wav", "m4a")

    /**
     * Opens a native macOS/Desktop file picker for FLAC/MP3/WAV/M4A files and returns parsed [TrackItem]s.
     */
    suspend fun pickLocalAudioFiles(): List<TrackItem> = withContext(Dispatchers.IO) {
        val dialog = FileDialog(null as Frame?, "Åpne lydfiler (FLAC, MP3, WAV, M4A)", FileDialog.LOAD).apply {
            isMultipleMode = true
            filenameFilter = FilenameFilter { _, name ->
                name.substringAfterLast('.', "").lowercase() in supportedExtensions
            }
        }
        val files = try {
            dialog.isVisible = true
            dialog.files.toList()
        } finally {
            dialog.dispose()
        }
        scanFiles(files)
    }

    fun scanFiles(inputs: List<File>): List<TrackItem> {
        val audioFiles = inputs.flatMap { file ->
            when {
                file.isDirectory -> file.walkTopDown().maxDepth(3).filter { it.isFile && isAudioFile(it) }.toList()
                file.isFile && isAudioFile(file) -> listOf(file)
                else -> emptyList()
            }
        }.sortedBy { it.name.lowercase() }

        return audioFiles.mapIndexed { idx, file -> toTrackItem(file, idx + 1) }
    }

    fun isAudioFile(file: File): Boolean =
        file.extension.lowercase() in supportedExtensions

    fun toTrackItem(file: File, number: Int = 1): TrackItem {
        val stem = file.nameWithoutExtension.replace(Regex("^\\d{1,2}\\s*[-.]\\s*"), "").trim()
        val parts = stem.split(" - ", limit = 2)
        val (artist, title) = if (parts.size == 2) {
            parts[0].trim() to parts[1].trim()
        } else {
            (file.parentFile?.parentFile?.name?.takeIf { it.isNotBlank() && it != "Music" } ?: "Lokal fil") to stem
        }
        val album = file.parentFile?.name?.takeIf { it.isNotBlank() } ?: "Lokale filer"
        val ext = file.extension.uppercase()
        val quality = when (ext) {
            "FLAC" -> "FLAC • Tapsfri lokal fil"
            "WAV" -> "WAV • Ukomprimert PCM"
            "M4A" -> "M4A • ALAC / AAC"
            else -> "$ext • Lokal lydfil"
        }
        return TrackItem(
            id = "local:${file.absolutePath}",
            number = number,
            title = title.ifBlank { file.nameWithoutExtension },
            artist = artist,
            album = album,
            durationSec = 0,
            qualityLabel = quality,
            artwork = paletteForKey("$artist|$album"),
            localPath = file.absolutePath,
            origin = "local",
            sourceRef = file.absolutePath,
        )
    }
}
