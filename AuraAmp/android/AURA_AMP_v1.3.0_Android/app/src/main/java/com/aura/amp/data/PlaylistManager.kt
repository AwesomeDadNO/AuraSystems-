package com.aura.amp.data

import android.content.Context
import com.aura.amp.repository.AuraSyncManager
import com.aura.amp.ui.model.Playlist
import com.aura.amp.ui.model.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

object PlaylistManager {
    private const val PREF_FAVORITES = "aura_favorites_json"
    private const val PREF_PLAYLISTS = "aura_playlists_json"
    private const val PREF_PLAYLIST_TRACKS = "aura_playlist_tracks_json"

    private val scope = CoroutineScope(Dispatchers.IO)

    private val _likedTracks = MutableStateFlow<List<Track>>(emptyList())
    val likedTracks: StateFlow<List<Track>> = _likedTracks.asStateFlow()

    private val _userPlaylists = MutableStateFlow<List<Playlist>>(emptyList())
    val userPlaylists: StateFlow<List<Playlist>> = _userPlaylists.asStateFlow()

    // playlistId -> the tracks it contains
    private val _playlistTracks = MutableStateFlow<Map<String, List<Track>>>(emptyMap())
    val playlistTracks: StateFlow<Map<String, List<Track>>> = _playlistTracks.asStateFlow()

    fun init(context: Context) {
        loadFavorites(context)
        loadPlaylists(context)
        loadPlaylistTracks(context)

        // Automatically sync with AuraCore / AuraSync if connected
        if (UserPreferences.isAuraCoreConnected(context)) {
            scope.launch {
                AuraSyncManager.pullAndMerge(context)
            }
        }
    }

    /** Tracks currently in a playlist. */
    fun tracksOf(playlistId: String): List<Track> = _playlistTracks.value[playlistId] ?: emptyList()

    /** Add a track to a playlist (no duplicates). Updates the playlist's count + subtitle and persists. */
    fun addTrackToPlaylist(context: Context, playlistId: String, track: Track): Boolean {
        val map = _playlistTracks.value.toMutableMap()
        val existing = map[playlistId]?.toMutableList() ?: mutableListOf()
        if (existing.any { it.id == track.id }) return false
        existing.add(track)
        map[playlistId] = existing
        _playlistTracks.value = map
        savePlaylistTracks(context, map)
        updateCount(context, playlistId, existing.size)

        // Sync with AuraCore / AuraSync
        AuraSyncManager.syncPlaylistItem(context, playlistId, track, isDelete = false)
        return true
    }

    /** Replace a playlist's tracks in one write (used by source imports, which can be thousands of songs). */
    fun setPlaylistTracks(context: Context, playlistId: String, tracks: List<Track>) {
        val distinct = tracks.distinctBy { it.id }
        val map = _playlistTracks.value.toMutableMap()
        map[playlistId] = distinct
        _playlistTracks.value = map
        savePlaylistTracks(context, map)
        updateCount(context, playlistId, distinct.size)
        val playlist = _userPlaylists.value.firstOrNull { it.id == playlistId }
        if (playlist != null) {
            AuraSyncManager.syncPlaylist(context, playlist, isDelete = false)
        }
        AuraSyncManager.syncPlaylistTracks(context, playlistId, distinct)
    }

    fun removeTrackFromPlaylist(context: Context, playlistId: String, trackId: String) {
        val map = _playlistTracks.value.toMutableMap()
        val existing = map[playlistId]?.toMutableList() ?: return
        val removed = existing.find { it.id == trackId }
        existing.removeAll { it.id == trackId }
        map[playlistId] = existing
        _playlistTracks.value = map
        savePlaylistTracks(context, map)
        updateCount(context, playlistId, existing.size)

        // Sync with AuraCore / AuraSync
        val profileId = UserPreferences.getAuraCoreProfileId(context)
        rememberSyncedSet(context, syncedPlItemsKey(profileId), syncedSet(context, syncedPlItemsKey(profileId)) - "$playlistId|$trackId")
        removed?.let { track ->
            AuraSyncManager.syncPlaylistItem(context, playlistId, track, isDelete = true)
        }
    }

