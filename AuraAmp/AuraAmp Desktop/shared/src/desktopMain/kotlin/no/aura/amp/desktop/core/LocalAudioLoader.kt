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

    /**
     * Opens a native directory/folder picker to scan an entire folder tree for audio files.
     */
    suspend fun pickLocalAudioFolder(): List<TrackItem> = withContext(Dispatchers.IO) {
        System.setProperty("apple.awt.fileDialogForDirectories", "true")
        val dialog = FileDialog(null as Frame?, "Velg musikkmappe (AuraLibrary)", FileDialog.LOAD)
        val dir = try {
            dialog.isVisible = true
            val selectedDir = dialog.directory
            val selectedFile = dialog.file
            if (selectedFile != null && selectedDir != null) File(selectedDir, selectedFile)
            else if (selectedDir != null) File(selectedDir)
            else null
        } finally {
            dialog.dispose()
            System.setProperty("apple.awt.fileDialogForDirectories", "false")
        }
        if (dir != null && dir.exists()) {
            scanFiles(listOf(dir))
        } else {
            emptyList()
        }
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
        val meta = AudioMetadataReader.read(file)
        val stem = file.nameWithoutExtension.replace(Regex("^\\d{1,2}\\s*[-.]\\s*"), "").trim()
        val parts = stem.split(" - ", limit = 2)
        val (fallbackArtist, fallbackTitle) = if (parts.size == 2) {
            parts[0].trim() to parts[1].trim()
        } else {
            (file.parentFile?.parentFile?.name?.takeIf { it.isNotBlank() && it != "Music" } ?: "Lokal fil") to stem
        }
        val title = meta.title?.takeIf { it.isNotBlank() } ?: fallbackTitle.ifBlank { file.nameWithoutExtension }
        val artist = meta.artist?.takeIf { it.isNotBlank() } ?: fallbackArtist
        val album = meta.album?.takeIf { it.isNotBlank() }
            ?: file.parentFile?.name?.takeIf { it.isNotBlank() } ?: "Lokale filer"
        val ext = file.extension.uppercase()
        val quality = meta.qualityLabel ?: when (ext) {
            "FLAC" -> "FLAC • Tapsfri lokal fil"
            "WAV" -> "WAV • Ukomprimert PCM"
            "M4A" -> "M4A • ALAC / AAC"
            else -> "$ext • Lokal lydfil"
        }
        return TrackItem(
            id = "local:${file.absolutePath}",
            number = meta.trackNumber ?: number,
            title = title,
            artist = artist,
            album = album,
            durationSec = meta.durationSec ?: 0,
            qualityLabel = quality,
            artwork = paletteForKey("$artist|$album"),
            coverUrl = meta.coverFileUri.orEmpty(),
            localPath = file.absolutePath,
            origin = "local",
            sourceRef = file.absolutePath,
        )
    }
}
