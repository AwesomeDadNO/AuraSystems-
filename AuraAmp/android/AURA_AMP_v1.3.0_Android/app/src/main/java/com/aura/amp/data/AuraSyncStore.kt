package com.aura.amp.data

import android.content.Context
import com.aura.amp.ui.model.Playlist
import com.aura.amp.ui.model.Track
import no.aura.sdk.AuraSdkBridge
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Base64

/**
 * Authoritative AuraSync V1 persistent ledger, offline mutation queue, tombstone store,
 * and transactional pre-migration backup/rollback manager for Android Mobile.
 *
 * Strictly enforces per-profile isolation and never persists credentials or Deezer ARLs here.
 */
object AuraSyncStore {
    const val CURRENT_SCHEMA_VERSION = 1

    private const val FILE_LEDGER = "aurasync_v1.json"
    private const val FILE_BACKUP = "aurasync_pre_migration_backup.json"
    private const val PREFS_DATA = "aura_data"

    data class Tombstone(
        val revision: Long,
        val updatedAtMs: Long,
        val deviceId: String,
    )

    data class OfflineMutation(
        val id: String,
        val profileId: String,
        val module: String,
        val action: String,
        val entityType: String,
        val entityId: String,
        val payloadJson: String,
        val timestampMs: Long,
    )

    data class MigrationResult(
        val migratedNow: Boolean,
        val schemaVersion: Int,
        val backupCreated: Boolean,
        val quarantinedCount: Int,
    )

    data class QuarantinedRecord(
        val key: String,
        val index: Int,
        val rawSnippet: String,
        val reason: String,
    )

    data class DeltaApplyResult(
        val profileId: String,
        val previousCursor: Long,
        val newCursor: Long,
        val appliedEvents: Int,
        val duplicateEventsSkipped: Int,
        val playlistDeletes: Set<String>,
        val unlikedTrackIds: Set<String>,
        val likedTracks: List<Track>,
        val updatedPlaylists: List<Pair<Playlist, List<Track>>>,
    )

    private class ProfileLedger(
        val profileId: String,
        var lastRevision: Long = 0L,
        val seenRevisions: LinkedHashSet<Long> = linkedSetOf(),
        val unlikedTombstones: LinkedHashMap<String, Tombstone> = linkedMapOf(),
        val deletedPlaylists: LinkedHashMap<String, Tombstone> = linkedMapOf(),
        val deletedPlaylistItems: LinkedHashMap<String, Tombstone> = linkedMapOf(),
        val unfollowedTombstones: LinkedHashMap<String, Tombstone> = linkedMapOf(),
        val likedTrackTimes: LinkedHashMap<String, Long> = linkedMapOf(),
        val activePlaylists: LinkedHashMap<String, Long> = linkedMapOf(),
        val pendingMutations: MutableList<OfflineMutation> = mutableListOf(),
    )

    private val lock = Any()
    private var loadedDirPath: String? = null
    private var migratedSchemaVersion: Int = 0
    private val ledgers = LinkedHashMap<String, ProfileLedger>()
    private val quarantinedRecords = mutableListOf<QuarantinedRecord>()

    fun canonicalProfileId(raw: String?): String {
        val clean = raw.orEmpty().trim()
        return if (clean.isBlank() || clean in setOf("default", "main", "profile_main")) "p_admin" else clean
    }

    /** Clears in-memory state when unit tests swap filesDir contexts. */
    fun resetForTest() = synchronized(lock) {
        loadedDirPath = null
        migratedSchemaVersion = 0
        ledgers.clear()
        quarantinedRecords.clear()
    }