    /** Swap in an edited copy of a track (same id) in every playlist and in Liked Songs. */
    fun replaceTrackEverywhere(context: Context, track: Track) {
        val map = _playlistTracks.value
        if (map.values.any { list -> list.any { it.id == track.id } }) {
            val updated = map.mapValues { (_, list) -> list.map { if (it.id == track.id) track else it } }
            _playlistTracks.value = updated
            savePlaylistTracks(context, updated)
        }
        if (_likedTracks.value.any { it.id == track.id }) {
            val liked = _likedTracks.value.map { if (it.id == track.id) track.copy(isLiked = true) else it }
            _likedTracks.value = liked
            saveFavorites(context, liked)
        }
    }

    /** Drop a track from every playlist and from Liked Songs (used when its local file is deleted). */
    fun removeTrackEverywhere(context: Context, trackId: String) {
        _playlistTracks.value.filterValues { list -> list.any { it.id == trackId } }.keys
            .forEach { removeTrackFromPlaylist(context, it, trackId) }
        if (_likedTracks.value.any { it.id == trackId }) {
            val liked = _likedTracks.value.filterNot { it.id == trackId }
            _likedTracks.value = liked
            saveFavorites(context, liked)
        }
    }

    private fun updateCount(context: Context, playlistId: String, count: Int) {
        val lists = _userPlaylists.value.toMutableList()
        val i = lists.indexOfFirst { it.id == playlistId }
        if (i >= 0) {
            lists[i] = lists[i].copy(trackCount = count, subtitle = "$count ${if (count == 1) "Song" else "Songs"}")
            _userPlaylists.value = lists
            savePlaylists(context, lists)
        }
    }

    fun isLiked(trackId: String): Boolean {
        return _likedTracks.value.any { it.id == trackId }
    }

    fun toggleLike(context: Context, track: Track): Boolean {
        val current = _likedTracks.value.toMutableList()
        val index = current.indexOfFirst { it.id == track.id }
        val newIsLiked: Boolean

        if (index >= 0) {
            current.removeAt(index)
            newIsLiked = false
        } else {
            current.add(0, track.copy(isLiked = true))
            newIsLiked = true
        }

        _likedTracks.value = current
        saveFavorites(context, current)

        // Sync with AuraCore / AuraSync
        val profileId = UserPreferences.getAuraCoreProfileId(context)
        if (!newIsLiked) {
            rememberSyncedSet(context, syncedLikesKey(profileId), syncedSet(context, syncedLikesKey(profileId)) - track.id)
        }
        AuraSyncManager.syncLike(context, track, newIsLiked)
        com.aura.amp.AuraWidgetEngine.syncLike(context, track.id, newIsLiked)

        return newIsLiked
    }

    fun createPlaylist(context: Context, name: String, subtitle: String = "0 Songs"): Playlist {
        val id = "pl_" + System.currentTimeMillis()
        val newPlaylist = Playlist(id = id, name = name, subtitle = subtitle, trackCount = 0)
        val current = _userPlaylists.value.toMutableList()
        current.add(0, newPlaylist)
        _userPlaylists.value = current
        savePlaylists(context, current)

        // Sync with AuraCore / AuraSync
        AuraSyncManager.syncPlaylist(context, newPlaylist, isDelete = false)

        return newPlaylist
    }

    fun updatePlaylist(context: Context, playlist: Playlist) {
        val current = _userPlaylists.value.toMutableList()
        val index = current.indexOfFirst { it.id == playlist.id }
        if (index < 0) return
        current[index] = playlist.copy(trackCount = tracksOf(playlist.id).size)
        _userPlaylists.value = current
        savePlaylists(context, current)

        // Sync with AuraCore / AuraSync
        AuraSyncManager.syncPlaylist(context, playlist, isDelete = false)
    }

