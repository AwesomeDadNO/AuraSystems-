package no.aura.amp.desktop.core

import java.io.File
import java.io.RandomAccessFile
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

data class AudioFileMetadata(
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val trackNumber: Int? = null,
    val durationSec: Int? = null,
    val qualityLabel: String? = null,
    val coverFileUri: String? = null,
)

/**
 * Lightweight zero-dependency binary metadata & embedded album-art reader for:
 *  - MP3 (ID3v2.3 / ID3v2.4: TIT2, TPE1, TALB, TRCK, APIC embedded cover; ID3v1 fallback)
 *  - FLAC (STREAMINFO sample rate/bit depth/duration, VORBIS_COMMENT tags, METADATA_BLOCK_PICTURE cover)
 */
object AudioMetadataReader {
    private val artworkCacheDir: File by lazy {
        File(DesktopStorage.dataDir, "cache/artwork").apply { mkdirs() }
    }

    fun read(file: File, cacheDir: File = artworkCacheDir): AudioFileMetadata {
        val override = LocalMetadataStore.get(file.absolutePath)
        if (!file.isFile || file.length() < 16) {
            return if (override != null) {
                AudioFileMetadata(title = override.title, artist = override.artist, album = override.album)
            } else AudioFileMetadata()
        }
        val parsed = runCatching {
            when (file.extension.lowercase()) {
                "mp3" -> readMp3Id3(file, cacheDir)
                "flac" -> readFlac(file, cacheDir)
                "wav" -> readWav(file)
                else -> AudioFileMetadata()
            }
        }.getOrDefault(AudioFileMetadata())
        return if (override != null) {
            parsed.copy(
                title = override.title.ifBlank { parsed.title },
                artist = override.artist.ifBlank { parsed.artist },
                album = override.album.ifBlank { parsed.album },
            )
        } else parsed
    }

    // ---- MP3 ID3v2.3 / ID3v2.4 + ID3v1 -------------------------------------------------------

    private fun readMp3Id3(file: File, cacheDir: File): AudioFileMetadata {
        var title: String? = null
        var artist: String? = null
        var album: String? = null
        var trackNum: Int? = null
        var coverUri: String? = null

        var durationSec: Int? = null

        RandomAccessFile(file, "r").use { raf ->
            val header = ByteArray(10)
            if (raf.read(header) == 10 &&
                header[0] == 'I'.code.toByte() &&
                header[1] == 'D'.code.toByte() &&
                header[2] == '3'.code.toByte()
            ) {
                val major = header[3].toInt() and 0xFF
                val flags = header[5].toInt() and 0xFF
                val tagSize = syncSafeInt(header, 6)
                val limit = minOf(file.length(), 10L + tagSize.toLong())

                // Skip extended header if present (bit 6)
                if ((flags and 0x40) != 0 && major in 3..4) {
                    val extSizeBuf = ByteArray(4)
                    if (raf.read(extSizeBuf) == 4) {
                        val extSize = if (major == 4) syncSafeInt(extSizeBuf, 0) - 4 else bigEndianInt(extSizeBuf, 0)
                        if (extSize > 0) raf.seek((raf.filePointer + extSize).coerceAtMost(limit))
                    }
                }

                if (major in 3..4) {
                    val frameHeader = ByteArray(10)
                    while (raf.filePointer + 10 <= limit) {
                        if (raf.read(frameHeader) != 10) break
                        if (frameHeader[0] == 0.toByte()) break
                        val frameId = String(frameHeader, 0, 4, StandardCharsets.ISO_8859_1)
                        val frameSize = if (major == 4) syncSafeInt(frameHeader, 4) else bigEndianInt(frameHeader, 4)
                        if (frameSize <= 0 || raf.filePointer + frameSize > limit || frameSize > 16 * 1024 * 1024) break

                        when (frameId) {
                            "TIT2", "TPE1", "TPE2", "TALB", "TRCK" -> {
                                val data = ByteArray(frameSize)
                                raf.readFully(data)
                                val text = decodeId3Text(data).trim()
                                if (text.isNotEmpty()) {
                                    when (frameId) {
                                        "TIT2" -> if (title == null) title = text
                                        "TPE1" -> if (artist == null) artist = text
                                        "TPE2" -> if (artist == null) artist = text
                                        "TALB" -> if (album == null) album = text
                                        "TRCK" -> trackNum = text.substringBefore('/').toIntOrNull()
                                    }
                                }
                            }
                            "APIC" -> {
                                if (coverUri == null) {
                                    val data = ByteArray(frameSize)
                                    raf.readFully(data)
                                    extractApicImage(data)?.let { (ext, bytes) ->
                                        coverUri = writeArtworkCache(cacheDir, bytes, ext)
                                    }
                                } else {
                                    raf.seek(raf.filePointer + frameSize)
                                }
                            }
                            else -> raf.seek(raf.filePointer + frameSize)
                        }
                    }
                }
            }

            // ID3v1 fallback at EOF (last 128 bytes)
            if ((title == null || artist == null || album == null) && file.length() >= 128) {
                raf.seek(file.length() - 128)
                val v1 = ByteArray(128)
                raf.readFully(v1)
                if (v1[0] == 'T'.code.toByte() && v1[1] == 'A'.code.toByte() && v1[2] == 'G'.code.toByte()) {
                    fun field(off: Int, len: Int) =
                        String(v1, off, len, StandardCharsets.ISO_8859_1).trim { it <= ' ' || it == '\u0000' }.ifBlank { null }
                    if (title == null) title = field(3, 30)
                    if (artist == null) artist = field(33, 30)
                    if (album == null) album = field(63, 30)
                }
            }

            // Estimate duration from MP3 frame header if available
            durationSec = estimateMp3Duration(raf, file.length())
        }

        return AudioFileMetadata(
            title = title,
            artist = artist,
            album = album,
            trackNumber = trackNum,
            durationSec = durationSec,
            coverFileUri = coverUri,
        )
    }