    private fun ensureLoadedLocked(dir: File) {
        val path = dir.absolutePath
        if (loadedDirPath == path) return
        loadedDirPath = path
        migratedSchemaVersion = 0
        ledgers.clear()
        quarantinedRecords.clear()
        val f = File(dir, FILE_LEDGER)
        if (!f.isFile) return
        runCatching {
            val root = JSONObject(f.readText(Charsets.UTF_8))
            migratedSchemaVersion = root.optInt("schemaVersion", 0)
            val qArr = root.optJSONArray("quarantinedRecords") ?: JSONArray()
            for (i in 0 until qArr.length()) {
                val o = qArr.optJSONObject(i) ?: continue
                quarantinedRecords.add(
                    QuarantinedRecord(
                        key = o.optString("key"),
                        index = o.optInt("index", -1),
                        rawSnippet = o.optString("rawSnippet"),
                        reason = o.optString("reason"),
                    )
                )
            }
            val profilesObj = root.optJSONObject("profiles") ?: JSONObject()
            profilesObj.keys().forEach { pid ->
                val obj = profilesObj.optJSONObject(pid) ?: return@forEach
                val ledger = ProfileLedger(pid)
                ledger.lastRevision = obj.optLong("lastRevision", 0L)
                val seen = obj.optJSONArray("seenRevisions") ?: JSONArray()
                for (i in 0 until seen.length()) ledger.seenRevisions.add(seen.optLong(i))
                readTombstones(obj.optJSONObject("unlikedTombstones"), ledger.unlikedTombstones)
                readTombstones(obj.optJSONObject("deletedPlaylists"), ledger.deletedPlaylists)
                readTombstones(obj.optJSONObject("deletedPlaylistItems"), ledger.deletedPlaylistItems)
                readTombstones(obj.optJSONObject("unfollowedTombstones"), ledger.unfollowedTombstones)
                val muts = obj.optJSONArray("pendingMutations") ?: JSONArray()
                for (i in 0 until muts.length()) {
                    val m = muts.optJSONObject(i) ?: continue
                    ledger.pendingMutations.add(
                        OfflineMutation(
                            id = m.optString("id"),
                            profileId = canonicalProfileId(m.optString("profileId", pid)),
                            module = m.optString("module"),
                            action = m.optString("action"),
                            entityType = m.optString("entityType"),
                            entityId = m.optString("entityId"),
                            payloadJson = m.optString("payloadJson", "{}"),
                            timestampMs = m.optLong("timestampMs", 0L),
                        )
                    )
                }
                ledgers[pid] = ledger
            }
        }
    }

    fun schemaVersion(context: Context): Int = schemaVersion(context.filesDir)
    fun schemaVersion(filesDir: File): Int = synchronized(lock) {
        ensureLoadedLocked(filesDir)
        migratedSchemaVersion
    }

    fun quarantinedCount(context: Context): Int = quarantinedCount(context.filesDir)
    fun quarantinedCount(filesDir: File): Int = synchronized(lock) {
        ensureLoadedLocked(filesDir)
        quarantinedRecords.size
    }

    fun lastRevision(context: Context, profileId: String): Long = lastRevision(context.filesDir, profileId)
    fun lastRevision(filesDir: File, profileId: String): Long = synchronized(lock) {
        ensureLoadedLocked(filesDir)
        ledgerForLocked(profileId).lastRevision
    }

    fun pendingMutationCount(context: Context, profileId: String): Int = pendingMutationCount(context.filesDir, profileId)
    fun pendingMutationCount(filesDir: File, profileId: String): Int = synchronized(lock) {
        ensureLoadedLocked(filesDir)
        ledgerForLocked(profileId).pendingMutations.size
    }

    fun pendingMutations(context: Context, profileId: String): List<OfflineMutation> = pendingMutations(context.filesDir, profileId)
    fun pendingMutations(filesDir: File, profileId: String): List<OfflineMutation> = synchronized(lock) {
        ensureLoadedLocked(filesDir)
        ledgerForLocked(profileId).pendingMutations.toList()
    }

    fun deletedPlaylistIds(context: Context, profileId: String): Set<String> = deletedPlaylistIds(context.filesDir, profileId)
    fun deletedPlaylistIds(filesDir: File, profileId: String): Set<String> = synchronized(lock) {
        ensureLoadedLocked(filesDir)
        ledgerForLocked(profileId).deletedPlaylists.keys.toSet()
    }

    fun unlikedTrackIds(context: Context, profileId: String): Set<String> = unlikedTrackIds(context.filesDir, profileId)
    fun unlikedTrackIds(filesDir: File, profileId: String): Set<String> = synchronized(lock) {
        ensureLoadedLocked(filesDir)
        ledgerForLocked(profileId).unlikedTombstones.keys.toSet()
    }

    fun unfollowedKeys(context: Context, profileId: String): Set<String> = synchronized(lock) {
        ensureLoadedLocked(context.filesDir)
        ledgerForLocked(profileId).unfollowedTombstones.keys.toSet()
    }

    fun isItemTombstoned(context: Context, profileId: String, playlistId: String, trackId: String, remoteUpdatedAtMs: Long): Boolean =
        synchronized(lock) {
            ensureLoadedLocked(context.filesDir)
            val tomb = ledgerForLocked(profileId).deletedPlaylistItems["$playlistId|$trackId"] ?: return@synchronized false
            remoteUpdatedAtMs <= tomb.updatedAtMs
        }