    fun deletePlaylist(context: Context, playlistId: String) {
        val current = _userPlaylists.value.toMutableList()
        val toDelete = current.find { it.id == playlistId }
        current.removeAll { it.id == playlistId }
        _userPlaylists.value = current
        savePlaylists(context, current)
        // Drop its tracks too.
        val map = _playlistTracks.value.toMutableMap()
        if (map.remove(playlistId) != null) { _playlistTracks.value = map; savePlaylistTracks(context, map) }

        // Sync with AuraCore / AuraSync
        val profileId = UserPreferences.getAuraCoreProfileId(context)
        rememberSyncedSet(context, syncedPlaylistsKey(profileId), syncedSet(context, syncedPlaylistsKey(profileId)) - playlistId)
        rememberSyncedSet(
            context,
            syncedPlItemsKey(profileId),
            syncedSet(context, syncedPlItemsKey(profileId)).filterNot { it.startsWith("$playlistId|") }.toSet()
        )
        toDelete?.let { pl ->
            AuraSyncManager.syncPlaylist(context, pl, isDelete = true)
        }
    }

    data class UnsentPlaylistSync(
        val playlists: List<Playlist>,
        val items: List<Pair<String, Track>>
    )

    private fun syncedLikesKey(profileId: String) = "aura_synced_likes_$profileId"
    private fun syncedPlaylistsKey(profileId: String) = "aura_synced_playlists_$profileId"
    private fun syncedPlItemsKey(profileId: String) = "aura_synced_pl_items_$profileId"

    private fun syncedSet(context: Context, key: String): Set<String> =
        context.getSharedPreferences("aura_data", Context.MODE_PRIVATE).getStringSet(key, emptySet()).orEmpty()

    private fun rememberSyncedSet(context: Context, key: String, ids: Set<String>) {
        context.getSharedPreferences("aura_data", Context.MODE_PRIVATE).edit().putStringSet(key, ids).apply()
    }

    private fun mergeTrackMetadata(local: Track, remote: Track, liked: Boolean = local.isLiked || remote.isLiked): Track {
        return local.copy(
            title = remote.title.ifBlank { local.title },
            artist = remote.artist.ifBlank { local.artist },
            album = remote.album.ifBlank { local.album },
            coverUrl = remote.coverUrl.ifBlank { local.coverUrl },
            previewUrl = local.previewUrl.ifBlank { remote.previewUrl },
            streamUrl = remote.streamUrl.ifBlank { local.streamUrl },
            origin = if (remote.origin == "amc" || local.origin.isBlank()) remote.origin else local.origin,
            durationSeconds = if (remote.durationSeconds > 0) remote.durationSeconds else local.durationSeconds,
            isLiked = liked
        )
    }

    /**
     * Bidirectionally merges liked tracks with AuraCore for [profileId].
     * Local likes AuraCore has never seen before are kept and returned so AuraSync pushes them up;
     * likes that were previously synced and removed on another device are removed locally.
     */
    fun mergeRemoteLikes(
        context: Context,
        remoteTracks: List<Track>,
        profileId: String = UserPreferences.getAuraCoreProfileId(context)
    ): List<Track> {
        val unlikedTombstones = AuraSyncStore.unlikedTrackIds(context, profileId)
        val filteredRemote = remoteTracks.filterNot { it.id in unlikedTombstones }
        val known = syncedSet(context, syncedLikesKey(profileId))
        val remoteIds = filteredRemote.map { it.id }.toSet()
        val existingById = _likedTracks.value.associateBy { it.id }

        val localOnly = _likedTracks.value.filter { it.id !in remoteIds && it.id !in known && it.id !in unlikedTombstones }
        val mergedRemote = filteredRemote.map { r ->
            existingById[r.id]?.let { l -> mergeTrackMetadata(l, r, liked = true) } ?: r.copy(isLiked = true)
        }
        val merged = (localOnly.map { it.copy(isLiked = true) } + mergedRemote).distinctBy { it.id }

        _likedTracks.value = merged
        saveFavorites(context, merged)
        rememberSyncedSet(context, syncedLikesKey(profileId), merged.map { it.id }.toSet())
        return localOnly
    }