    private fun estimateMp3Duration(raf: RandomAccessFile, fileLength: Long): Int? {
        return runCatching {
            raf.seek(0)
            val buf = ByteArray(8192)
            val read = raf.read(buf)
            var offset = 0
            if (read >= 10 && buf[0] == 'I'.code.toByte() && buf[1] == 'D'.code.toByte() && buf[2] == '3'.code.toByte()) {
                val tagSize = syncSafeInt(buf, 6)
                offset = 10 + tagSize
            }
            if (offset >= fileLength) return null
            raf.seek(offset.toLong())
            val frameHdr = ByteArray(4)
            if (raf.read(frameHdr) != 4) return null
            if ((frameHdr[0].toInt() and 0xFF) == 0xFF && (frameHdr[1].toInt() and 0xE0) == 0xE0) {
                val layer = (frameHdr[1].toInt() ushr 1) and 0x03
                val bitrateIdx = (frameHdr[2].toInt() ushr 4) and 0x0F
                val bitrates = intArrayOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 0)
                val kbps = bitrates.getOrNull(bitrateIdx) ?: 128
                if (kbps > 0) {
                    val audioBytes = fileLength - offset
                    ((audioBytes * 8) / (kbps * 1000)).toInt().coerceAtLeast(1)
                } else null
            } else null
        }.getOrNull()
    }

    private fun readWav(file: File): AudioFileMetadata {
        return runCatching {
            var durationSec: Int? = null

        RandomAccessFile(file, "r").use { raf ->
                val hdr = ByteArray(12)
                if (raf.read(hdr) != 12) return AudioFileMetadata()
                if (String(hdr, 0, 4, StandardCharsets.ISO_8859_1) != "RIFF" ||
                    String(hdr, 8, 4, StandardCharsets.ISO_8859_1) != "WAVE") return AudioFileMetadata()
                var byteRate = 0
                var dataSize = 0L
                val chunkHdr = ByteArray(8)
                while (raf.filePointer + 8 <= file.length()) {
                    if (raf.read(chunkHdr) != 8) break
                    val chunkId = String(chunkHdr, 0, 4, StandardCharsets.ISO_8859_1)
                    val chunkSize = (chunkHdr[4].toInt() and 0xFF) or
                        ((chunkHdr[5].toInt() and 0xFF) shl 8) or
                        ((chunkHdr[6].toInt() and 0xFF) shl 16) or
                        ((chunkHdr[7].toInt() and 0xFF) shl 24)
                    if (chunkId == "fmt " && chunkSize >= 16) {
                        val fmt = ByteArray(chunkSize)
                        raf.readFully(fmt)
                        byteRate = (fmt[8].toInt() and 0xFF) or
                            ((fmt[9].toInt() and 0xFF) shl 8) or
                            ((fmt[10].toInt() and 0xFF) shl 16) or
                            ((fmt[11].toInt() and 0xFF) shl 24)
                    } else if (chunkId == "data") {
                        dataSize = chunkSize.toLong()
                        break
                    } else {
                        raf.seek(raf.filePointer + chunkSize)
                    }
                }
                val duration = if (byteRate > 0 && dataSize > 0) (dataSize / byteRate).toInt().coerceAtLeast(1) else null
                AudioFileMetadata(durationSec = duration, qualityLabel = "WAV • PCM")
            }
        }.getOrDefault(AudioFileMetadata())
    }

    private fun decodeId3Text(data: ByteArray): String {
        if (data.isEmpty()) return ""
        val encoding = data[0].toInt() and 0xFF
        val payload = data.copyOfRange(1, data.size)
        val raw = when (encoding) {
            0 -> String(payload, StandardCharsets.ISO_8859_1)
            1 -> String(payload, StandardCharsets.UTF_16)
            2 -> String(payload, StandardCharsets.UTF_16BE)
            3 -> String(payload, StandardCharsets.UTF_8)
            else -> String(payload, StandardCharsets.UTF_8)
        }
        return raw.substringBefore('\u0000').trim()
    }

    private fun extractApicImage(data: ByteArray): Pair<String, ByteArray>? {
        if (data.size < 8) return null
        val encoding = data[0].toInt() and 0xFF
        var pos = 1
        // MIME type (null-terminated ISO-8859-1)
        val mimeStart = pos
        while (pos < data.size && data[pos] != 0.toByte()) pos++
        val mime = String(data, mimeStart, pos - mimeStart, StandardCharsets.ISO_8859_1).lowercase()
        pos++ // skip null
        if (pos >= data.size) return null
        pos++ // skip picture type byte
        // Description (null-terminated according to encoding: 1 byte for ISO/UTF-8, 2 bytes for UTF-16)
        if (encoding == 1 || encoding == 2) {
            while (pos + 1 < data.size && !(data[pos] == 0.toByte() && data[pos + 1] == 0.toByte())) pos += 2
            pos += 2
        } else {
            while (pos < data.size && data[pos] != 0.toByte()) pos++
            pos++
        }
        if (pos >= data.size) return null
        val imageBytes = data.copyOfRange(pos, data.size)
        if (imageBytes.size < 32) return null
        val ext = when {
            "png" in mime || (imageBytes[0] == 0x89.toByte() && imageBytes[1] == 0x50.toByte()) -> "png"
            else -> "jpg"
        }
        return ext to imageBytes
    }

    // ---- FLAC STREAMINFO + VORBIS_COMMENT + METADATA_BLOCK_PICTURE ---------------------------

    private fun readFlac(file: File, cacheDir: File): AudioFileMetadata {
        var title: String? = null
        var artist: String? = null
        var album: String? = null
        var trackNum: Int? = null
        var durationSec: Int? = null
        var qualityLabel: String? = null
        var coverUri: String? = null

        RandomAccessFile(file, "r").use { raf ->
            val magic = ByteArray(4)
            if (raf.read(magic) != 4 || String(magic, StandardCharsets.ISO_8859_1) != "fLaC") {
                return AudioFileMetadata()
            }
            var isLast = false
            val blockHdr = ByteArray(4)
            while (!isLast && raf.filePointer + 4 <= file.length()) {
                if (raf.read(blockHdr) != 4) break
                val first = blockHdr[0].toInt() and 0xFF
                isLast = (first and 0x80) != 0
                val blockType = first and 0x7F
                val length = ((blockHdr[1].toInt() and 0xFF) shl 16) or
                    ((blockHdr[2].toInt() and 0xFF) shl 8) or
                    (blockHdr[3].toInt() and 0xFF)
                if (length < 0 || raf.filePointer + length > file.length() || length > 20 * 1024 * 1024) break

                when (blockType) {
                    0 -> { // STREAMINFO (34 bytes)
                        val info = ByteArray(length)
                        raf.readFully(info)
                        if (info.size >= 18) {
                            val sampleRate = ((info[10].toInt() and 0xFF) shl 12) or
                                ((info[11].toInt() and 0xFF) shl 4) or
                                ((info[12].toInt() and 0xF0) ushr 4)
                            val bps = (((info[12].toInt() and 0x01) shl 4) or ((info[13].toInt() and 0xF0) ushr 4)) + 1
                            val totalSamples = ((info[13].toLong() and 0x0FL) shl 32) or
                                ((info[14].toLong() and 0xFFL) shl 24) or
                                ((info[15].toLong() and 0xFFL) shl 16) or
                                ((info[16].toLong() and 0xFFL) shl 8) or
                                (info[17].toLong() and 0xFFL)
                            if (sampleRate > 0) {
                                if (totalSamples > 0) durationSec = (totalSamples / sampleRate).toInt().coerceAtLeast(1)
                                val khz = if (sampleRate % 1000 == 0) "${sampleRate / 1000} kHz" else "${((sampleRate / 100.0).toInt() / 10.0)} kHz"
                                qualityLabel = "FLAC $bps-bit • $khz"
                            }
                        }
                    }
                    4 -> { // VORBIS_COMMENT
                        val data = ByteArray(length)
                        raf.readFully(data)
                        parseVorbisComments(data).forEach { (k, v) ->
                            when (k.uppercase()) {
                                "TITLE" -> if (title == null) title = v
                                "ARTIST" -> if (artist == null) artist = v
                                "ALBUMARTIST" -> if (artist == null) artist = v
                                "ALBUM" -> if (album == null) album = v
                                "TRACKNUMBER" -> trackNum = v.substringBefore('/').toIntOrNull()
                            }
                        }
                    }
                    6 -> { // METADATA_BLOCK_PICTURE
                        if (coverUri == null) {
                            val data = ByteArray(length)
                            raf.readFully(data)
                            extractFlacPicture(data)?.let { (ext, bytes) ->
                                coverUri = writeArtworkCache(cacheDir, bytes, ext)
                            }
                        } else {
                            raf.seek(raf.filePointer + length)
                        }
                    }
                    else -> raf.seek(raf.filePointer + length)
                }
            }
        }

        return AudioFileMetadata(
            title = title,
            artist = artist,
            album = album,
            trackNumber = trackNum,
            durationSec = durationSec,
            qualityLabel = qualityLabel,
            coverFileUri = coverUri,
        )
    }

    private fun parseVorbisComments(data: ByteArray): List<Pair<String, String>> {
        val out = mutableListOf<Pair<String, String>>()
        if (data.size < 8) return out
        var pos = 0
        val vendorLen = littleEndianInt(data, pos); pos += 4
        if (vendorLen < 0 || pos + vendorLen + 4 > data.size) return out
        pos += vendorLen
        val count = littleEndianInt(data, pos); pos += 4
        for (i in 0 until count.coerceIn(0, 256)) {
            if (pos + 4 > data.size) break
            val len = littleEndianInt(data, pos); pos += 4
            if (len < 0 || pos + len > data.size) break
            val entry = String(data, pos, len, StandardCharsets.UTF_8)
            pos += len
            val eq = entry.indexOf('=')
            if (eq > 0) out.add(entry.substring(0, eq) to entry.substring(eq + 1).trim())
        }
        return out
    }

    private fun extractFlacPicture(data: ByteArray): Pair<String, ByteArray>? {
        if (data.size < 32) return null
        var pos = 4 // skip picture type
        val mimeLen = bigEndianInt(data, pos); pos += 4
        if (mimeLen < 0 || pos + mimeLen + 4 > data.size) return null
        val mime = String(data, pos, mimeLen, StandardCharsets.ISO_8859_1).lowercase(); pos += mimeLen
        val descLen = bigEndianInt(data, pos); pos += 4
        if (descLen < 0 || pos + descLen + 20 > data.size) return null
        pos += descLen
        pos += 16 // width, height, color depth, indexed colors
        val imgLen = bigEndianInt(data, pos); pos += 4
        if (imgLen < 32 || pos + imgLen > data.size) return null
        val bytes = data.copyOfRange(pos, pos + imgLen)
        val ext = if ("png" in mime) "png" else "jpg"
        return ext to bytes
    }

    private fun writeArtworkCache(cacheDir: File, bytes: ByteArray, ext: String): String {
        cacheDir.mkdirs()
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            .take(12).joinToString("") { "%02x".format(it) }
        val target = File(cacheDir, "$digest.$ext")
        if (!target.isFile) target.writeBytes(bytes)
        return target.toURI().toString()
    }

    private fun syncSafeInt(buf: ByteArray, offset: Int): Int =
        ((buf[offset].toInt() and 0x7F) shl 21) or
            ((buf[offset + 1].toInt() and 0x7F) shl 14) or
            ((buf[offset + 2].toInt() and 0x7F) shl 7) or
            (buf[offset + 3].toInt() and 0x7F)

    private fun bigEndianInt(buf: ByteArray, offset: Int): Int =
        ((buf[offset].toInt() and 0xFF) shl 24) or
            ((buf[offset + 1].toInt() and 0xFF) shl 16) or
            ((buf[offset + 2].toInt() and 0xFF) shl 8) or
            (buf[offset + 3].toInt() and 0xFF)

    private fun littleEndianInt(buf: ByteArray, offset: Int): Int =
        (buf[offset].toInt() and 0xFF) or
            ((buf[offset + 1].toInt() and 0xFF) shl 8) or
            ((buf[offset + 2].toInt() and 0xFF) shl 16) or
            ((buf[offset + 3].toInt() and 0xFF) shl 24)
}

