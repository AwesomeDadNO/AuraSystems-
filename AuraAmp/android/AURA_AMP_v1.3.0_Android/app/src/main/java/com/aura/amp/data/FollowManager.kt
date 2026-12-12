package com.aura.amp.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

data class FollowedArtist(val name: String, val cover: String = "", val id: String = "")

object FollowManager {
    private const val PREF_FOLLOWED = "aura_followed_artists"
    private val _followedArtists = MutableStateFlow<List<FollowedArtist>>(emptyList())
    val followedArtists: StateFlow<List<FollowedArtist>> = _followedArtists.asStateFlow()

    fun init(context: Context) {
        val prefs = context.getSharedPreferences("aura_data", Context.MODE_PRIVATE)
        val str = prefs.getString(PREF_FOLLOWED, "[]") ?: "[]"
        try {
            val arr = JSONArray(str)
            val list = mutableListOf<FollowedArtist>()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                list.add(FollowedArtist(obj.optString("name"), obj.optString("cover"), obj.optString("id")))
            }
            _followedArtists.value = list
        } catch (_: Exception) {}
    }

    fun isFollowing(name: String, id: String = ""): Boolean {
        return if (id.isNotBlank()) _followedArtists.value.any { it.id == id }
        else _followedArtists.value.any { it.id.isBlank() && it.name.equals(name, ignoreCase = true) }
    }

    fun toggleFollow(context: Context, name: String, cover: String = "", id: String = ""): Boolean {
        val current = _followedArtists.value.toMutableList()
        val index = if (id.isNotBlank()) current.indexOfFirst { it.id == id }
        else current.indexOfFirst { it.id.isBlank() && it.name.equals(name, ignoreCase = true) }
        val isNowFollowing: Boolean

        if (index >= 0) {
            current.removeAt(index)
            isNowFollowing = false
        } else {
            current.add(0, FollowedArtist(name, cover, id))
            isNowFollowing = true
        }

        _followedArtists.value = current
        save(context, current)
        val artist = if (isNowFollowing) current.first() else FollowedArtist(name, cover, id)
        com.aura.amp.repository.AuraSyncManager.syncFollow(context, artist, isNowFollowing)
        if (!isNowFollowing) {
            val profileId = UserPreferences.getAuraCoreProfileId(context)
            rememberSynced(context, profileId, syncedIds(context, profileId) - syncId(artist))
        }
        return isNowFollowing
    }

    /** The artist's id in AuraSync (a liked "artist"): the source id, or its name where there is none. */
    fun syncId(a: FollowedArtist) = a.id.ifBlank { "name:" + a.name.trim().lowercase() }

    private const val PREF_SYNCED = "aura_followed_synced"
    private fun syncedKey(profileId: String) = "${PREF_SYNCED}_$profileId"
    private fun syncedIds(context: Context, profileId: String): Set<String> {
        val prefs = context.getSharedPreferences("aura_data", Context.MODE_PRIVATE)
        val scoped = prefs.getStringSet(syncedKey(profileId), null)
        if (scoped != null) return scoped
        return if (profileId == "p_admin") prefs.getStringSet(PREF_SYNCED, emptySet()).orEmpty() else emptySet()
    }
    private fun rememberSynced(context: Context, profileId: String, ids: Set<String>) =
        context.getSharedPreferences("aura_data", Context.MODE_PRIVATE).edit().putStringSet(syncedKey(profileId), ids).apply()

    /**
     * Merges the profile's followed artists from AuraCore. An artist followed here that AuraCore has never seen is
     * kept (and returned, to be sent up); one AuraCore had before but no longer has was unfollowed on another device.
     */
    fun mergeRemote(context: Context, remote: List<FollowedArtist>, profileId: String = UserPreferences.getAuraCoreProfileId(context)): List<FollowedArtist> {
        val unfollowedKeys = AuraSyncStore.unfollowedKeys(context, profileId)
        val filteredRemote = remote.filterNot { it.name.trim().lowercase() in unfollowedKeys }
        val known = syncedIds(context, profileId)
        val remoteIds = filteredRemote.map(::syncId).toSet()
        val localOnly = _followedArtists.value.filter { syncId(it) !in remoteIds && syncId(it) !in known && it.name.trim().lowercase() !in unfollowedKeys }
        val merged = localOnly + filteredRemote.map { r -> _followedArtists.value.firstOrNull { syncId(it) == syncId(r) }?.let { l ->
            l.copy(cover = r.cover.ifBlank { l.cover }) } ?: r }
        _followedArtists.value = merged
        save(context, merged)
        rememberSynced(context, profileId, merged.map(::syncId).toSet())
        return localOnly
    }

    private fun save(context: Context, list: List<FollowedArtist>) {
        val prefs = context.getSharedPreferences("aura_data", Context.MODE_PRIVATE)
        val arr = JSONArray()
        list.forEach { a ->
            arr.put(JSONObject().put("name", a.name).put("cover", a.cover).put("id", a.id))
        }
        prefs.edit().putString(PREF_FOLLOWED, arr.toString()).apply()
    }
}
