package no.aura.amp.desktop.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import no.aura.amp.desktop.model.TrackItem
import no.aura.amp.desktop.model.paletteForKey
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Persists custom user playlists to `~/Library/Application Support/AuraAmp Desktop/playlists.json`.
 */
class DesktopPlaylistStore(
    private val file: File = File(DesktopStorage.dataDir, "playlists.json"),
) : PlaylistStore {

    private val _playlists = MutableStateFlow(loadFromDisk())
    override val playlists: StateFlow<List<UserPlaylist>> = _playlists.asStateFlow()

    @Synchronized
    override fun createPlaylist(name: String, description: String): UserPlaylist? {
        val clean = name.trim()
        if (clean.isBlank()) return null
        val created = UserPlaylist(
            id = "pl_${System.currentTimeMillis()}",
            name = clean,
            description = description.trim(),
            tracks = emptyList(),
        )
        _playlists.value = listOf(created) + _playlists.value
        saveToDisk(_playlists.value)
        return created
    }

    @Synchronized
    override fun deletePlaylist(playlistId: String) {
        _playlists.value = _playlists.value.filterNot { it.id == playlistId }
        saveToDisk(_playlists.value)
    }

    @Synchronized
    override fun addTrack(playlistId: String, track: TrackItem) {
        _playlists.value = _playlists.value.map { pl ->
            if (pl.id == playlistId && pl.tracks.none { it.id == track.id }) {
                pl.copy(tracks = pl.tracks + track.copy(number = pl.tracks.size + 1))
            } else {
                pl
            }
        }
        saveToDisk(_playlists.value)
    }

    @Synchronized
    override fun removeTrack(playlistId: String, trackId: String) {
        _playlists.value = _playlists.value.map { pl ->
            if (pl.id == playlistId) {
                pl.copy(
                    tracks = pl.tracks
                        .filterNot { it.id == trackId }
                        .mapIndexed { idx, t -> t.copy(number = idx + 1) }
                )
            } else {
                pl
            }
        }
        saveToDisk(_playlists.value)
    }

    @Synchronized
    override fun updateTrackMetadata(trackId: String, title: String, artist: String, album: String) {
        var changed = false
        _playlists.value = _playlists.value.map { pl ->
            if (pl.tracks.any { it.id == trackId }) {
                changed = true
                pl.copy(
                    tracks = pl.tracks.map { t ->
                        if (t.id == trackId) t.copy(title = title, artist = artist, album = album) else t
                    }
                )
            } else {
                pl
            }
        }
        if (changed) saveToDisk(_playlists.value)
    }

    @Synchronized
    override fun mergeRemote(remote: List<UserPlaylist>) {
        if (remote.isEmpty()) return
        val existingTracksById = HashMap<String, TrackItem>()
        val existingLocalByKey = HashMap<String, TrackItem>()
        _playlists.value.forEach { pl ->
            pl.tracks.forEach { tr ->
                existingTracksById[tr.id] = tr
                if (tr.localPath.isNotBlank()) {
                    existingLocalByKey["${tr.title.trim().lowercase()}|${tr.artist.trim().lowercase()}"] = tr
                }
            }
        }
        val merged = LinkedHashMap<String, UserPlaylist>()
        _playlists.value.forEach { merged[it.id] = it }
        remote.forEach { pl ->
            val preservedTracks = pl.tracks.map { tr ->
                if (tr.localPath.isNotBlank()) {
                    tr
                } else {
                    val prev = existingTracksById[tr.id]
                        ?: existingLocalByKey["${tr.title.trim().lowercase()}|${tr.artist.trim().lowercase()}"]
                    if (prev != null && prev.localPath.isNotBlank() && File(prev.localPath).isFile) {
                        tr.copy(localPath = prev.localPath, origin = prev.origin.ifBlank { "local" })
                    } else {
                        tr
                    }
                }
            }
            merged[pl.id] = pl.copy(tracks = preservedTracks)
        }
        _playlists.value = merged.values.toList()
        saveToDisk(_playlists.value)
    }

    @Synchronized
    override fun removePlaylistsById(ids: Set<String>) {
        if (ids.isEmpty()) return
        val next = _playlists.value.filterNot { it.id in ids }
        if (next.size != _playlists.value.size) {
            _playlists.value = next
            saveToDisk(next)
        }
    }

    private fun loadFromDisk(): List<UserPlaylist> {
        if (!file.isFile) return defaultSamplePlaylists()
        return runCatching {
            val arr = JSONArray(file.readText(Charsets.UTF_8))
            val out = mutableListOf<UserPlaylist>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id").takeIf { it.isNotBlank() } ?: continue
                val name = obj.optString("name").ifBlank { "Spilleliste" }
                val desc = obj.optString("description", "")
                val tracksArr = obj.optJSONArray("tracks") ?: JSONArray()
                val tracks = mutableListOf<TrackItem>()
                for (j in 0 until tracksArr.length()) {
                    val t = tracksArr.optJSONObject(j) ?: continue
                    val tid = t.optString("id").takeIf { it.isNotBlank() } ?: continue
                    val artist = t.optString("artist", "Ukjent artist")
                    val album = t.optString("album", "")
                    val rawStream = t.optString("streamUrl", "")
                    val liveStream = if (rawStream.startsWith("http://127.0.0.1:") && !AuraStreamProxy.isActiveProxyUrl(rawStream)) "" else rawStream
                    val rawCover = t.optString("coverUrl", "")
                    val liveCover = if (rawCover.startsWith("http://127.0.0.1:") && !AuraStreamProxy.isActiveProxyUrl(rawCover)) "" else rawCover
                    tracks.add(
                        TrackItem(
                            id = tid,
                            number = j + 1,
                            title = t.optString("title", "Uten tittel"),
                            artist = artist,
                            album = album,
                            durationSec = t.optInt("durationSec", 180),
                            qualityLabel = t.optString("qualityLabel", "FLAC"),
                            artwork = paletteForKey("$artist|$album"),
                            coverUrl = liveCover,
                            streamUrl = liveStream,
                            previewUrl = t.optString("previewUrl", ""),
                            localPath = t.optString("localPath", ""),
                            origin = t.optString("origin", "demo"),
                            sourceRef = t.optString("sourceRef", ""),
                        )
                    )
                }
                out.add(UserPlaylist(id = id, name = name, description = desc, tracks = tracks))
            }
            if (out.isEmpty()) defaultSamplePlaylists() else out
        }.getOrElse { defaultSamplePlaylists() }
    }

    private fun saveToDisk(list: List<UserPlaylist>) {
        runCatching {
            file.parentFile?.mkdirs()
            val arr = JSONArray()
            list.forEach { pl ->
                val tracksArr = JSONArray()
                pl.tracks.forEach { t ->
                    tracksArr.put(
                        JSONObject().apply {
                            put("id", t.id)
                            put("title", t.title)
                            put("artist", t.artist)
                            put("album", t.album)
                            put("durationSec", t.durationSec)
                            put("qualityLabel", t.qualityLabel)
                            put("coverUrl", t.coverUrl)
                            put("streamUrl", t.streamUrl)
                            put("previewUrl", t.previewUrl)
                            put("localPath", t.localPath)
                            put("origin", t.origin)
                            put("sourceRef", t.sourceRef)
                        }
                    )
                }
                arr.put(
                    JSONObject().apply {
                        put("id", pl.id)
                        put("name", pl.name)
                        put("description", pl.description)
                        put("tracks", tracksArr)
                    }
                )
            }
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(arr.toString(2), Charsets.UTF_8)
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        }
    }
}