actual object LocalMetadataStore {
    private val storeFile: File by lazy {
        File(DesktopStorage.dataDir, "local-metadata-overrides.json")
    }
    private val cache = LinkedHashMap<String, EditableTrackMetadata>()
    private var loaded = false

    @Synchronized
    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        runCatching {
            if (!storeFile.isFile) return
            val root = org.json.JSONObject(storeFile.readText(StandardCharsets.UTF_8))
            for (key in root.keys()) {
                val obj = root.optJSONObject(key) ?: continue
                cache[key] = EditableTrackMetadata(
                    title = obj.optString("title"),
                    artist = obj.optString("artist"),
                    album = obj.optString("album"),
                )
            }
        }
    }

    @Synchronized
    actual fun get(localPath: String): EditableTrackMetadata? {
        if (localPath.isBlank()) return null
        ensureLoaded()
        val norm = runCatching { File(localPath).canonicalPath }.getOrDefault(localPath)
        return cache[norm] ?: cache[localPath]
    }

    @Synchronized
    actual fun save(localPath: String, metadata: EditableTrackMetadata): Boolean {
        if (localPath.isBlank()) return false
        ensureLoaded()
        val file = File(localPath)
        val norm = runCatching { file.canonicalPath }.getOrDefault(localPath)
        cache[norm] = metadata

        // Persist JSON override index atomically
        val savedJson = runCatching {
            storeFile.parentFile?.mkdirs()
            val root = org.json.JSONObject()
            for ((k, v) in cache) {
                root.put(
                    k,
                    org.json.JSONObject()
                        .put("title", v.title)
                        .put("artist", v.artist)
                        .put("album", v.album),
                )
            }
            val tmp = File(storeFile.parentFile, "${storeFile.name}.tmp")
            tmp.writeText(root.toString(2), StandardCharsets.UTF_8)
            tmp.renameTo(storeFile)
            true
        }.getOrDefault(false)

        // Best-effort write-through to MP3 ID3v2.3 tags when file is writable
        if (file.isFile && file.canWrite() && file.extension.equals("mp3", ignoreCase = true)) {
            runCatching { writeMp3Id3v23(file, metadata) }
        }
        return savedJson
    }

    private fun writeMp3Id3v23(file: File, meta: EditableTrackMetadata) {
        val raw = file.readBytes()
        var audioOffset = 0
        if (raw.size >= 10 && raw[0] == 'I'.code.toByte() && raw[1] == 'D'.code.toByte() && raw[2] == '3'.code.toByte()) {
            val tagSize = ((raw[6].toInt() and 0x7F) shl 21) or
                ((raw[7].toInt() and 0x7F) shl 14) or
                ((raw[8].toInt() and 0x7F) shl 7) or
                (raw[9].toInt() and 0x7F)
            audioOffset = (10 + tagSize).coerceAtMost(raw.size)
        }
        fun textFrame(id: String, value: String): ByteArray {
            if (value.isBlank()) return ByteArray(0)
            val utf16 = byteArrayOf(0x01, 0xFF.toByte(), 0xFE.toByte()) + value.toByteArray(Charsets.UTF_16LE)
            val s = utf16.size
            val hdr = byteArrayOf(
                id[0].code.toByte(), id[1].code.toByte(), id[2].code.toByte(), id[3].code.toByte(),
                ((s ushr 24) and 0xFF).toByte(), ((s ushr 16) and 0xFF).toByte(),
                ((s ushr 8) and 0xFF).toByte(), (s and 0xFF).toByte(),
                0, 0,
            )
            return hdr + utf16
        }
        val frames = textFrame("TIT2", meta.title) + textFrame("TPE1", meta.artist) + textFrame("TALB", meta.album)
        val ts = frames.size
        val id3Header = byteArrayOf(
            'I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 3, 0, 0,
            ((ts ushr 21) and 0x7F).toByte(), ((ts ushr 14) and 0x7F).toByte(),
            ((ts ushr 7) and 0x7F).toByte(), (ts and 0x7F).toByte(),
        )
        val tmp = File(file.parentFile, ".${file.name}.id3tmp")
        tmp.outputStream().use { out ->
            out.write(id3Header)
            out.write(frames)
            out.write(raw, audioOffset, raw.size - audioOffset)
        }
        tmp.renameTo(file)
    }
}