    fun migrateIfNeeded(context: Context): MigrationResult {
        UserPreferences.getDeezerArlToken(context)
        return migrateWithPrefs(
            filesDir = context.filesDir,
            prefs = context.getSharedPreferences(PREFS_DATA, Context.MODE_PRIVATE),
            activeProfileId = UserPreferences.getAuraCoreProfileId(context),
        )
    }

    fun migrateWithPrefs(
        filesDir: File,
        prefs: android.content.SharedPreferences,
        activeProfileId: String,
    ): MigrationResult = synchronized(lock) {
        ensureLoadedLocked(filesDir)
        if (migratedSchemaVersion >= CURRENT_SCHEMA_VERSION) {
            return@synchronized MigrationResult(
                migratedNow = false,
                schemaVersion = migratedSchemaVersion,
                backupCreated = File(filesDir, FILE_BACKUP).isFile,
                quarantinedCount = quarantinedRecords.size,
            )
        }

        val favRaw = prefs.getString("aura_favorites_json", "[]") ?: "[]"
        val plRaw = prefs.getString("aura_playlists_json", "[]") ?: "[]"
        val plTracksRaw = prefs.getString("aura_playlist_tracks_json", "{}") ?: "{}"
        val followRaw = prefs.getString("aura_followed_artists", "[]") ?: "[]"

        val bFile = File(filesDir, FILE_BACKUP)
        if (!bFile.isFile) {
            val payload = JSONObject().apply {
                put("schemaVersion", 0)
                put("createdAtMs", System.currentTimeMillis())
                put("favRawB64", encodeB64(favRaw))
                put("favSha256", sha256Hex(favRaw))
                put("plRawB64", encodeB64(plRaw))
                put("plSha256", sha256Hex(plRaw))
                put("plTracksRawB64", encodeB64(plTracksRaw))
                put("plTracksSha256", sha256Hex(plTracksRaw))
                put("followRawB64", encodeB64(followRaw))
                put("followSha256", sha256Hex(followRaw))
            }
            atomicWrite(bFile, payload.toString(2))
        }

        val ledger = ledgerForLocked(activeProfileId)

        // Salvage valid playlists, quarantine malformed entries
        val plArr = runCatching { JSONArray(plRaw) }.getOrNull()
        if (plArr == null) {
            quarantinedRecords.add(QuarantinedRecord("aura_playlists_json", -1, plRaw.take(200), "invalid_json"))
        } else {
            val valid = JSONArray()
            for (i in 0 until plArr.length()) {
                val obj = plArr.optJSONObject(i)
                val id = obj?.optString("id").orEmpty().trim()
                if (obj == null || id.isBlank()) {
                    quarantinedRecords.add(
                        QuarantinedRecord("aura_playlists_json", i, plArr.opt(i)?.toString()?.take(180).orEmpty(), "missing_id")
                    )
                    continue
                }
                ledger.activePlaylists.putIfAbsent(id, System.currentTimeMillis())
                valid.put(obj)
            }
            if (valid.length() != plArr.length() && valid.length() > 0) {
                prefs.edit().putString("aura_playlists_json", valid.toString()).apply()
            }
        }

        val favArr = runCatching { JSONArray(favRaw) }.getOrNull()
        if (favArr == null) {
            quarantinedRecords.add(QuarantinedRecord("aura_favorites_json", -1, favRaw.take(200), "invalid_json"))
        } else {
            for (i in 0 until favArr.length()) {
                val obj = favArr.optJSONObject(i)
                val id = obj?.optString("id").orEmpty().trim()
                if (obj == null || id.isBlank()) {
                    quarantinedRecords.add(
                        QuarantinedRecord("aura_favorites_json", i, favArr.opt(i)?.toString()?.take(180).orEmpty(), "missing_id")
                    )
                } else {
                    ledger.likedTrackTimes.putIfAbsent(id, System.currentTimeMillis())
                }
            }
        }

        migratedSchemaVersion = CURRENT_SCHEMA_VERSION
        persistLocked(filesDir)
        MigrationResult(
            migratedNow = true,
            schemaVersion = migratedSchemaVersion,
            backupCreated = bFile.isFile,
            quarantinedCount = quarantinedRecords.size,
        )
    }

    fun rollbackFromBackup(context: Context): Result<Unit> =
        rollbackWithPrefs(context.filesDir, context.getSharedPreferences(PREFS_DATA, Context.MODE_PRIVATE))