    fun removePlaylistsById(context: Context, deletedIds: Set<String>, profileId: String = UserPreferences.getAuraCoreProfileId(context)) {
        if (deletedIds.isEmpty()) return
        val currentLists = _userPlaylists.value
        val nextLists = currentLists.filterNot { it.id in deletedIds }
        if (nextLists.size != currentLists.size) {
            _userPlaylists.value = nextLists
            savePlaylists(context, nextLists)
        }
        val nextMap = _playlistTracks.value.toMutableMap()
        var mapChanged = false
        deletedIds.forEach { if (nextMap.remove(it) != null) mapChanged = true }
        if (mapChanged) {
            _playlistTracks.value = nextMap
            savePlaylistTracks(context, nextMap)
        }
        rememberSyncedSet(context, syncedPlaylistsKey(profileId), syncedSet(context, syncedPlaylistsKey(profileId)) - deletedIds)
    }

    /**
     * Bidirectionally merges playlists and their tracks with AuraCore for [profileId].
     * Returns local-only playlists and playlist items that should be pushed up to AuraCore.
     */
    fun mergeRemotePlaylists(
        context: Context,
        remotePlaylists: List<Playlist>,
        remoteTracksMap: Map<String, List<Track>>,
        profileId: String = UserPreferences.getAuraCoreProfileId(context)
    ): UnsentPlaylistSync {
        val knownPlaylists = syncedSet(context, syncedPlaylistsKey(profileId))
        val knownItems = syncedSet(context, syncedPlItemsKey(profileId))

        val deletedIds = AuraSyncStore.deletedPlaylistIds(context, profileId)
        val filteredRemotePlaylists = remotePlaylists.filterNot { it.id in deletedIds }
        val remoteIds = filteredRemotePlaylists.map { it.id }.toSet()
        val currentLists = _userPlaylists.value.filterNot { it.id in deletedIds }
        val currentMap = _playlistTracks.value

        val unsentPlaylists = mutableListOf<Playlist>()
        val unsentItems = mutableListOf<Pair<String, Track>>()

        val mergedLists = LinkedHashMap<String, Playlist>()
        val mergedMap = LinkedHashMap<String, List<Track>>()

        // 1. Keep local-only playlists that AuraCore has never seen before (and queue them to push up)
        for (localPl in currentLists) {
            if (localPl.id !in remoteIds && localPl.id !in knownPlaylists) {
                val localTracks = currentMap[localPl.id] ?: emptyList()
                val plWithCount = localPl.copy(
                    trackCount = localTracks.size,
                    subtitle = localPl.subtitle.ifBlank { "${localTracks.size} ${if (localTracks.size == 1) "Song" else "Songs"}" }
                )
                mergedLists[localPl.id] = plWithCount
                mergedMap[localPl.id] = localTracks
                unsentPlaylists.add(plWithCount)
                localTracks.forEach { t -> unsentItems.add(localPl.id to t) }
            }
        }

        // 2. Merge playlists present on AuraCore
        val currentById = currentLists.associateBy { it.id }
        for (remotePl in filteredRemotePlaylists) {
            val localPl = currentById[remotePl.id]
            val localTracks = currentMap[remotePl.id] ?: emptyList()
            val localTracksById = localTracks.associateBy { it.id }
            val remoteTracks = remoteTracksMap[remotePl.id] ?: emptyList()
            val remoteTrackIds = remoteTracks.map { it.id }.toSet()

            val localOnlyTracks = localTracks.filter { t ->
                t.id !in remoteTrackIds && "${remotePl.id}|${t.id}" !in knownItems
            }
            localOnlyTracks.forEach { t -> unsentItems.add(remotePl.id to t) }

            val mergedRemoteTracks = remoteTracks.map { r ->
                localTracksById[r.id]?.let { l -> mergeTrackMetadata(l, r, liked = isLiked(r.id)) } ?: r
            }
            val finalTracks = (mergedRemoteTracks + localOnlyTracks).distinctBy { it.id }
            val mergedCover = remotePl.coverUrl.ifBlank { localPl?.coverUrl.orEmpty() }
                .ifBlank { finalTracks.firstOrNull()?.coverUrl.orEmpty() }
            val mergedPl = Playlist(
                id = remotePl.id,
                name = remotePl.name.ifBlank { localPl?.name ?: "Spilleliste" },
                subtitle = remotePl.subtitle.ifBlank { "${finalTracks.size} ${if (finalTracks.size == 1) "Song" else "Songs"}" },
                trackCount = finalTracks.size,
                coverUrl = mergedCover
            )
            mergedLists[remotePl.id] = mergedPl
            mergedMap[remotePl.id] = finalTracks
        }

        val finalLists = mergedLists.values.toList()
        _userPlaylists.value = finalLists
        _playlistTracks.value = mergedMap
        savePlaylists(context, finalLists)
        savePlaylistTracks(context, mergedMap)
        rememberSyncedSet(context, syncedPlaylistsKey(profileId), finalLists.map { it.id }.toSet())
        val allItemKeys = buildSet {
            mergedMap.forEach { (plId, tracks) ->
                tracks.forEach { t -> add("$plId|${t.id}") }
            }
        }
        rememberSyncedSet(context, syncedPlItemsKey(profileId), allItemKeys)

        return UnsentPlaylistSync(unsentPlaylists, unsentItems)
    }

