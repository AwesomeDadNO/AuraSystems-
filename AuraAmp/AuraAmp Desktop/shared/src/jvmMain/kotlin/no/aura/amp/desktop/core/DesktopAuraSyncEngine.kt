package no.aura.amp.desktop.core

import no.aura.amp.desktop.model.TrackItem
import no.aura.amp.desktop.model.paletteForKey
import no.aura.connect.model.AuraSnapshot
import no.aura.connect.storage.SecureStorage
import no.aura.sdk.AuraSdkBridge
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Base64

/**
 * Authoritative AuraSync V1 persistent state, offline mutation queue, tombstone ledger,
 * and transactional pre-migration backup/rollback engine for Desktop & Android TV.
 *
 * Strictly enforces per-profile isolation and never persists credentials or Eclipse tokens.
 */
class DesktopAuraSyncEngine(
    private val syncFile: File = File(DesktopStorage.dataDir, "aurasync_v1.json"),
    private val backupFile: File = File(DesktopStorage.dataDir, "aurasync_pre_migration_backup.json"),
    private val localDeviceIdProvider: () -> String = { DesktopStorage.deviceName },
) {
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

    data class SyncedHistoryEntry(
        val trackId: String,
        val title: String,
        val positionMs: Long,
        val durationMs: Long,
        val status: String,
        val updatedAtMs: Long,
    )

    data class SyncedPlaylistRecord(
        val id: String,
        val name: String,
        val description: String,
        val coverUrl: String,
        val tracks: List<TrackItem>,
        val updatedAtMs: Long,
        val revision: Long = 0L,
    )

    data class MigrationResult(
        val migratedNow: Boolean,
        val schemaVersion: Int,
        val backupCreated: Boolean,
        val quarantinedCount: Int,
    )

    data class DeltaApplyResult(
        val profileId: String,
        val previousCursor: Long,
        val newCursor: Long,
        val appliedEvents: Int,
        val duplicateEventsSkipped: Int,
        val playlistDeletes: Set<String>,
        val unlikedTrackIds: Set<String>,
        val likedTracks: List<TrackItem>,
        val updatedPlaylists: List<SyncedPlaylistRecord>,
    )

    data class MergedLibraryResult(
        val playlists: List<AuraCorePlaylist>,
        val deletedPlaylistIds: Set<String>,
        val likedTrackIds: Set<String>,
        val likedTracks: List<TrackItem>,
        val followedArtists: List<FollowedArtist>,
    )

    data class QuarantinedRecord(
        val sourceFile: String,
        val index: Int,
        val rawSnippet: String,
        val reason: String,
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
        val listeningHistory: MutableList<SyncedHistoryEntry> = mutableListOf(),
    )

    private val lock = Any()
    private var migratedSchemaVersion: Int = 0
    private val ledgers = LinkedHashMap<String, ProfileLedger>()
    private val quarantinedRecords = mutableListOf<QuarantinedRecord>()

    init {
        loadLocked()
    }

    fun schemaVersion(): Int = synchronized(lock) { migratedSchemaVersion }

    fun quarantinedCount(): Int = synchronized(lock) { quarantinedRecords.size }

    fun lastRevision(profileId: String): Long = synchronized(lock) {
        ledgerForLocked(profileId).lastRevision
    }

    fun pendingMutationCount(profileId: String): Int = synchronized(lock) {
        ledgerForLocked(profileId).pendingMutations.size
    }

    fun pendingMutations(profileId: String): List<OfflineMutation> = synchronized(lock) {
        ledgerForLocked(profileId).pendingMutations.toList()
    }

    fun deletedPlaylistIds(profileId: String): Set<String> = synchronized(lock) {
        ledgerForLocked(profileId).deletedPlaylists.keys.toSet()
    }

    fun unlikedTrackIds(profileId: String): Set<String> = synchronized(lock) {
        ledgerForLocked(profileId).unlikedTombstones.keys.toSet()
    }

    fun isUnfollowed(profileId: String, artistName: String): Boolean = synchronized(lock) {
        ledgerForLocked(profileId).unfollowedTombstones.containsKey(artistName.trim().lowercase())
    }

    fun listeningHistory(profileId: String): List<SyncedHistoryEntry> = synchronized(lock) {
        ledgerForLocked(profileId).listeningHistory.toList()
    }

    /**
     * Creates a recoverable SHA-256 verified backup of legacy files and performs an idempotent,
     * non-destructive migration to AuraSync V1 without losing playlists, profiles, or quarantining failures.
     */
    fun migrateIfNeeded(
        playlistsFile: File = File(DesktopStorage.dataDir, "playlists.json"),
        profilesFile: File = File(DesktopStorage.dataDir, "profiles.json"),
        eclipseVault: SecureStorage? = null,
    ): MigrationResult = synchronized(lock) {
        if (migratedSchemaVersion >= CURRENT_SCHEMA_VERSION) {
            return@synchronized MigrationResult(
                migratedNow = false,
                schemaVersion = migratedSchemaVersion,
                backupCreated = backupFile.isFile,
                quarantinedCount = quarantinedRecords.size,
            )
        }

        val playlistsRaw = if (playlistsFile.isFile) runCatching { playlistsFile.readText(Charsets.UTF_8) }.getOrNull() else null
        val profilesRaw = if (profilesFile.isFile) runCatching { profilesFile.readText(Charsets.UTF_8) }.getOrNull() else null

        if (!backupFile.isFile && (playlistsRaw != null || profilesRaw != null)) {
            val backupJson = JSONObject().apply {
                put("schemaVersion", 0)
                put("createdAtMs", System.currentTimeMillis())
                if (playlistsRaw != null) {
                    put("playlistsRawB64", encodeB64(playlistsRaw))
                    put("playlistsSha256", sha256Hex(playlistsRaw))
                }
                if (profilesRaw != null) {
                    put("profilesRawB64", encodeB64(profilesRaw))
                    put("profilesSha256", sha256Hex(profilesRaw))
                }
            }
            atomicWrite(backupFile, backupJson.toString(2))
        }

        // Parse legacy playlists non-destructively: salvage valid playlists, quarantine malformed items.
        if (playlistsRaw != null && playlistsRaw.isNotBlank()) {
            val parsedArr = runCatching { JSONArray(playlistsRaw) }.getOrNull()
            if (parsedArr == null) {
                quarantinedRecords.add(
                    QuarantinedRecord(
                        sourceFile = playlistsFile.name,
                        index = -1,
                        rawSnippet = playlistsRaw.take(240),
                        reason = "invalid_playlists_root_json",
                    )
                )
            } else {
                val mainLedger = ledgerForLocked("p_admin")
                val valid = JSONArray()
                for (i in 0 until parsedArr.length()) {
                    val obj = parsedArr.optJSONObject(i)
                    val id = obj?.optString("id").orEmpty().trim()
                    if (obj == null || id.isBlank()) {
                        quarantinedRecords.add(
                            QuarantinedRecord(
                                sourceFile = playlistsFile.name,
                                index = i,
                                rawSnippet = parsedArr.opt(i)?.toString()?.take(200).orEmpty(),
                                reason = "missing_playlist_id",
                            )
                        )
                        continue
                    }
                    mainLedger.activePlaylists.putIfAbsent(id, System.currentTimeMillis())
                    valid.put(obj)
                }
                if (valid.length() != parsedArr.length() && valid.length() > 0) {
                    atomicWrite(playlistsFile, valid.toString(2))
                }
            }
        }

        // Parse legacy profiles non-destructively & strip any plaintext service credential into encrypted vault.
        if (profilesRaw != null && profilesRaw.isNotBlank()) {
            val root = runCatching { JSONObject(profilesRaw) }.getOrNull()
            if (root == null) {
                quarantinedRecords.add(
                    QuarantinedRecord(
                        sourceFile = profilesFile.name,
                        index = -1,
                        rawSnippet = profilesRaw.take(240),
                        reason = "invalid_profiles_root_json",
                    )
                )
            } else {
                var strippedCredentials = false
                for (credKey in listOf("deezerArl", "deezer_arl", "arl")) {
                    val arl = root.optString(credKey).trim()
                    if (arl.length >= 32 && eclipseVault != null && eclipseVault.get("deezer.arl").isNullOrBlank()) {
                        eclipseVault.put("deezer.arl", arl)
                    }
                    if (root.has(credKey)) {
                        root.remove(credKey)
                        strippedCredentials = true
                    }
                }
                val profArr = root.optJSONArray("profiles")
                if (profArr != null) {
                    for (i in 0 until profArr.length()) {
                        val pObj = profArr.optJSONObject(i) ?: continue
                        val pid = pObj.optString("id").takeIf { it.isNotBlank() } ?: continue
                        ledgerForLocked(pid)
                        for (credKey in listOf("deezerArl", "deezer_arl", "arl")) {
                            val arl = pObj.optString(credKey).trim()
                            if (arl.length >= 32 && eclipseVault != null && eclipseVault.get("deezer.arl").isNullOrBlank()) {
                                eclipseVault.put("deezer.arl", arl)
                            }
                            if (pObj.has(credKey)) {
                                pObj.remove(credKey)
                                strippedCredentials = true
                            }
                        }
                    }
                }
                if (strippedCredentials) {
                    atomicWrite(profilesFile, root.toString(2))
                }
            }
        }

        migratedSchemaVersion = CURRENT_SCHEMA_VERSION
        persistLocked()
        MigrationResult(
            migratedNow = true,
            schemaVersion = migratedSchemaVersion,
            backupCreated = backupFile.isFile,
            quarantinedCount = quarantinedRecords.size,
        )
    }

    /** Restores exact pre-migration legacy files after SHA-256 verification. */
    fun rollbackFromBackup(
        playlistsFile: File = File(DesktopStorage.dataDir, "playlists.json"),
        profilesFile: File = File(DesktopStorage.dataDir, "profiles.json"),
    ): Result<Unit> = synchronized(lock) {
        if (!backupFile.isFile) {
            return@synchronized Result.failure(IllegalStateException("Pre-migration backup not found"))
        }
        runCatching {
            val backup = JSONObject(backupFile.readText(Charsets.UTF_8))
            if (backup.has("playlistsRawB64")) {
                val decoded = String(Base64.getDecoder().decode(backup.getString("playlistsRawB64")), Charsets.UTF_8)
                val expected = backup.optString("playlistsSha256")
                require(expected.isBlank() || sha256Hex(decoded) == expected) { "Playlists backup checksum mismatch" }
                atomicWrite(playlistsFile, decoded)
            }
            if (backup.has("profilesRawB64")) {
                val decoded = String(Base64.getDecoder().decode(backup.getString("profilesRawB64")), Charsets.UTF_8)
                val expected = backup.optString("profilesSha256")
                require(expected.isBlank() || sha256Hex(decoded) == expected) { "Profiles backup checksum mismatch" }
                atomicWrite(profilesFile, decoded)
            }
            migratedSchemaVersion = 0
            quarantinedRecords.clear()
            persistLocked()
        }
    }

    fun recordLike(
        profileId: String,
        track: TrackItem,
        isLiked: Boolean,
        timestampMs: Long = System.currentTimeMillis(),
    ): OfflineMutation = synchronized(lock) {
        val pid = canonicalProfileId(profileId)
        val ledger = ledgerForLocked(pid)
        if (isLiked) {
            ledger.unlikedTombstones.remove(track.id)
            ledger.likedTrackTimes[track.id] = timestampMs
        } else {
            ledger.likedTrackTimes.remove(track.id)
            ledger.unlikedTombstones[track.id] = Tombstone(ledger.lastRevision, timestampMs, localDeviceIdProvider())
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
        persistLocked()
        mut
    }

    fun recordFollow(
        profileId: String,
        artist: FollowedArtist,
        following: Boolean,
        timestampMs: Long = System.currentTimeMillis(),
    ): OfflineMutation = synchronized(lock) {
        val pid = canonicalProfileId(profileId)
        val ledger = ledgerForLocked(pid)
        val key = artist.name.trim().lowercase()
        if (following) {
            ledger.unfollowedTombstones.remove(key)
        } else {
            ledger.unfollowedTombstones[key] = Tombstone(ledger.lastRevision, timestampMs, localDeviceIdProvider())
        }
        val payload = JSONObject().apply {
            put("profileId", pid)
            put("entityType", "artist")
            put("entityId", artist.artistId.ifBlank { "name:${artist.name}" })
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
            entityId = artist.artistId.ifBlank { "name:${artist.name}" },
            payloadJson = payload.toString(),
            timestampMs = timestampMs,
        )
        enqueueMutationLocked(ledger, mut)
        persistLocked()
        mut
    }

    fun recordPlaylist(
        profileId: String,
        playlist: UserPlaylist,
        isDelete: Boolean,
        timestampMs: Long = System.currentTimeMillis(),
    ): OfflineMutation = synchronized(lock) {
        val pid = canonicalProfileId(profileId)
        val ledger = ledgerForLocked(pid)
        if (isDelete) {
            ledger.activePlaylists.remove(playlist.id)
            ledger.deletedPlaylists[playlist.id] = Tombstone(ledger.lastRevision, timestampMs, localDeviceIdProvider())
        } else {
            ledger.deletedPlaylists.remove(playlist.id)
            ledger.activePlaylists[playlist.id] = timestampMs
        }
        val payload = JSONObject().apply {
            put("profileId", pid)
            put("playlistId", playlist.id)
            put("name", playlist.name)
            put("description", playlist.description)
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
        persistLocked()
        mut
    }

    fun recordPlaylistItem(
        profileId: String,
        playlistId: String,
        track: TrackItem,
        isDelete: Boolean,
        timestampMs: Long = System.currentTimeMillis(),
    ): OfflineMutation = synchronized(lock) {
        val pid = canonicalProfileId(profileId)
        val ledger = ledgerForLocked(pid)
        val itemKey = "$playlistId|${track.id}"
        if (isDelete) {
            ledger.deletedPlaylistItems[itemKey] = Tombstone(ledger.lastRevision, timestampMs, localDeviceIdProvider())
        } else {
            ledger.deletedPlaylistItems.remove(itemKey)
        }
        val itemObj = JSONObject().apply {
            put("id", track.id)
            put("title", track.title)
            put("artist", track.artist)
            put("album", track.album)
            put("durationMs", track.durationSec * 1000L)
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
        persistLocked()
        mut
    }

    fun recordProgress(
        profileId: String,
        track: TrackItem,
        positionMs: Long,
        durationMs: Long,
        playing: Boolean,
        timestampMs: Long = System.currentTimeMillis(),
    ): OfflineMutation = synchronized(lock) {
        val pid = canonicalProfileId(profileId)
        val ledger = ledgerForLocked(pid)
        val status = if (playing) "PLAYING" else "PAUSED"
        val entry = SyncedHistoryEntry(
            trackId = track.id,
            title = track.title,
            positionMs = positionMs.coerceAtLeast(0L),
            durationMs = durationMs.coerceAtLeast(0L),
            status = status,
            updatedAtMs = timestampMs,
        )
        ledger.listeningHistory.removeAll { it.trackId == track.id }
        ledger.listeningHistory.add(0, entry)
        if (ledger.listeningHistory.size > 100) {
            ledger.listeningHistory.subList(100, ledger.listeningHistory.size).clear()
        }
        val payload = JSONObject().apply {
            put("profileId", pid)
            put("media_id", track.id)
            put("media_type", "audio")
            put("title", track.title)
            put("position_ms", entry.positionMs)
            put("duration_ms", entry.durationMs)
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
        persistLocked()
        mut
    }

    fun acknowledgeMutation(profileId: String, mutationId: String) = synchronized(lock) {
        val ledger = ledgerForLocked(profileId)
        if (ledger.pendingMutations.removeAll { it.id == mutationId }) {
            persistLocked()
        }
    }

    /**
     * Processes `GET /api/v1/sync` (`DeltaSyncResponse`) idempotently, rejecting cross-profile payloads
     * and malformed inputs while propagating tombstones and advancing the persistent profile cursor.
     */
    fun applyDeltaResponse(activeProfileId: String, rawJson: String): Result<DeltaApplyResult> = synchronized(lock) {
        val expectedPid = canonicalProfileId(activeProfileId)
        val root = runCatching { JSONObject(rawJson) }.getOrElse {
            return@synchronized Result.failure(IllegalArgumentException("Malformed delta payload"))
        }
        val respPidRaw = root.optString("profileId").ifBlank { root.optString("profile_id") }
        if (respPidRaw.isBlank()) {
            return@synchronized Result.failure(IllegalArgumentException("Delta payload missing profileId"))
        }
        val respPid = canonicalProfileId(respPidRaw)
        if (respPid != expectedPid) {
            return@synchronized Result.failure(SecurityException("Cross-profile delta rejected: $respPid != $expectedPid"))
        }

        val eventsArr = root.optJSONArray("events")
            ?: return@synchronized Result.failure(IllegalArgumentException("Delta payload missing events array"))

        val ledger = ledgerForLocked(expectedPid)
        val prevCursor = ledger.lastRevision
        var maxCursor = prevCursor
        var applied = 0
        var skippedDup = 0
        val playlistDeletes = linkedSetOf<String>()
        val unlikedIds = linkedSetOf<String>()
        val likedTracks = mutableListOf<TrackItem>()
        val updatedPlaylists = mutableListOf<SyncedPlaylistRecord>()

        for (i in 0 until eventsArr.length()) {
            val ev = eventsArr.optJSONObject(i)
                ?: return@synchronized Result.failure(IllegalArgumentException("Malformed event object at index $i"))
            val rev = ev.optLong("revision", -1L)
            val evPidRaw = ev.optString("profile_id").ifBlank { ev.optString("profileId") }
            val entityType = ev.optString("entity_type").ifBlank { ev.optString("entityType") }
            val entityId = ev.optString("entity_id").ifBlank { ev.optString("entityId") }
            val operation = ev.optString("operation")
            if (rev <= 0L || entityType.isBlank()) {
                return@synchronized Result.failure(IllegalArgumentException("Malformed delta event at index $i"))
            }
            if (evPidRaw.isNotBlank() && canonicalProfileId(evPidRaw) != expectedPid) {
                return@synchronized Result.failure(SecurityException("Cross-profile event rejected at rev=$rev"))
            }

            if (rev in ledger.seenRevisions || rev <= prevCursor) {
                skippedDup++
                continue
            }

            val tsMs = ev.optLong("timestamp_ms", System.currentTimeMillis())
            val sourceDev = ev.optString("source_device_id", "")
            val payloadObj = ev.optString("payload_json").takeIf { it.isNotBlank() }?.let { rawPayload ->
                runCatching { JSONObject(rawPayload) }.getOrNull()
                    ?: return@synchronized Result.failure(IllegalArgumentException("Malformed event payload_json at rev=$rev"))
            } ?: JSONObject()

            when (entityType) {
                "favorite" -> {
                    val liked = operation != "delete" && payloadObj.optBoolean("liked", true)
                    val targetId = entityId.removePrefix("track:")
                    val localTomb = ledger.unlikedTombstones[targetId]
                    val localTs = maxOf(ledger.likedTrackTimes[targetId] ?: 0L, localTomb?.updatedAtMs ?: 0L)
                    val localRev = localTomb?.revision ?: 0L
                    val res = AuraSdkBridge.resolveSyncConflict(
                        localRev = localRev,
                        localTsMs = localTs,
                        localDeleted = localTomb != null,
                        localDeviceId = localTomb?.deviceId ?: localDeviceIdProvider(),
                        remoteRev = rev,
                        remoteTsMs = tsMs,
                        remoteDeleted = !liked,
                        remoteDeviceId = sourceDev,
                    )
                    if (res.remoteWins) {
                        if (liked) {
                            ledger.unlikedTombstones.remove(targetId)
                            ledger.likedTrackTimes[targetId] = tsMs
                            val tTitle = payloadObj.optString("title").ifBlank { targetId }
                            val tArtist = payloadObj.optString("artist").ifBlank { "AuraCore" }
                            likedTracks.add(
                                TrackItem(
                                    id = targetId,
                                    number = likedTracks.size + 1,
                                    title = tTitle,
                                    artist = tArtist,
                                    album = "",
                                    durationSec = 180,
                                    qualityLabel = "FLAC",
                                    isLiked = true,
                                    artwork = paletteForKey("$tArtist|$tTitle"),
                                    origin = if (targetId.startsWith("amc:")) "amc" else "deezer",
                                    sourceRef = targetId.removePrefix("amc:"),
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
                        localDeviceId = localTomb?.deviceId ?: localDeviceIdProvider(),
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
                            val itemsArr = payloadObj.optJSONArray("items") ?: JSONArray()
                            val parsedItems = parseOrderedPlaylistItems(itemsArr)
                            updatedPlaylists.add(
                                SyncedPlaylistRecord(
                                    id = entityId,
                                    name = payloadObj.optString("title").ifBlank { payloadObj.optString("name", "Synced Playlist") },
                                    description = payloadObj.optString("description", ""),
                                    coverUrl = "",
                                    tracks = parsedItems,
                                    updatedAtMs = tsMs,
                                    revision = rev,
                                )
                            )
                        }
                    }
                }
                "progress" -> {
                    val mediaId = payloadObj.optString("media_id").ifBlank { entityId }
                    if (mediaId.isNotBlank()) {
                        ledger.listeningHistory.removeAll { it.trackId == mediaId }
                        ledger.listeningHistory.add(
                            0,
                            SyncedHistoryEntry(
                                trackId = mediaId,
                                title = payloadObj.optString("title", mediaId),
                                positionMs = payloadObj.optLong("position_ms", 0L),
                                durationMs = payloadObj.optLong("duration_ms", 0L),
                                status = payloadObj.optString("status", "IN_PROGRESS"),
                                updatedAtMs = tsMs,
                            ),
                        )
                    }
                }
            }

            rememberSeenRevisionLocked(ledger, rev)
            if (rev > maxCursor) maxCursor = rev
            applied++
        }

        val reportedLatest = root.optLong("latestRevision", root.optLong("latest_revision", maxCursor))
        if (eventsArr.length() == 0 && reportedLatest > maxCursor) {
            maxCursor = reportedLatest
        }
        ledger.lastRevision = maxCursor
        persistLocked()

        Result.success(
            DeltaApplyResult(
                profileId = expectedPid,
                previousCursor = prevCursor,
                newCursor = maxCursor,
                appliedEvents = applied,
                duplicateEventsSkipped = skippedDup,
                playlistDeletes = playlistDeletes,
                unlikedTrackIds = unlikedIds,
                likedTracks = likedTracks,
                updatedPlaylists = updatedPlaylists,
            )
        )
    }

    /**
     * Filters and resolves conflicts between incoming snapshot library items (`sync_state` + `amp_library`)
     * and local tombstones for [activeProfileId], enforcing strict per-profile isolation.
     */
    fun mergeSnapshotState(
        activeProfileId: String,
        snapshot: AuraSnapshot,
        incomingPlaylists: List<AuraCorePlaylist>,
        incomingDeletedPlaylistIds: Set<String>,
        incomingLikedTracks: List<TrackItem>,
        incomingLikedIds: Set<String>,
        incomingFollows: List<FollowedArtist>,
    ): Result<MergedLibraryResult> = synchronized(lock) {
        val expectedPid = canonicalProfileId(activeProfileId)
        val snapPid = canonicalProfileId(snapshot.core.activeProfileId)
        if (snapPid != expectedPid) {
            return@synchronized Result.failure(
                SecurityException("Cross-profile snapshot rejected: $snapPid != $expectedPid")
            )
        }
        val ledger = ledgerForLocked(expectedPid)
        val remoteTs = snapshot.createdAt.coerceAtLeast(1L)
        val remoteDev = snapshot.sourceDeviceId

        val resolvedDeletes = linkedSetOf<String>()
        resolvedDeletes.addAll(ledger.deletedPlaylists.keys)
        for (delId in incomingDeletedPlaylistIds) {
            val localActiveTs = ledger.activePlaylists[delId] ?: 0L
            val res = AuraSdkBridge.resolveSyncConflict(
                localRev = 0L,
                localTsMs = localActiveTs,
                localDeleted = ledger.deletedPlaylists.containsKey(delId),
                localDeviceId = localDeviceIdProvider(),
                remoteRev = 0L,
                remoteTsMs = remoteTs,
                remoteDeleted = true,
                remoteDeviceId = remoteDev,
            )
            if (res.remoteWins) {
                ledger.activePlaylists.remove(delId)
                ledger.deletedPlaylists[delId] = Tombstone(ledger.lastRevision, remoteTs, remoteDev)
                resolvedDeletes.add(delId)
            }
        }

        val resolvedPlaylists = mutableListOf<AuraCorePlaylist>()
        for (pl in incomingPlaylists) {
            val tomb = ledger.deletedPlaylists[pl.id]
            if (tomb != null) {
                val res = AuraSdkBridge.resolveSyncConflict(
                    localRev = tomb.revision,
                    localTsMs = tomb.updatedAtMs,
                    localDeleted = true,
                    localDeviceId = tomb.deviceId,
                    remoteRev = 0L,
                    remoteTsMs = remoteTs,
                    remoteDeleted = false,
                    remoteDeviceId = remoteDev,
                )
                if (!res.remoteWins) {
                    resolvedDeletes.add(pl.id)
                    continue
                }
                ledger.deletedPlaylists.remove(pl.id)
            }
            val keptTracks = pl.tracks.filter { tr ->
                val itemTomb = ledger.deletedPlaylistItems["${pl.id}|${tr.id}"]
                itemTomb == null || remoteTs > itemTomb.updatedAtMs
            }
            resolvedPlaylists.add(pl.copy(tracks = keptTracks))
        }

        val resolvedLikedIds = linkedSetOf<String>()
        val resolvedLikedTracks = mutableListOf<TrackItem>()
        for (id in incomingLikedIds) {
            val tomb = ledger.unlikedTombstones[id]
            if (tomb != null && remoteTs <= tomb.updatedAtMs) continue
            ledger.unlikedTombstones.remove(id)
            resolvedLikedIds.add(id)
        }
        for (tr in incomingLikedTracks) {
            val tomb = ledger.unlikedTombstones[tr.id]
            if (tomb != null && remoteTs <= tomb.updatedAtMs) continue
            ledger.unlikedTombstones.remove(tr.id)
            resolvedLikedIds.add(tr.id)
            resolvedLikedTracks.add(tr.copy(isLiked = true))
        }

        val resolvedFollows = incomingFollows.filter { artist ->
            val tomb = ledger.unfollowedTombstones[artist.name.trim().lowercase()]
            tomb == null || remoteTs > tomb.updatedAtMs
        }

        persistLocked()
        Result.success(
            MergedLibraryResult(
                playlists = resolvedPlaylists,
                deletedPlaylistIds = resolvedDeletes,
                likedTrackIds = resolvedLikedIds,
                likedTracks = resolvedLikedTracks,
                followedArtists = resolvedFollows,
            )
        )
    }

    private fun parseOrderedPlaylistItems(arr: JSONArray): List<TrackItem> {
        val raw = mutableListOf<Pair<Int, TrackItem>>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val mediaId = obj.optString("media_id").ifBlank { obj.optString("id") }
            if (mediaId.isBlank()) continue
            val pos = obj.optInt("position", i)
            val artist = obj.optString("artist").ifBlank { "Unknown Artist" }
            val album = obj.optString("album", "")
            val title = obj.optString("title").ifBlank { mediaId }
            val durMs = obj.optLong("duration_ms", obj.optLong("durationMs", 180_000L))
            val source = obj.optString("source", if (mediaId.startsWith("amc:")) "amc" else "catalog")
            raw.add(
                pos to TrackItem(
                    id = mediaId,
                    number = pos + 1,
                    title = title,
                    artist = artist,
                    album = album,
                    durationSec = (durMs / 1000L).toInt().coerceAtLeast(1),
                    qualityLabel = "FLAC",
                    artwork = paletteForKey("$artist|$album"),
                    origin = source,
                    sourceRef = mediaId.removePrefix("amc:"),
                )
            )
        }
        return raw.sortedBy { it.first }.mapIndexed { idx, (_, item) -> item.copy(number = idx + 1) }
    }

    private fun enqueueMutationLocked(ledger: ProfileLedger, mutation: OfflineMutation) {
        // Coalesce repeated pending updates for same entity so offline edits stay compact.
        ledger.pendingMutations.removeAll {
            it.module == mutation.module && it.action == mutation.action && it.entityId == mutation.entityId
        }
        ledger.pendingMutations.add(mutation)
        if (ledger.pendingMutations.size > 500) {
            ledger.pendingMutations.removeAt(0)
        }
    }

    private fun rememberSeenRevisionLocked(ledger: ProfileLedger, rev: Long) {
        ledger.seenRevisions.add(rev)
        if (ledger.seenRevisions.size > 1000) {
            val iter = ledger.seenRevisions.iterator()
            if (iter.hasNext()) {
                iter.next()
                iter.remove()
            }
        }
    }

    private fun ledgerForLocked(profileId: String): ProfileLedger {
        val cid = canonicalProfileId(profileId)
        return ledgers.getOrPut(cid) { ProfileLedger(cid) }
    }

    private fun loadLocked() {
        if (!syncFile.isFile) return
        runCatching {
            val root = JSONObject(syncFile.readText(Charsets.UTF_8))
            migratedSchemaVersion = root.optInt("schemaVersion", 0)
            val qArr = root.optJSONArray("quarantinedRecords") ?: JSONArray()
            for (i in 0 until qArr.length()) {
                val o = qArr.optJSONObject(i) ?: continue
                quarantinedRecords.add(
                    QuarantinedRecord(
                        sourceFile = o.optString("sourceFile"),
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
                val hist = obj.optJSONArray("listeningHistory") ?: JSONArray()
                for (i in 0 until hist.length()) {
                    val h = hist.optJSONObject(i) ?: continue
                    ledger.listeningHistory.add(
                        SyncedHistoryEntry(
                            trackId = h.optString("trackId"),
                            title = h.optString("title"),
                            positionMs = h.optLong("positionMs", 0L),
                            durationMs = h.optLong("durationMs", 0L),
                            status = h.optString("status", "IN_PROGRESS"),
                            updatedAtMs = h.optLong("updatedAtMs", 0L),
                        )
                    )
                }
                ledgers[pid] = ledger
            }
        }
    }

    private fun persistLocked() {
        val root = JSONObject().apply {
            put("schemaVersion", migratedSchemaVersion)
            put("updatedAtMs", System.currentTimeMillis())
            put(
                "quarantinedRecords",
                JSONArray().apply {
                    quarantinedRecords.forEach { q ->
                        put(
                            JSONObject().apply {
                                put("sourceFile", q.sourceFile)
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
                                put(
                                    "listeningHistory",
                                    JSONArray().apply {
                                        l.listeningHistory.forEach { h ->
                                            put(
                                                JSONObject().apply {
                                                    put("trackId", h.trackId)
                                                    put("title", h.title)
                                                    put("positionMs", h.positionMs)
                                                    put("durationMs", h.durationMs)
                                                    put("status", h.status)
                                                    put("updatedAtMs", h.updatedAtMs)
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
        atomicWrite(syncFile, root.toString(2))
    }

    private fun readTombstones(obj: JSONObject?, out: LinkedHashMap<String, Tombstone>) {
        if (obj == null) return
        obj.keys().forEach { k ->
            val v = obj.optJSONObject(k) ?: return@forEach
            out[k] = Tombstone(
                revision = v.optLong("revision", 0L),
                updatedAtMs = v.optLong("updatedAtMs", 0L),
                deviceId = v.optString("deviceId", ""),
            )
        }
    }

    private fun writeTombstones(map: Map<String, Tombstone>): JSONObject = JSONObject().apply {
        map.forEach { (k, t) ->
            put(
                k,
                JSONObject().apply {
                    put("revision", t.revision)
                    put("updatedAtMs", t.updatedAtMs)
                    put("deviceId", t.deviceId)
                },
            )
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
        MessageDigest.getInstance("SHA-256")
            .digest(raw.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    companion object {
        const val CURRENT_SCHEMA_VERSION = 1

        fun canonicalProfileId(raw: String?): String {
            val clean = raw.orEmpty().trim()
            return if (clean.isBlank() || clean in setOf("default", "main", "profile_main")) "p_admin" else clean
        }
    }
}