    fun rollbackWithPrefs(filesDir: File, prefs: android.content.SharedPreferences): Result<Unit> = synchronized(lock) {
        ensureLoadedLocked(filesDir)
        val bFile = File(filesDir, FILE_BACKUP)
        if (!bFile.isFile) {
            return@synchronized Result.failure(IllegalStateException("Pre-migration backup not found"))
        }
        runCatching {
            val root = JSONObject(bFile.readText(Charsets.UTF_8))
            val fav = String(Base64.getDecoder().decode(root.getString("favRawB64")), Charsets.UTF_8)
            require(sha256Hex(fav) == root.optString("favSha256")) { "Favorites checksum mismatch" }
            val pl = String(Base64.getDecoder().decode(root.getString("plRawB64")), Charsets.UTF_8)
            require(sha256Hex(pl) == root.optString("plSha256")) { "Playlists checksum mismatch" }
            val plTracks = String(Base64.getDecoder().decode(root.getString("plTracksRawB64")), Charsets.UTF_8)
            require(sha256Hex(plTracks) == root.optString("plTracksSha256")) { "Playlist tracks checksum mismatch" }
            val follow = String(Base64.getDecoder().decode(root.getString("followRawB64")), Charsets.UTF_8)
            require(sha256Hex(follow) == root.optString("followSha256")) { "Follows checksum mismatch" }

            prefs.edit()
                .putString("aura_favorites_json", fav)
                .putString("aura_playlists_json", pl)
                .putString("aura_playlist_tracks_json", plTracks)
                .putString("aura_followed_artists", follow)
                .commit()

            migratedSchemaVersion = 0
            quarantinedRecords.clear()
            persistLocked(filesDir)
        }
    }

    fun recordLike(
        context: Context,
        profileId: String,
        track: Track,
        isLiked: Boolean,
        timestampMs: Long = System.currentTimeMillis(),
    ): OfflineMutation = recordLike(
        filesDir = context.filesDir,
        profileId = profileId,
        deviceId = UserPreferences.getOrCreateAuraCoreDeviceId(context),
        track = track,
        isLiked = isLiked,
        timestampMs = timestampMs,
    )

    fun recordLike(
        filesDir: File,
        profileId: String,
        deviceId: String,
        track: Track,
        isLiked: Boolean,
        timestampMs: Long = System.currentTimeMillis(),
    ): OfflineMutation = synchronized(lock) {
        ensureLoadedLocked(filesDir)
        val pid = canonicalProfileId(profileId)
        val ledger = ledgerForLocked(pid)
        if (isLiked) {
            ledger.unlikedTombstones.remove(track.id)
            ledger.likedTrackTimes[track.id] = timestampMs
        } else {
            ledger.likedTrackTimes.remove(track.id)
            ledger.unlikedTombstones[track.id] = Tombstone(ledger.lastRevision, timestampMs, deviceId)
        }
        val payload = JSONObject().apply {
            put("profileId", pid)
            put("entityType", "track")
            put("entityId", track.id)
            put("liked", isLiked)
            put("title", track.title)
            put("artist", track.artist)
            put("updatedAtMs", timestampMs)
        }
        val mut = OfflineMutation(
            id = "mut_${timestampMs}_like_${track.id}",
            profileId = pid,
            module = "sync",
            action = "like",
            entityType = "track",
            entityId = track.id,
            payloadJson = payload.toString(),
            timestampMs = timestampMs,
        )
        enqueueMutationLocked(ledger, mut)
        persistLocked(filesDir)
        mut
    }

    fun recordFollow(
        context: Context,
        profileId: String,
        artist: FollowedArtist,
        following: Boolean,
        timestampMs: Long = System.currentTimeMillis(),
    ): OfflineMutation = synchronized(lock) {
        ensureLoadedLocked(context.filesDir)
        val pid = canonicalProfileId(profileId)
        val ledger = ledgerForLocked(pid)
        val devId = UserPreferences.getOrCreateAuraCoreDeviceId(context)
        val key = artist.name.trim().lowercase()
        if (following) {
            ledger.unfollowedTombstones.remove(key)
        } else {
            ledger.unfollowedTombstones[key] = Tombstone(ledger.lastRevision, timestampMs, devId)
        }
        val entityId = artist.id.ifBlank { "name:${artist.name.trim()}" }
        val payload = JSONObject().apply {
            put("profileId", pid)
            put("entityType", "artist")
            put("entityId", entityId)
            put("liked", following)
            put("title", artist.name)
            put("artist", artist.name)
            put("updatedAtMs", timestampMs)
        }
        val mut = OfflineMutation(
            id = "mut_${timestampMs}_follow_$key",
            profileId = pid,
            module = "sync",
            action = "like",
            entityType = "artist",
            entityId = entityId,
            payloadJson = payload.toString(),
            timestampMs = timestampMs,
        )
        enqueueMutationLocked(ledger, mut)
        persistLocked(context.filesDir)
        mut
    }