    /** Refreshes `amc:` tracks inside Liked Songs and Playlists with live signed stream/cover URLs from AuraCore. */
    fun enrichWithAuraCoreLibrary(context: Context, libraryTracks: List<Track>) {
        if (libraryTracks.isEmpty()) return
        val byId = libraryTracks.associateBy { it.id }
        val byRawId = libraryTracks.associateBy { it.id.removePrefix("amc:") }

        fun enrich(t: Track): Track {
            val match = byId[t.id] ?: byRawId[t.id.removePrefix("amc:")] ?: return t
            return t.copy(
                title = match.title.ifBlank { t.title },
                artist = match.artist.ifBlank { t.artist },
                album = match.album.ifBlank { t.album },
                coverUrl = match.coverUrl.ifBlank { t.coverUrl },
                streamUrl = match.streamUrl.ifBlank { t.streamUrl },
                origin = "amc",
                durationSeconds = if (match.durationSeconds > 0) match.durationSeconds else t.durationSeconds
            )
        }

        val currentLikes = _likedTracks.value
        val updatedLikes = currentLikes.map { enrich(it).copy(isLiked = true) }
        if (updatedLikes != currentLikes) {
            _likedTracks.value = updatedLikes
            saveFavorites(context, updatedLikes)
        }

        val currentMap = _playlistTracks.value
        var mapChanged = false
        val updatedMap = currentMap.mapValues { (_, list) ->
            val next = list.map(::enrich)
            if (next != list) mapChanged = true
            next
        }
        if (mapChanged) {
            _playlistTracks.value = updatedMap
            savePlaylistTracks(context, updatedMap)
        }
    }

    private fun trackToJson(t: Track): JSONObject = JSONObject().apply {
        put("id", t.id)
        put("title", t.title)
        put("artist", t.artist)
        put("album", t.album)
        put("coverUrl", t.coverUrl)
        put("previewUrl", t.previewUrl)
        put("streamUrl", t.streamUrl)
        put("origin", t.origin)
        put("durationSeconds", t.durationSeconds)
    }

