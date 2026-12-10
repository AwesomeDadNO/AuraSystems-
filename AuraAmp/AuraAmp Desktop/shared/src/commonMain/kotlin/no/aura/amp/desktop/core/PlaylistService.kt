package no.aura.amp.desktop.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import no.aura.amp.desktop.model.DemoCatalog
import no.aura.amp.desktop.model.TrackItem

data class UserPlaylist(
    val id: String,
    val name: String,
    val description: String = "",
    val tracks: List<TrackItem> = emptyList(),
)

interface PlaylistStore {
    val playlists: StateFlow<List<UserPlaylist>>

    fun createPlaylist(name: String, description: String = ""): UserPlaylist?
    fun deletePlaylist(playlistId: String)
    fun addTrack(playlistId: String, track: TrackItem)
    fun removeTrack(playlistId: String, trackId: String)
    fun updateTrackMetadata(trackId: String, title: String, artist: String, album: String) = Unit
    fun mergeRemote(remote: List<UserPlaylist>)
    fun removePlaylistsById(ids: Set<String>) = Unit
}

class InMemoryPlaylistStore(
    initial: List<UserPlaylist> = defaultSamplePlaylists(),
) : PlaylistStore {
    private val _playlists = MutableStateFlow(initial)
    override val playlists: StateFlow<List<UserPlaylist>> = _playlists.asStateFlow()

    override fun createPlaylist(name: String, description: String): UserPlaylist? {
        val clean = name.trim()
        if (clean.isBlank()) return null
        val created = UserPlaylist(
            id = "pl_${_playlists.value.size + 1}_${clean.lowercase().filter(Char::isLetterOrDigit).take(12)}",
            name = clean,
            description = description.trim(),
            tracks = emptyList(),
        )
        _playlists.value = listOf(created) + _playlists.value
        return created
    }

    override fun deletePlaylist(playlistId: String) {
        _playlists.value = _playlists.value.filterNot { it.id == playlistId }
    }

    override fun addTrack(playlistId: String, track: TrackItem) {
        _playlists.value = _playlists.value.map { pl ->
            if (pl.id == playlistId && pl.tracks.none { it.id == track.id }) {
                pl.copy(tracks = pl.tracks + track.copy(number = pl.tracks.size + 1))
            } else {
                pl
            }
        }
    }

    override fun removeTrack(playlistId: String, trackId: String) {
        _playlists.value = _playlists.value.map { pl ->
            if (pl.id == playlistId) {
                pl.copy(tracks = pl.tracks.filterNot { it.id == trackId }.mapIndexed { i, t -> t.copy(number = i + 1) })
            } else {
                pl
            }
        }
    }

    override fun updateTrackMetadata(trackId: String, title: String, artist: String, album: String) {
        _playlists.value = _playlists.value.map { pl ->
            if (pl.tracks.any { it.id == trackId }) {
                pl.copy(
                    tracks = pl.tracks.map { t ->
                        if (t.id == trackId) t.copy(title = title, artist = artist, album = album) else t
                    }
                )
            } else {
                pl
            }
        }
    }

    override fun mergeRemote(remote: List<UserPlaylist>) {
        if (remote.isEmpty()) return
        val byId = _playlists.value.associateBy { it.id }.toMutableMap()
        remote.forEach { byId[it.id] = it }
        _playlists.value = byId.values.toList()
    }

    override fun removePlaylistsById(ids: Set<String>) {
        if (ids.isEmpty()) return
        _playlists.value = _playlists.value.filterNot { it.id in ids }
    }
}

fun defaultSamplePlaylists(): List<UserPlaylist> = listOf(
    UserPlaylist(
        id = "pl_late_night",
        name = "Late Night • Hi-Res",
        description = "Calm lossless listening for the evening.",
        tracks = DemoCatalog.playlistTracks.take(3),
    ),
    UserPlaylist(
        id = "pl_studio_ref",
        name = "Studio Reference",
        description = "Reference tracks for DAC and headphones.",
        tracks = DemoCatalog.popularTracks.take(3),
    ),
)