    fun recordPlaylist(
        context: Context,
        profileId: String,
        playlist: Playlist,
        isDelete: Boolean,
        timestampMs: Long = System.currentTimeMillis(),
    ): OfflineMutation = recordPlaylist(
        filesDir = context.filesDir,
        profileId = profileId,
        deviceId = UserPreferences.getOrCreateAuraCoreDeviceId(context),
        playlist = playlist,
        isDelete = isDelete,
        timestampMs = timestampMs,
    )

    fun recordPlaylist(
        filesDir: File,
        profileId: String,
        deviceId: String,
        playlist: Playlist,
        isDelete: Boolean,
        timestampMs: Long = System.currentTimeMillis(),
    ): OfflineMutation = synchronized(lock) {
        ensureLoadedLocked(filesDir)
        val pid = canonicalProfileId(profileId)
        val ledger = ledgerForLocked(pid)
        if (isDelete) {
            ledger.activePlaylists.remove(playlist.id)
            ledger.deletedPlaylists[playlist.id] = Tombstone(ledger.lastRevision, timestampMs, deviceId)
        } else {
            ledger.deletedPlaylists.remove(playlist.id)
            ledger.activePlaylists[playlist.id] = timestampMs
        }
        val payload = JSONObject().apply {
            put("profileId", pid)
            put("playlistId", playlist.id)
            put("name", playlist.name)
            put("description", playlist.subtitle)
            put("deleted", isDelete)
            put("updatedAtMs", timestampMs)
        }
        val mut = OfflineMutation(
            id = "mut_${timestampMs}_pl_${playlist.id}",
            profileId = pid,
            module = "music",
            action = "playlist",
            entityType = "playlist",
            entityId = playlist.id,
            payloadJson = payload.toString(),
            timestampMs = timestampMs,
        )
        enqueueMutationLocked(ledger, mut)
        persistLocked(filesDir)
        mut
    }

    fun recordPlaylistItem(
        context: Context,
        profileId: String,
        playlistId: String,
        track: Track,
        isDelete: Boolean,
        timestampMs: Long = System.currentTimeMillis(),
    ): OfflineMutation = synchronized(lock) {
        ensureLoadedLocked(context.filesDir)
        val pid = canonicalProfileId(profileId)
        val ledger = ledgerForLocked(pid)
        val devId = UserPreferences.getOrCreateAuraCoreDeviceId(context)
        val itemKey = "$playlistId|${track.id}"
        if (isDelete) {
            ledger.deletedPlaylistItems[itemKey] = Tombstone(ledger.lastRevision, timestampMs, devId)
        } else {
            ledger.deletedPlaylistItems.remove(itemKey)
        }
        val itemObj = JSONObject().apply {
            put("id", track.id)
            put("title", track.title)
            put("artist", track.artist)
            put("album", track.album)
            put("durationMs", track.durationSeconds * 1000L)
            put("source", track.origin.ifBlank { "local" })
            put("deleted", isDelete)
        }
        val payload = JSONObject().apply {
            put("profileId", pid)
            put("playlistId", playlistId)
            put("item", itemObj)
            put("deleted", isDelete)
            put("updatedAtMs", timestampMs)
        }
        val mut = OfflineMutation(
            id = "mut_${timestampMs}_pli_${playlistId}_${track.id}",
            profileId = pid,
            module = "music",
            action = "playlistItem",
            entityType = "playlist_item",
            entityId = itemKey,
            payloadJson = payload.toString(),
            timestampMs = timestampMs,
        )
        enqueueMutationLocked(ledger, mut)
        persistLocked(context.filesDir)
        mut
    }