    private fun trackFromJson(o: JSONObject, liked: Boolean = false): Track = Track(
        id = o.optString("id"),
        title = o.optString("title"),
        artist = o.optString("artist"),
        album = o.optString("album"),
        coverUrl = o.optString("coverUrl"),
        previewUrl = o.optString("previewUrl"),
        streamUrl = o.optString("streamUrl"),
        origin = o.optString("origin", if (o.optString("id").startsWith("amc:")) "amc" else "deezer"),
        durationSeconds = o.optInt("durationSeconds", 0),
        isLiked = liked
    )

    private fun savePlaylistTracks(context: Context, map: Map<String, List<Track>>) {
        val prefs = context.getSharedPreferences("aura_data", Context.MODE_PRIVATE)
        val root = JSONObject()
        map.forEach { (id, tracks) -> root.put(id, JSONArray().apply { tracks.forEach { put(trackToJson(it)) } }) }
        prefs.edit().putString(PREF_PLAYLIST_TRACKS, root.toString()).apply()
    }

    private fun loadPlaylistTracks(context: Context) {
        val prefs = context.getSharedPreferences("aura_data", Context.MODE_PRIVATE)
        val str = prefs.getString(PREF_PLAYLIST_TRACKS, "{}") ?: "{}"
        try {
            val root = JSONObject(str)
            val map = mutableMapOf<String, List<Track>>()
            root.keys().forEach { id ->
                val arr = root.optJSONArray(id) ?: JSONArray()
                map[id] = (0 until arr.length()).map { trackFromJson(arr.getJSONObject(it)) }
            }
            _playlistTracks.value = map
        } catch (_: Exception) {}
    }

    private fun saveFavorites(context: Context, tracks: List<Track>) {
        val prefs = context.getSharedPreferences("aura_data", Context.MODE_PRIVATE)
        val arr = JSONArray()
        tracks.forEach { t -> arr.put(trackToJson(t)) }
        prefs.edit().putString(PREF_FAVORITES, arr.toString()).apply()
    }

    private fun loadFavorites(context: Context) {
        val prefs = context.getSharedPreferences("aura_data", Context.MODE_PRIVATE)
        val str = prefs.getString(PREF_FAVORITES, "[]") ?: "[]"
        try {
            val arr = JSONArray(str)
            val list = mutableListOf<Track>()
            for (i in 0 until arr.length()) {
                list.add(trackFromJson(arr.getJSONObject(i), liked = true))
            }
            _likedTracks.value = list
        } catch (_: Exception) {}
    }

    private fun savePlaylists(context: Context, playlists: List<Playlist>) {
        val prefs = context.getSharedPreferences("aura_data", Context.MODE_PRIVATE)
        val arr = JSONArray()
        playlists.forEach { p ->
            val obj = JSONObject().apply {
                put("id", p.id)
                put("name", p.name)
                put("subtitle", p.subtitle)
                put("trackCount", p.trackCount)
                put("coverUrl", p.coverUrl)
            }
            arr.put(obj)
        }
        prefs.edit().putString(PREF_PLAYLISTS, arr.toString()).apply()
    }

    private fun loadPlaylists(context: Context) {
        val prefs = context.getSharedPreferences("aura_data", Context.MODE_PRIVATE)
        val str = prefs.getString(PREF_PLAYLISTS, "[]") ?: "[]"
        try {
            val arr = JSONArray(str)
            val list = mutableListOf<Playlist>()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                list.add(
                    Playlist(
                        id = obj.optString("id"),
                        name = obj.optString("name"),
                        subtitle = obj.optString("subtitle"),
                        trackCount = obj.optInt("trackCount", 0),
                        coverUrl = obj.optString("coverUrl")
                    )
                )
            }
            _userPlaylists.value = list
        } catch (_: Exception) {}
    }
}