    fun recordProgress(
        context: Context,
        profileId: String,
        track: Track,
        positionMs: Long,
        durationMs: Long,
        status: String,
        timestampMs: Long = System.currentTimeMillis(),
    ): OfflineMutation = synchronized(lock) {
        ensureLoadedLocked(context.filesDir)
        val pid = canonicalProfileId(profileId)
        val ledger = ledgerForLocked(pid)
        val payload = JSONObject().apply {
            put("profileId", pid)
            put("media_id", track.id)
            put("media_type", "audio")
            put("title", track.title)
            put("position_ms", positionMs.coerceAtLeast(0L))
            put("duration_ms", durationMs.coerceAtLeast(0L))
            put("status", status)
            put("updated_at_ms", timestampMs)
        }
        val mut = OfflineMutation(
            id = "mut_${timestampMs}_prog_${track.id}",
            profileId = pid,
            module = "media",
            action = "progress",
            entityType = "progress",
            entityId = track.id,
            payloadJson = payload.toString(),
            timestampMs = timestampMs,
        )
        enqueueMutationLocked(ledger, mut)
        persistLocked(context.filesDir)
        mut
    }

    fun acknowledgeMutation(context: Context, profileId: String, mutationId: String) =
        acknowledgeMutation(context.filesDir, profileId, mutationId)

    fun acknowledgeMutation(filesDir: File, profileId: String, mutationId: String) = synchronized(lock) {
        ensureLoadedLocked(filesDir)
        val ledger = ledgerForLocked(profileId)
        if (ledger.pendingMutations.removeAll { it.id == mutationId }) {
            persistLocked(filesDir)
        }
    }

    fun applyDeltaResponse(
        context: Context,
        activeProfileId: String,
        rawJson: String,
    ): Result<DeltaApplyResult> = applyDeltaResponse(
        filesDir = context.filesDir,
        activeProfileId = activeProfileId,
        deviceId = UserPreferences.getOrCreateAuraCoreDeviceId(context),
        rawJson = rawJson,
    )

    fun applyDeltaResponse(
        filesDir: File,
        activeProfileId: String,
        deviceId: String,
        rawJson: String,
    ): Result<DeltaApplyResult> = synchronized(lock) {
        ensureLoadedLocked(filesDir)
        val expectedPid = canonicalProfileId(activeProfileId)
        val root = runCatching { JSONObject(rawJson) }.getOrElse {
            return@synchronized Result.failure(IllegalArgumentException("Malformed delta payload"))
        }
        val respPidRaw = root.optString("profileId").ifBlank { root.optString("profile_id") }
        if (respPidRaw.isBlank()) {
            return@synchronized Result.failure(IllegalArgumentException("Delta missing profileId"))
        }
        val respPid = canonicalProfileId(respPidRaw)
        if (respPid != expectedPid) {
            return@synchronized Result.failure(SecurityException("Cross-profile delta rejected: $respPid != $expectedPid"))
        }
        val eventsArr = root.optJSONArray("events")
            ?: return@synchronized Result.failure(IllegalArgumentException("Delta missing events array"))

        val ledger = ledgerForLocked(expectedPid)
        val prevCursor = ledger.lastRevision
        var maxCursor = prevCursor
        var applied = 0
        var dupSkipped = 0
        val playlistDeletes = linkedSetOf<String>()
        val unlikedIds = linkedSetOf<String>()
        val likedTracks = mutableListOf<Track>()
        val updatedPlaylists = mutableListOf<Pair<Playlist, List<Track>>>()

        for (i in 0 until eventsArr.length()) {
            val ev = eventsArr.optJSONObject(i)
                ?: return@synchronized Result.failure(IllegalArgumentException("Malformed event object at $i"))
            val rev = ev.optLong("revision", -1L)
            val evPidRaw = ev.optString("profile_id").ifBlank { ev.optString("profileId") }
            val entityType = ev.optString("entity_type").ifBlank { ev.optString("entityType") }
            val entityId = ev.optString("entity_id").ifBlank { ev.optString("entityId") }
            val operation = ev.optString("operation")
            if (rev <= 0L || entityType.isBlank()) {
                return@synchronized Result.failure(IllegalArgumentException("Malformed event fields at $i"))
            }
            if (evPidRaw.isNotBlank() && canonicalProfileId(evPidRaw) != expectedPid) {
                return@synchronized Result.failure(SecurityException("Cross-profile event rejected at rev=$rev"))
            }
            if (rev in ledger.seenRevisions || rev <= prevCursor) {
                dupSkipped++
                continue
            }

            val tsMs = ev.optLong("timestamp_ms", System.currentTimeMillis())
            val sourceDev = ev.optString("source_device_id", "")
            val payloadObj = ev.optString("payload_json").takeIf { it.isNotBlank() }?.let { raw ->
                runCatching { JSONObject(raw) }.getOrNull()
                    ?: return@synchronized Result.failure(IllegalArgumentException("Malformed payload_json at rev=$rev"))
            } ?: JSONObject()

            when (entityType) {
                "favorite" -> {
                    val liked = operation != "delete" && payloadObj.optBoolean("liked", true)
                    val targetId = entityId.removePrefix("track:")
                    val localTomb = ledger.unlikedTombstones[targetId]
                    val localTs = maxOf(ledger.likedTrackTimes[targetId] ?: 0L, localTomb?.updatedAtMs ?: 0L)
                    val res = AuraSdkBridge.resolveSyncConflict(
                        localRev = localTomb?.revision ?: 0L,
                        localTsMs = localTs,
                        localDeleted = localTomb != null,
                        localDeviceId = localTomb?.deviceId ?: deviceId,
                        remoteRev = rev,
                        remoteTsMs = tsMs,
                        remoteDeleted = !liked,
                        remoteDeviceId = sourceDev,
                    )
                    if (res.remoteWins) {
                        if (liked) {
                            ledger.unlikedTombstones.remove(targetId)
                            ledger.likedTrackTimes[targetId] = tsMs
                            likedTracks.add(
                                Track(
                                    id = targetId,
                                    title = payloadObj.optString("title").ifBlank { targetId },
                                    artist = payloadObj.optString("artist").ifBlank { "AuraCore" },
                                    album = "",
                                    origin = if (targetId.startsWith("amc:")) "amc" else "deezer",
                                    isLiked = true,
                                )
                            )
                        } else {
                            ledger.likedTrackTimes.remove(targetId)
                            ledger.unlikedTombstones[targetId] = Tombstone(rev, tsMs, sourceDev)
                            unlikedIds.add(targetId)
                        }
                    }
                }
                "playlist" -> {
                    val deleted = operation == "delete" || payloadObj.optBoolean("deleted", false)
                    val localTomb = ledger.deletedPlaylists[entityId]
                    val localTs = maxOf(ledger.activePlaylists[entityId] ?: 0L, localTomb?.updatedAtMs ?: 0L)
                    val res = AuraSdkBridge.resolveSyncConflict(
                        localRev = localTomb?.revision ?: 0L,
                        localTsMs = localTs,
                        localDeleted = localTomb != null,
                        localDeviceId = localTomb?.deviceId ?: deviceId,
                        remoteRev = rev,
                        remoteTsMs = tsMs,
                        remoteDeleted = deleted,
                        remoteDeviceId = sourceDev,
                    )
                    if (res.remoteWins) {
                        if (deleted) {
                            ledger.activePlaylists.remove(entityId)
                            ledger.deletedPlaylists[entityId] = Tombstone(rev, tsMs, sourceDev)
                            playlistDeletes.add(entityId)
                        } else {
                            ledger.deletedPlaylists.remove(entityId)
                            ledger.activePlaylists[entityId] = tsMs
                            val parsed = parseOrderedPlaylistItems(payloadObj.optJSONArray("items") ?: JSONArray())
                            val title = payloadObj.optString("title").ifBlank { payloadObj.optString("name", "Playlist") }
                            val desc = payloadObj.optString("description", "")
                            updatedPlaylists.add(
                                Playlist(
                                    id = entityId,
                                    name = title,
                                    subtitle = desc.ifBlank { "${parsed.size} ${if (parsed.size == 1) "Song" else "Songs"}" },
                                    trackCount = parsed.size,
                                    coverUrl = parsed.firstOrNull()?.coverUrl.orEmpty(),
                                ) to parsed
                            )
                        }
                    }
                }
            }

            rememberSeenRevisionLocked(ledger, rev)
            if (rev > maxCursor) maxCursor = rev
            applied++
        }

        val reportedLatest = root.optLong("latestRevision", root.optLong("latest_revision", maxCursor))
        if (eventsArr.length() == 0 && reportedLatest > maxCursor) maxCursor = reportedLatest
        ledger.lastRevision = maxCursor
        persistLocked(filesDir)

        Result.success(
            DeltaApplyResult(
                profileId = expectedPid,
                previousCursor = prevCursor,
                newCursor = maxCursor,
                appliedEvents = applied,
                duplicateEventsSkipped = dupSkipped,
                playlistDeletes = playlistDeletes,
                unlikedTrackIds = unlikedIds,
                likedTracks = likedTracks,
                updatedPlaylists = updatedPlaylists,
            )
        )
    }

    private fun parseOrderedPlaylistItems(arr: JSONArray): List<Track> {
        val raw = mutableListOf<Pair<Int, Track>>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val mid = obj.optString("media_id").ifBlank { obj.optString("id") }
            if (mid.isBlank()) continue
            val pos = obj.optInt("position", i)
            raw.add(
                pos to Track(
                    id = mid,
                    title = obj.optString("title").ifBlank { mid },
                    artist = obj.optString("artist").ifBlank { "Unknown Artist" },
                    album = obj.optString("album", ""),
                    origin = obj.optString("source", if (mid.startsWith("amc:")) "amc" else "deezer"),
                    durationSeconds = (obj.optLong("duration_ms", obj.optLong("durationMs", 0L)) / 1000L).toInt().coerceAtLeast(0),
                )
            )
        }
        return raw.sortedBy { it.first }.map { it.second }
    }

    private fun enqueueMutationLocked(ledger: ProfileLedger, mut: OfflineMutation) {
        ledger.pendingMutations.removeAll { it.module == mut.module && it.action == mut.action && it.entityId == mut.entityId }
        ledger.pendingMutations.add(mut)
        if (ledger.pendingMutations.size > 500) ledger.pendingMutations.removeAt(0)
    }

    private fun rememberSeenRevisionLocked(ledger: ProfileLedger, rev: Long) {
        ledger.seenRevisions.add(rev)
        if (ledger.seenRevisions.size > 1000) {
            val it = ledger.seenRevisions.iterator()
            if (it.hasNext()) {
                it.next()
                it.remove()
            }
        }
    }

    private fun ledgerForLocked(profileId: String): ProfileLedger {
        val cid = canonicalProfileId(profileId)
        return ledgers.getOrPut(cid) { ProfileLedger(cid) }
    }

    private fun persistLocked(dir: File) {
        val root = JSONObject().apply {
            put("schemaVersion", migratedSchemaVersion)
            put("updatedAtMs", System.currentTimeMillis())
            put(
                "quarantinedRecords",
                JSONArray().apply {
                    quarantinedRecords.forEach { q ->
                        put(
                            JSONObject().apply {
                                put("key", q.key)
                                put("index", q.index)
                                put("rawSnippet", q.rawSnippet)
                                put("reason", q.reason)
                            }
                        )
                    }
                },
            )
            put(
                "profiles",
                JSONObject().apply {
                    ledgers.forEach { (pid, l) ->
                        put(
                            pid,
                            JSONObject().apply {
                                put("lastRevision", l.lastRevision)
                                put("seenRevisions", JSONArray(l.seenRevisions.toList()))
                                put("unlikedTombstones", writeTombstones(l.unlikedTombstones))
                                put("deletedPlaylists", writeTombstones(l.deletedPlaylists))
                                put("deletedPlaylistItems", writeTombstones(l.deletedPlaylistItems))
                                put("unfollowedTombstones", writeTombstones(l.unfollowedTombstones))
                                put(
                                    "pendingMutations",
                                    JSONArray().apply {
                                        l.pendingMutations.forEach { m ->
                                            put(
                                                JSONObject().apply {
                                                    put("id", m.id)
                                                    put("profileId", m.profileId)
                                                    put("module", m.module)
                                                    put("action", m.action)
                                                    put("entityType", m.entityType)
                                                    put("entityId", m.entityId)
                                                    put("payloadJson", m.payloadJson)
                                                    put("timestampMs", m.timestampMs)
                                                }
                                            )
                                        }
                                    },
                                )
                            },
                        )
                    }
                },
            )
        }
        atomicWrite(File(dir, FILE_LEDGER), root.toString(2))
    }

    private fun readTombstones(obj: JSONObject?, out: LinkedHashMap<String, Tombstone>) {
        if (obj == null) return
        obj.keys().forEach { k ->
            val v = obj.optJSONObject(k) ?: return@forEach
            out[k] = Tombstone(v.optLong("revision", 0L), v.optLong("updatedAtMs", 0L), v.optString("deviceId", ""))
        }
    }

    private fun writeTombstones(map: Map<String, Tombstone>): JSONObject = JSONObject().apply {
        map.forEach { (k, t) ->
            put(k, JSONObject().put("revision", t.revision).put("updatedAtMs", t.updatedAtMs).put("deviceId", t.deviceId))
        }
    }

    private fun atomicWrite(target: File, text: String) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeText(text, Charsets.UTF_8)
        Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    private fun encodeB64(raw: String): String =
        Base64.getEncoder().encodeToString(raw.toByteArray(Charsets.UTF_8))

    private fun sha256Hex(raw: String): String =
        MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
}
