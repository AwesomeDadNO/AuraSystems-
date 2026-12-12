package com.aura.amp.repository

import android.content.Context
import com.aura.amp.data.FollowManager
import com.aura.amp.data.FollowedArtist
import com.aura.amp.data.ListeningStatsManager
import com.aura.amp.data.PlaylistManager
import com.aura.amp.data.UserPreferences
import com.aura.amp.i18n.tr
import com.aura.amp.ui.model.Playlist
import com.aura.amp.ui.model.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import no.aura.connect.model.AuraJson
import no.aura.connect.model.AuraProfile
import no.aura.connect.model.AuraSnapshot
import no.aura.connect.model.CoreBundle
import no.aura.connect.model.ProfileCredentials
import no.aura.connect.modules.bundles.AuraAmpBundle
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.atomic.AtomicBoolean

data class AuraCoreProfile(
    val profileId: String,
    val name: String,
    val avatar: String = "",
    val isKids: Boolean = false,
    val ageGroup: String = "",
    val updatedAt: Long = 0L,
    val granted: Boolean = true
)

data class AuraSyncStatus(
    val active: Boolean = false,
    val serverUrl: String = "",
    val lastSyncedAt: Long = 0L,
    val likesCount: Int = 0,
    val playlistsCount: Int = 0,
    val followedCount: Int = 0,
    val libraryTracksCount: Int = 0,
    val activeProfileId: String = "p_admin",
    val activeProfileName: String = "",
    val canManageProfiles: Boolean = false,
    val profileMatchNote: String = "",
    val message: String = ""
)

data class AuraCoreInfo(
    val serverId: String,
    val serverName: String,
    val version: String,
    val type: String
)

/**
 * Unified AuraConnect Snapshot Sync client for AuraAmp Android.
 *
 * - Syncs profiles, credentials (Deezer ARL), liked tracks, followed artists, and playlists
 *   atomically via `GET / POST /api/auraconnect/snapshot` (`AuraSnapshot` + `AuraAmpBundle`).
 * - Subscribes to AuraCore's single SSE event stream (`GET /api/auraconnect/stream`).
 * - Matches the phone's existing local user to the same-named profile on AuraCore WITHOUT
 *   overwriting the phone's local user name/avatar.
 */
object AuraSyncManager {
    private const val MODULE_KEY_AMP_LIBRARY = "amp_library"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _syncStatus = MutableStateFlow(AuraSyncStatus())
    val syncStatus: StateFlow<AuraSyncStatus> = _syncStatus.asStateFlow()

    private val _profiles = MutableStateFlow<List<AuraCoreProfile>>(emptyList())
    val profiles: StateFlow<List<AuraCoreProfile>> = _profiles.asStateFlow()

    private val _activeProfile = MutableStateFlow<AuraCoreProfile?>(null)
    val activeProfile: StateFlow<AuraCoreProfile?> = _activeProfile.asStateFlow()

    private val syncing = AtomicBoolean(false)
    @Volatile private var lastPullAttemptAt = 0L
    @Volatile private var realtimeJob: Job? = null
    @Volatile private var debouncedPullJob: Job? = null
    @Volatile private var debouncedPushJob: Job? = null
    @Volatile private var lastVersionCheckAt = 0L
    @Volatile private var lastSnapshot: AuraSnapshot? = null

    fun canonicalProfileId(raw: String): String {
        val trimmed = raw.trim()
        return if (trimmed.isBlank() || trimmed == "default" || trimmed == "main") "p_admin" else trimmed
    }

    fun onDisconnected() {
        stopRealtimeSync()
        lastSnapshot = null
        _profiles.value = emptyList()
        _activeProfile.value = null
        _syncStatus.value = AuraSyncStatus()
    }

    suspend fun fetchCoreInfo(baseUrl: String): Result<AuraCoreInfo> = withContext(Dispatchers.IO) {
        try {
            val cleanUrl = baseUrl.trim().trimEnd('/')
            val conn = (AuraCoreTls.openProtected(URL("$cleanUrl/api/v1/link/info"))).apply {
                requestMethod = "GET"
                connectTimeout = 4000
                readTimeout = 4000
                setRequestProperty("Accept", "application/json")
            }
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            conn.disconnect()
            if (code in 200..299 && text.isNotBlank()) {
                val json = JSONObject(text)
                Result.success(
                    AuraCoreInfo(
                        serverId = json.optString("server_id"),
                        serverName = json.optString("server_name"),
                        version = json.optString("version", "1.0.7-alpha"),
                        type = json.optString("type", "CORE")
                    )
                )
            } else {
                Result.failure(Exception("HTTP $code: $text"))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private data class DeviceLinkProfileInfo(
        val grantedProfiles: List<String>,
        val canManageProfiles: Boolean
    )

    private suspend fun fetchDeviceInfo(context: Context, baseUrl: String, token: String): DeviceLinkProfileInfo {
        val resp = httpGet(context, baseUrl, "/api/v1/link/me", token) ?: return DeviceLinkProfileInfo(listOf("p_admin"), false)
        if (resp.first !in 200..299 || resp.second.isBlank()) return DeviceLinkProfileInfo(listOf("p_admin"), false)
        return runCatching {
            val root = JSONObject(resp.second)
            val dev = root.optJSONObject("device") ?: root
            val canManage = dev.optBoolean("can_manage_profiles", false)
            val arr = dev.optJSONArray("sync_profiles")
            val granted = if (arr == null) {
                listOf("p_admin")
            } else {
                (0 until arr.length()).mapNotNull { i ->
                    arr.optString(i).takeIf { it.isNotBlank() }?.let(::canonicalProfileId)
                }.distinct().ifEmpty { emptyList() }
            }
            DeviceLinkProfileInfo(granted, canManage)
        }.getOrDefault(DeviceLinkProfileInfo(listOf("p_admin"), false))
    }

    private suspend fun fetchRemoteProfiles(context: Context, baseUrl: String, token: String, grantedIds: Set<String>): List<AuraCoreProfile> {
        val resp = httpGet(context, baseUrl, "/api/v1/profiles", token) ?: return emptyList()
        if (resp.first !in 200..299 || resp.second.isBlank()) return emptyList()
        return runCatching {
            val raw = resp.second.trim()
            val arr = if (raw.startsWith("[")) JSONArray(raw) else JSONObject(raw).optJSONArray("profiles") ?: JSONArray()
            val out = mutableListOf<AuraCoreProfile>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val pid = canonicalProfileId(obj.optString("profile_id").ifBlank { obj.optString("id") })
                if (pid.isBlank()) continue
                val name = obj.optString("name").trim()
                val avatar = obj.optString("avatar").trim()
                val isKids = obj.optBoolean("is_kids", obj.optBoolean("child", false))
                val ageGroup = obj.optString("age_group", "")
                val updatedAt = obj.optLong("updated_at", 0L)
                out.add(
                    AuraCoreProfile(
                        profileId = pid,
                        name = name.ifBlank { if (pid == "p_admin") "Hovedprofil" else pid },
                        avatar = avatar,
                        isKids = isKids,
                        ageGroup = ageGroup,
                        updatedAt = updatedAt,
                        granted = grantedIds.isEmpty() || pid in grantedIds
                    )
                )
            }
            out
        }.getOrDefault(emptyList())
    }

    private fun isGenericProfileName(name: String): Boolean {
        val n = name.trim().lowercase()
        return n.isBlank() || n in setOf("p_admin", "main", "default", "hovedprofil", "admin")
    }

    suspend fun resolveAndBindProfile(context: Context): AuraCoreProfile? = withContext(Dispatchers.IO) {
        val baseUrl = UserPreferences.getAuraCoreServerUrl(context).trim().trimEnd('/')
        val token = UserPreferences.getAuraCoreAccessToken(context)
        if (baseUrl.isBlank() || token.isBlank()) return@withContext null

        val deviceInfo = fetchDeviceInfo(context, baseUrl, token)
        val grantedSet = deviceInfo.grantedProfiles.map(::canonicalProfileId).toSet()
        val remoteList = fetchRemoteProfiles(context, baseUrl, token, grantedSet).toMutableList()

        for (gid in deviceInfo.grantedProfiles) {
            val cid = canonicalProfileId(gid)
            if (remoteList.none { it.profileId == cid }) {
                remoteList.add(
                    AuraCoreProfile(
                        profileId = cid,
                        name = if (cid == "p_admin") "Hovedprofil" else cid,
                        granted = true
                    )
                )
            }
        }
        val grantedProfiles = remoteList.filter { it.granted }

        val localName = UserPreferences.getUserName(context).trim()
        val localAvatar = UserPreferences.getUserAvatar(context)
        val savedId = UserPreferences.getAuraCoreProfileId(context)
        val isManual = UserPreferences.isAuraCoreProfileManual(context)

        var matchNote = ""
        var keepManual = isManual
        var chosen: AuraCoreProfile? = null

        if (isManual) {
            chosen = grantedProfiles.firstOrNull { it.profileId == savedId }
            if (chosen == null) keepManual = false
        }

        if (chosen == null && localName.isNotBlank()) {
            val exactGranted = grantedProfiles.firstOrNull { it.name.trim().equals(localName, ignoreCase = true) }
            if (exactGranted != null) {
                chosen = exactGranted
                keepManual = false
            } else {
                val exactUngranted = remoteList.firstOrNull { !it.granted && it.name.trim().equals(localName, ignoreCase = true) }
                if (exactUngranted != null) {
                    matchNote = "Fant «${exactUngranted.name}» på AuraCore, men denne telefonen mangler tilgang til den under Enheter → Profiltilgang."
                }
            }
        }

        if (chosen == null) {
            chosen = grantedProfiles.firstOrNull { it.profileId == savedId }
                ?: grantedProfiles.firstOrNull()
                ?: AuraCoreProfile(
                    profileId = deviceInfo.grantedProfiles.firstOrNull() ?: "p_admin",
                    name = localName.ifBlank { "Hovedprofil" },
                    avatar = localAvatar,
                    granted = true
                )
        }

        if (localName.isNotBlank() && deviceInfo.canManageProfiles && isGenericProfileName(chosen.name)) {
            if (putRemoteProfile(context, baseUrl, token, chosen.profileId, localName, localAvatar, chosen.isKids)) {
                chosen = chosen.copy(name = localName, avatar = localAvatar.ifBlank { chosen.avatar })
                val idx = remoteList.indexOfFirst { it.profileId == chosen.profileId }
                if (idx >= 0) remoteList[idx] = chosen
            }
        }

        UserPreferences.setAuraCoreProfileBinding(context, chosen.profileId, chosen.name, manual = keepManual)
        _profiles.value = remoteList
        _activeProfile.value = chosen
        _syncStatus.value = _syncStatus.value.copy(
            activeProfileId = chosen.profileId,
            activeProfileName = chosen.name,
            canManageProfiles = deviceInfo.canManageProfiles,
            profileMatchNote = matchNote
        )
        chosen
    }

    suspend fun selectAuraCoreProfile(context: Context, profileId: String): Result<Boolean> = withContext(Dispatchers.IO) {
        val cid = canonicalProfileId(profileId)
        val target = _profiles.value.firstOrNull { it.profileId == cid }
            ?: AuraCoreProfile(profileId = cid, name = cid, granted = true)
        if (!target.granted) {
            return@withContext Result.failure(Exception("Denne enheten har ikke tilgang til profilen «${target.name}» i AuraCore."))
        }
        UserPreferences.setAuraCoreProfileBinding(context, target.profileId, target.name, manual = true)
        _activeProfile.value = target
        _syncStatus.value = _syncStatus.value.copy(
            activeProfileId = target.profileId,
            activeProfileName = target.name,
            profileMatchNote = ""
        )
        val res = pullAndMerge(context, force = true)
        startRealtimeSync(context)
        res
    }

    fun onLocalProfileUpdated(context: Context, newName: String, newAvatar: String) {
        if (!UserPreferences.isAuraCoreConnected(context)) return
        val appContext = context.applicationContext
        scope.launch {
            val currentId = UserPreferences.getAuraCoreProfileId(appContext)
            UserPreferences.setAuraCoreProfileBinding(appContext, currentId, UserPreferences.getAuraCoreProfileName(appContext), manual = false)
            val bound = resolveAndBindProfile(appContext)
            val baseUrl = UserPreferences.getAuraCoreServerUrl(appContext).trim().trimEnd('/')
            val token = UserPreferences.getAuraCoreAccessToken(appContext)
            if (bound != null && _syncStatus.value.canManageProfiles && newName.isNotBlank()) {
                val sameNameOrGeneric = bound.name.equals(newName.trim(), ignoreCase = true) || isGenericProfileName(bound.name)
                if (sameNameOrGeneric) {
                    putRemoteProfile(context, baseUrl, token, bound.profileId, newName.trim(), newAvatar, bound.isKids)
                }
            }
            pullAndMerge(appContext, force = true)
            startRealtimeSync(appContext)
        }
    }

    fun syncIfStale(context: Context, minIntervalMs: Long = 25_000L) {
        if (!UserPreferences.isAuraCoreConnected(context)) return
        val now = System.currentTimeMillis()
        if (now - lastPullAttemptAt < minIntervalMs) return
        val appContext = context.applicationContext
        scope.launch {
            pullAndMerge(appContext)
            startRealtimeSync(appContext)
        }
    }

    /**
     * Pulls the unified AuraConnect snapshot (`GET /api/auraconnect/snapshot`), syncs profile
     * credentials (Deezer ARL), merges liked tracks / playlists / followed artists, and pushes
     * back any local changes via `POST /api/auraconnect/snapshot` (Smart Merge on AuraCore).
     */
    suspend fun pullAndMerge(context: Context, force: Boolean = false): Result<Boolean> = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val baseUrl = UserPreferences.getAuraCoreServerUrl(appContext)
        val token = UserPreferences.getAuraCoreAccessToken(appContext)
        if (baseUrl.isBlank() || token.isBlank()) {
            return@withContext Result.failure(Exception("Not connected to AuraCore."))
        }

        if (!syncing.compareAndSet(false, true)) {
            return@withContext Result.success(true)
        }
        lastPullAttemptAt = System.currentTimeMillis()

        try {
            com.aura.amp.data.AuraSyncStore.migrateIfNeeded(appContext)
            if (!UserPreferences.isAuraCoreConnected(appContext)) {
                return@withContext Result.failure(SecurityException("Pinned HTTPS AuraCore pairing required"))
            }
            val cleanUrl = baseUrl.trim().trimEnd('/')

            if (force || System.currentTimeMillis() - lastVersionCheckAt > 10 * 60_000L) {
                lastVersionCheckAt = System.currentTimeMillis()
                fetchCoreInfo(cleanUrl).getOrNull()?.let { info ->
                    if (info.version.isNotBlank()) UserPreferences.setAuraCoreVersion(appContext, info.version)
                }
            }

            val boundProfile = resolveAndBindProfile(appContext)
            val profileId = boundProfile?.profileId ?: UserPreferences.getAuraCoreProfileId(appContext)

            // 1. Flush any offline queued mutations before pulling incremental deltas
            flushPendingMutations(appContext, cleanUrl, token, profileId)

            // 2. Pull incremental deltas via GET /api/v1/sync?profile_id=...&since_revision=<cursor>
            val cursor = com.aura.amp.data.AuraSyncStore.lastRevision(appContext, profileId)
            val deltaReq = no.aura.sdk.AuraSdkBridge.buildSyncDeltaRequest(
                baseUrl = cleanUrl,
                token = token,
                profileId = profileId,
                sinceRevision = if (cursor > 0L) cursor else null,
                limit = 250,
            ).getOrNull()
            val deltaResp = if (deltaReq != null) {
                val uri = java.net.URI(deltaReq.url)
                val pathAndQuery = uri.rawPath + (uri.rawQuery?.let { "?$it" } ?: "")
                httpGet(appContext, cleanUrl, pathAndQuery, token, profileId)
            } else null

            val deltaApplied = if (deltaResp != null && deltaResp.first in 200..299 && deltaResp.second.isNotBlank()) {
                com.aura.amp.data.AuraSyncStore.applyDeltaResponse(appContext, profileId, deltaResp.second).getOrNull()
            } else {
                if (deltaResp?.first == 401 || deltaResp?.first == 403) {
                    UserPreferences.markAuraCoreRevoked(appContext)
                    return@withContext Result.failure(SecurityException("Unauthorized (HTTP ${deltaResp.first})"))
                }
                null
            }

            val snapResp = httpGet(context, cleanUrl, "/api/auraconnect/snapshot", token, profileId)
            if (snapResp == null || snapResp.first !in 200..299 || snapResp.second.isBlank()) {
                val code = snapResp?.first ?: 0
                if (code == 401 || code == 403) {
                    UserPreferences.markAuraCoreRevoked(appContext)
                }
                val msg = if (code == 403) "Ingen profiltilgang på AuraCore (HTTP 403)" else "AuraConnect sync feilet (HTTP $code)"
                _syncStatus.value = _syncStatus.value.copy(message = msg)
                return@withContext Result.failure(Exception(msg))
            }

            val now = System.currentTimeMillis()
            val remoteSnapshot = runCatching { AuraJson.decodeFromString<AuraSnapshot>(snapResp.second) }.getOrNull()
                ?: AuraSnapshot(
                    snapshotId = "empty-$now",
                    createdAt = now,
                    sourceApp = "AuraAmp",
                    sourceDeviceId = "auraamp-android",
                    core = CoreBundle(activeProfileId = profileId, profiles = emptyList()),
                )
            if (canonicalProfileId(remoteSnapshot.core.activeProfileId) != profileId) {
                return@withContext Result.failure(SecurityException("Cross-profile snapshot rejected"))
            }
            lastSnapshot = remoteSnapshot

            // Sync Deezer ARL atomically from active profile in AuraSnapshot
            val remoteProfile = remoteSnapshot.core.profiles.firstOrNull { canonicalProfileId(it.id) == profileId }
            val remoteArl = remoteProfile?.credentials?.deezerArl?.trim().orEmpty()
            val localArl = UserPreferences.getDeezerArlToken(appContext).trim()
            if (remoteArl.isNotBlank() && remoteArl != localArl && localArl.isBlank()) {
                UserPreferences.setDeezerArlToken(appContext, remoteArl)
            }

            // Enrich synced `amc:` tracks with live signed stream/cover URLs
            val libraryTracks = runCatching { AmcManager.fetchMusic(appContext) }.getOrDefault(emptyList())
            runCatching { AmcManager.fetchLibrarySummary(appContext) }
            val libraryById = libraryTracks.associateBy { it.id }
            val libraryByRawId = libraryTracks.associateBy { it.id.removePrefix("amc:") }
            val mediaBase = AuraCoreTls.mediaBase(appContext, cleanUrl)

            fun buildSyncedTrack(
                rawId: String,
                title: String,
                artist: String,
                album: String,
                rawCover: String,
                durationMs: Long,
                liked: Boolean
            ): Track {
                val origin = inferOrigin(rawId)
                val libMatch = libraryById[rawId] ?: libraryByRawId[rawId.removePrefix("amc:")]
                val cover = libMatch?.coverUrl?.takeIf { it.isNotBlank() } ?: resolveUrl(mediaBase, rawCover)
                val stream = libMatch?.streamUrl.orEmpty()
                val durationSec = if (libMatch != null && libMatch.durationSeconds > 0) {
                    libMatch.durationSeconds
                } else {
                    (durationMs / 1000L).toInt().coerceAtLeast(0)
                }
                return Track(
                    id = libMatch?.id ?: rawId,
                    title = libMatch?.title?.ifBlank { title } ?: title.ifBlank { "Unknown Title" },
                    artist = libMatch?.artist?.ifBlank { artist } ?: artist.ifBlank { "Unknown Artist" },
                    album = libMatch?.album?.ifBlank { album } ?: album,
                    coverUrl = cover,
                    streamUrl = stream,
                    origin = if (libMatch != null) "amc" else origin,
                    durationSeconds = durationSec,
                    isLiked = liked
                )
            }

            // Parse authoritative `sync_state` AND `amp_library` pocket from AuraSnapshot.modules
            val remoteLikes = mutableListOf<Track>()
            val remotePlaylists = mutableListOf<Playlist>()
            val remoteTracksMap = mutableMapOf<String, List<Track>>()
            val remoteFollows = mutableListOf<FollowedArtist>()
            val remoteDeletedPlaylistIds = linkedSetOf<String>()

            val rawSnapRoot = runCatching { JSONObject(snapResp.second) }.getOrNull()
            val syncStateJson = rawSnapRoot?.optJSONObject("modules")?.optJSONObject("sync_state")
            if (syncStateJson != null) {
                val favs = syncStateJson.optJSONArray("favorites") ?: JSONArray()
                for (i in 0 until favs.length()) {
                    val f = favs.optJSONObject(i) ?: continue
                    if (!f.optBoolean("liked", true)) continue
                    val eid = f.optString("entity_id").ifBlank { f.optString("entityId") }
                    if (eid.isBlank()) continue
                    val fullId = if (eid.startsWith("amc:") || eid.startsWith("deezer:") || eid.startsWith("local:")) eid else "amc:$eid"
                    if (remoteLikes.none { it.id == fullId }) {
                        remoteLikes.add(
                            buildSyncedTrack(
                                rawId = fullId,
                                title = f.optString("title"),
                                artist = f.optString("artist"),
                                album = "",
                                rawCover = "",
                                durationMs = 0L,
                                liked = true,
                            )
                        )
                    }
                }
                val pls = syncStateJson.optJSONArray("playlists") ?: JSONArray()
                for (i in 0 until pls.length()) {
                    val pl = pls.optJSONObject(i) ?: continue
                    val plId = pl.optString("id").takeIf { it.isNotBlank() } ?: continue
                    if (pl.optBoolean("deleted", false)) {
                        remoteDeletedPlaylistIds.add(plId)
                        continue
                    }
                    val itemsArr = pl.optJSONArray("items") ?: JSONArray()
                    val ordered = (0 until itemsArr.length()).mapNotNull { idx ->
                        val it = itemsArr.optJSONObject(idx) ?: return@mapNotNull null
                        val mid = it.optString("media_id").ifBlank { it.optString("id") }
                        if (mid.isBlank()) return@mapNotNull null
                        val fullId = if (mid.startsWith("amc:") || mid.startsWith("deezer:") || mid.startsWith("local:")) mid else "amc:$mid"
                        it.optInt("position", idx) to buildSyncedTrack(
                            rawId = fullId,
                            title = it.optString("title"),
                            artist = it.optString("artist"),
                            album = it.optString("album"),
                            rawCover = "",
                            durationMs = it.optLong("duration_ms", 0L),
                            liked = false,
                        )
                    }.sortedBy { it.first }.map { it.second }
                    val name = pl.optString("title").ifBlank { "Spilleliste" }
                    val desc = pl.optString("description", "")
                    remotePlaylists.add(
                        Playlist(
                            id = plId,
                            name = name,
                            subtitle = if (desc.isNotBlank()) desc else "${ordered.size} ${if (ordered.size == 1) "Song" else "Songs"}",
                            trackCount = ordered.size,
                            coverUrl = ordered.firstOrNull()?.coverUrl.orEmpty(),
                        )
                    )
                    remoteTracksMap[plId] = ordered
                }
            }
            deltaApplied?.let { delta ->
                remoteDeletedPlaylistIds.addAll(delta.playlistDeletes)
                delta.likedTracks.forEach { tr -> if (remoteLikes.none { it.id == tr.id }) remoteLikes.add(tr) }
                delta.updatedPlaylists.forEach { (pl, trs) ->
                    if (remotePlaylists.none { it.id == pl.id }) {
                        remotePlaylists.add(pl)
                        remoteTracksMap[pl.id] = trs
                    }
                }
            }

        val ampLibraryEl = remoteSnapshot.modules[MODULE_KEY_AMP_LIBRARY] as? JsonObject
        val profilePocket = (ampLibraryEl?.get("byProfile") as? JsonObject)?.get(profileId) as? JsonObject
            ?: ampLibraryEl

        if (profilePocket != null) {
            (profilePocket["likedTracks"] as? JsonArray)?.forEach { el ->
                val item = el as? JsonObject ?: return@forEach
                val id = item["id"]?.jsonPrimitive?.content.orEmpty()
                if (id.isBlank()) return@forEach
                remoteLikes.add(
                    buildSyncedTrack(
                        rawId = id,
                        title = item["title"]?.jsonPrimitive?.content.orEmpty(),
                        artist = item["artist"]?.jsonPrimitive?.content.orEmpty(),
                        album = item["album"]?.jsonPrimitive?.content.orEmpty(),
                        rawCover = item["coverUrl"]?.jsonPrimitive?.content.orEmpty(),
                        durationMs = item["durationMs"]?.jsonPrimitive?.longOrNull ?: 0L,
                        liked = true
                    )
                )
            }

            (profilePocket["playlists"] as? JsonArray)?.forEach { el ->
                val plObj = el as? JsonObject ?: return@forEach
                val plId = plObj["id"]?.jsonPrimitive?.content.orEmpty()
                if (plId.isBlank() || remotePlaylists.any { it.id == plId }) return@forEach
                val name = plObj["name"]?.jsonPrimitive?.content.orEmpty().ifBlank { "Spilleliste" }
                val desc = plObj["subtitle"]?.jsonPrimitive?.content.orEmpty()
                val coverUrl = resolveUrl(mediaBase, plObj["coverUrl"]?.jsonPrimitive?.content.orEmpty())
                val tracks = mutableListOf<Track>()
                (plObj["tracks"] as? JsonArray)?.forEach { tEl ->
                    val tObj = tEl as? JsonObject ?: return@forEach
                    val tid = tObj["id"]?.jsonPrimitive?.content.orEmpty()
                    if (tid.isBlank()) return@forEach
                    tracks.add(
                        buildSyncedTrack(
                            rawId = tid,
                            title = tObj["title"]?.jsonPrimitive?.content.orEmpty(),
                            artist = tObj["artist"]?.jsonPrimitive?.content.orEmpty(),
                            album = tObj["album"]?.jsonPrimitive?.content.orEmpty(),
                            rawCover = tObj["coverUrl"]?.jsonPrimitive?.content.orEmpty(),
                            durationMs = tObj["durationMs"]?.jsonPrimitive?.longOrNull ?: 0L,
                            liked = false
                        )
                    )
                }
                remotePlaylists.add(
                    Playlist(
                        id = plId,
                        name = name,
                        subtitle = if (desc.isNotBlank()) desc else "${tracks.size} ${if (tracks.size == 1) "Song" else "Songs"}",
                        trackCount = tracks.size,
                        coverUrl = coverUrl.ifBlank { tracks.firstOrNull()?.coverUrl.orEmpty() }
                    )
                )
                remoteTracksMap[plId] = tracks
            }

            (profilePocket["followedArtists"] as? JsonArray)?.forEach { el ->
                val item = el as? JsonObject ?: return@forEach
                val name = item["name"]?.jsonPrimitive?.content.orEmpty()
                if (name.isBlank()) return@forEach
                remoteFollows.add(
                    FollowedArtist(
                        name = name,
                        cover = resolveUrl(mediaBase, item["cover"]?.jsonPrimitive?.content.orEmpty()),
                        id = item["id"]?.jsonPrimitive?.content.orEmpty()
                    )
                )
            }

            (profilePocket["deletedPlaylistIds"] as? JsonArray)?.forEach { el ->
                el.jsonPrimitive.content.trim().takeIf { it.isNotBlank() }?.let(remoteDeletedPlaylistIds::add)
            }
        }

        // Fallback compatibility for peers using `amp_playlists` pocket
        val legacyPlEl = remoteSnapshot.modules["amp_playlists"] as? JsonObject
        (legacyPlEl?.get("playlists") as? JsonArray)?.forEach { el ->
            val plObj = el as? JsonObject ?: return@forEach
            val plId = plObj["id"]?.jsonPrimitive?.content.orEmpty()
            if (plId.isBlank() || remotePlaylists.any { it.id == plId }) return@forEach
            val name = plObj["name"]?.jsonPrimitive?.content.orEmpty().ifBlank { "Playlist" }
            val tracks = mutableListOf<Track>()
            (plObj["tracks"] as? JsonArray)?.forEach { tEl ->
                val tObj = tEl as? JsonObject ?: return@forEach
                val tid = tObj["id"]?.jsonPrimitive?.content.orEmpty()
                if (tid.isBlank()) return@forEach
                tracks.add(
                    buildSyncedTrack(
                        rawId = tid,
                        title = tObj["title"]?.jsonPrimitive?.content.orEmpty(),
                        artist = tObj["artist"]?.jsonPrimitive?.content.orEmpty(),
                        album = tObj["album"]?.jsonPrimitive?.content.orEmpty(),
                        rawCover = tObj["coverUrl"]?.jsonPrimitive?.content.orEmpty(),
                        durationMs = tObj["durationMs"]?.jsonPrimitive?.longOrNull ?: 0L,
                        liked = false
                    )
                )
            }
            remotePlaylists.add(Playlist(id = plId, name = name, subtitle = "${tracks.size} Songs", trackCount = tracks.size, coverUrl = tracks.firstOrNull()?.coverUrl.orEmpty()))
            remoteTracksMap[plId] = tracks
        }

        // Bidirectional merge into local managers (propagating deletes/tombstones before merging)
        val (unsentLikes, unsentPlaylists, unsentFollows) = withContext(Dispatchers.Main) {
            PlaylistManager.removePlaylistsById(appContext, remoteDeletedPlaylistIds + com.aura.amp.data.AuraSyncStore.deletedPlaylistIds(appContext, profileId), profileId)
            val uLikes = PlaylistManager.mergeRemoteLikes(appContext, remoteLikes, profileId)
            val uPlaylists = PlaylistManager.mergeRemotePlaylists(appContext, remotePlaylists, remoteTracksMap, profileId)
            val uFollows = FollowManager.mergeRemote(appContext, remoteFollows, profileId)
            if (libraryTracks.isNotEmpty()) {
                PlaylistManager.enrichWithAuraCoreLibrary(appContext, libraryTracks)
            }
            Triple(uLikes, uPlaylists, uFollows)
        }

        // Merge per-profile listening stats from AuraAmpBundle
        val remoteAmpBundle = remoteSnapshot.decodeModule<AuraAmpBundle>(AuraAmpBundle.MODULE_KEY)
        if (remoteAmpBundle != null) {
            ListeningStatsManager.mergeRemoteStats(
                context = appContext,
                totalMs = remoteAmpBundle.totalPlaybackMs,
                weekStartDay = remoteAmpBundle.weekStartEpochDay,
                weekMs = remoteAmpBundle.weekPlaybackMs,
                tracksPlayed = remoteAmpBundle.tracksPlayed,
            )
        }
        val localStats = ListeningStatsManager.readRawState(appContext)
        val statsNeedPush = remoteAmpBundle == null ||
            localStats.totalPlaybackMs > remoteAmpBundle.totalPlaybackMs ||
            localStats.weekPlaybackMs > remoteAmpBundle.weekPlaybackMs ||
            localStats.tracksPlayed > remoteAmpBundle.tracksPlayed

        val hasLocalChanges = unsentLikes.isNotEmpty() ||
            unsentPlaylists.playlists.isNotEmpty() ||
            unsentPlaylists.items.isNotEmpty() ||
            unsentFollows.isNotEmpty() ||
            statsNeedPush ||
            (localArl.isNotBlank() && localArl != remoteArl)

        if (hasLocalChanges) {
            pushCurrentSnapshot(appContext, cleanUrl, token, profileId)
        }

        val nowSynced = System.currentTimeMillis()
        UserPreferences.setAuraSyncLastAt(appContext, nowSynced)
        val activeName = _activeProfile.value?.name?.ifBlank { UserPreferences.getAuraCoreProfileName(appContext) }
            ?: UserPreferences.getAuraCoreProfileName(appContext).ifBlank { profileId }

        _syncStatus.value = _syncStatus.value.copy(
            active = true,
            serverUrl = cleanUrl,
            lastSyncedAt = nowSynced,
            likesCount = PlaylistManager.likedTracks.value.size,
            playlistsCount = PlaylistManager.userPlaylists.value.size,
            followedCount = FollowManager.followedArtists.value.size,
            libraryTracksCount = libraryTracks.size,
            activeProfileId = profileId,
            activeProfileName = activeName,
            message = tr("Profile synced")
        )

            Result.success(true)
        } catch (e: Exception) {
            _syncStatus.value = _syncStatus.value.copy(
                message = tr("Sync failed: %s", e.message)
            )
            Result.failure(e)
        } finally {
            syncing.set(false)
        }
    }

    /**
     * Subscribes to AuraCore's single AuraConnect SSE stream (`GET /api/auraconnect/stream`).
     */
    fun startRealtimeSync(context: Context) {
        val appContext = context.applicationContext
        if (!UserPreferences.isAuraCoreConnected(appContext)) return
        realtimeJob?.cancel()
        realtimeJob = scope.launch {
            var backoffMs = 4_000L
            while (currentCoroutineContext().isActive && UserPreferences.isAuraCoreConnected(appContext)) {
                val baseUrl = UserPreferences.getAuraCoreServerUrl(appContext).trim().trimEnd('/')
                val token = UserPreferences.getAuraCoreAccessToken(appContext)
                val profileId = UserPreferences.getAuraCoreProfileId(appContext)
                if (baseUrl.isBlank() || token.isBlank()) break

                if (MobileAuraGuard.active(appContext)) {
                    val identity = MobileAuraGuard.read(appContext, baseUrl, "/api/v1/link/me", token)
                    val id = runCatching { JSONObject(identity.orEmpty()).optJSONObject("device")?.optString("id") }.getOrNull()
                    if (!id.isNullOrBlank()) {
                        val path = "/api/auraconnect/stream?deviceId=" + URLEncoder.encode(id, "UTF-8")
                        MobileAuraGuard.events(appContext, baseUrl, token, path, profileId) { scheduleDebouncedPull(appContext) }
                    }
                    delay(backoffMs)
                    continue
                }

                var conn: HttpURLConnection? = null
                try {
                    val deviceId = URLEncoder.encode("auraamp-android", "UTF-8")
                    conn = AuraCoreTls.openProtected(URL("$baseUrl/api/auraconnect/stream?deviceId=$deviceId")).apply {
                        requestMethod = "GET"
                        connectTimeout = 10_000
                        readTimeout = 0
                        setRequestProperty("Authorization", "Bearer $token")
                        setRequestProperty("X-Profile-ID", profileId)
                        setRequestProperty("Accept", "text/event-stream")
                    }
                    if (conn.responseCode in 200..299) {
                        backoffMs = 4_000L
                        val reader = BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8))
                        val blockBuf = StringBuilder()
                        while (currentCoroutineContext().isActive) {
                            val line = reader.readLine() ?: break
                            if (line.isBlank()) {
                                val block = blockBuf.toString()
                                blockBuf.setLength(0)
                                if (no.aura.sdk.AuraSdkBridge.parseSseFrame(block) != null) {
                                    scheduleDebouncedPull(appContext)
                                }
                            } else {
                                blockBuf.appendLine(line)
                                if (line.startsWith("data:")) {
                                    scheduleDebouncedPull(appContext)
                                }
                            }
                        }
                    } else if (conn.responseCode == 401 || conn.responseCode == 403) {
                        resolveAndBindProfile(appContext)
                    }
                } catch (_: Exception) {
                } finally {
                    runCatching { conn?.disconnect() }
                }

                delay(backoffMs)
                backoffMs = (backoffMs * 2).coerceAtMost(30_000L)
            }
        }
    }

    fun stopRealtimeSync() {
        realtimeJob?.cancel()
        realtimeJob = null
        debouncedPullJob?.cancel()
        debouncedPullJob = null
        debouncedPushJob?.cancel()
        debouncedPushJob = null
    }

    private fun scheduleDebouncedPull(context: Context) {
        debouncedPullJob?.cancel()
        debouncedPullJob = scope.launch {
            delay(800L)
            pullAndMerge(context)
        }
    }

    private fun scheduleDebouncedPush(context: Context) {
        val appContext = context.applicationContext
        val baseUrl = UserPreferences.getAuraCoreServerUrl(appContext).trim().trimEnd('/')
        val token = UserPreferences.getAuraCoreAccessToken(appContext)
        if (baseUrl.isBlank() || token.isBlank()) return
        val profileId = UserPreferences.getAuraCoreProfileId(appContext)
        debouncedPushJob?.cancel()
        debouncedPushJob = scope.launch {
            delay(400L)
            if (pushCurrentSnapshot(appContext, baseUrl, token, profileId)) {
                _syncStatus.value = _syncStatus.value.copy(
                    lastSyncedAt = System.currentTimeMillis(),
                    likesCount = PlaylistManager.likedTracks.value.size,
                    playlistsCount = PlaylistManager.userPlaylists.value.size,
                    followedCount = FollowManager.followedArtists.value.size,
                )
            }
        }
    }

    private suspend fun pushCurrentSnapshot(
        context: Context,
        cleanUrl: String,
        token: String,
        profileId: String,
    ): Boolean {
        val now = System.currentTimeMillis()
        val baseSnap = lastSnapshot ?: AuraSnapshot(
            snapshotId = "amp-$now",
            createdAt = now,
            sourceApp = "AuraAmp",
            sourceDeviceId = "auraamp-android",
            core = CoreBundle(activeProfileId = profileId, profiles = emptyList()),
        )
        val localArl = UserPreferences.getDeezerArlToken(context).trim().takeIf { it.isNotBlank() }
        val activeName = _activeProfile.value?.name?.ifBlank { UserPreferences.getAuraCoreProfileName(context) }
            ?: UserPreferences.getUserName(context).ifBlank { "Hovedprofil" }
        val localAvatar = UserPreferences.getUserAvatar(context)

        val updatedProfiles = baseSnap.core.profiles.toMutableList()
        val existingIdx = updatedProfiles.indexOfFirst { canonicalProfileId(it.id) == profileId }
        val mergedProfile = if (existingIdx >= 0) {
            val prev = updatedProfiles[existingIdx]
            prev.copy(
                name = activeName.ifBlank { prev.name },
                credentials = if (localArl != null) {
                    prev.credentials.copy(deezerArl = localArl, updatedAt = now)
                } else {
                    prev.credentials
                },
                updatedAt = now,
            )
        } else {
            AuraProfile(
                id = profileId,
                name = activeName,
                avatarKey = localAvatar.ifBlank { "avatar_1" },
                credentials = ProfileCredentials(deezerArl = localArl, updatedAt = now),
                updatedAt = now,
            )
        }
        if (existingIdx >= 0) updatedProfiles[existingIdx] = mergedProfile else updatedProfiles.add(mergedProfile)

        val likedTracks = PlaylistManager.likedTracks.value
        val playlists = PlaylistManager.userPlaylists.value
        val followed = FollowManager.followedArtists.value
        val localStats = ListeningStatsManager.readRawState(context)

        val ampBundle = AuraAmpBundle(
            likedTrackIds = likedTracks.map { it.id },
            followedArtistIds = followed.map { FollowManager.syncId(it) },
            totalPlaybackMs = localStats.totalPlaybackMs,
            weekPlaybackMs = localStats.weekPlaybackMs,
            weekStartEpochDay = localStats.weekStartEpochDay,
            tracksPlayed = localStats.tracksPlayed,
            updatedAt = now,
        )

        val profilePocketJson = buildJsonObject {
            put("updatedAt", JsonPrimitive(now))
            put("likedTracks", buildJsonArray { likedTracks.forEach { add(trackToJson(it)) } })
            put("playlists", buildJsonArray {
                playlists.forEach { pl ->
                    val plTracks = PlaylistManager.tracksOf(pl.id)
                    add(buildJsonObject {
                        put("id", JsonPrimitive(pl.id))
                        put("name", JsonPrimitive(pl.name))
                        put("subtitle", JsonPrimitive(pl.subtitle))
                        put("coverUrl", JsonPrimitive(pl.coverUrl))
                        put("tracks", buildJsonArray { plTracks.forEach { add(trackToJson(it)) } })
                    })
                }
            })
            put("followedArtists", buildJsonArray {
                followed.forEach { a ->
                    add(buildJsonObject {
                        put("id", JsonPrimitive(a.id))
                        put("name", JsonPrimitive(a.name))
                        put("cover", JsonPrimitive(a.cover))
                    })
                }
            })
        }

        val existingLib = baseSnap.modules[MODULE_KEY_AMP_LIBRARY] as? JsonObject
        val existingByProfile = (existingLib?.get("byProfile") as? JsonObject)?.toMutableMap() ?: linkedMapOf()
        existingByProfile[profileId] = profilePocketJson
        val ampLibraryJson = buildJsonObject {
            put("updatedAt", JsonPrimitive(now))
            put("byProfile", JsonObject(existingByProfile))
        }

        val nextModules = LinkedHashMap(baseSnap.modules)
        nextModules[AuraAmpBundle.MODULE_KEY] = AuraJson.encodeToJsonElement(AuraAmpBundle.serializer(), ampBundle)
        nextModules[MODULE_KEY_AMP_LIBRARY] = ampLibraryJson

        val nextSnap = baseSnap.copy(
            createdAt = now,
            core = baseSnap.core.copy(
                activeProfileId = profileId,
                profiles = updatedProfiles,
            ),
            modules = nextModules,
        )

        val ok = httpSendRaw(context, cleanUrl, "/api/auraconnect/snapshot", "POST", token, profileId, AuraJson.encodeToString(nextSnap))
        if (ok) lastSnapshot = nextSnap
        scope.launch {
            runCatching {
                com.aura.amp.AuraConnectManager.handoffProvider?.publishLocalSnapshot(buildLocalHandoffSnapshot(context))
            }
        }
        return ok
    }

    fun buildLocalHandoffSnapshot(context: Context): AuraSnapshot {
        val appContext = context.applicationContext
        val now = System.currentTimeMillis()
        val profileId = UserPreferences.getAuraCoreProfileId(appContext).ifBlank { "p_admin" }
        val activeName = _activeProfile.value?.name?.ifBlank { UserPreferences.getAuraCoreProfileName(appContext) }
            ?: UserPreferences.getUserName(appContext).ifBlank { "Hovedprofil" }
        val localAvatar = UserPreferences.getUserAvatar(appContext).ifBlank { "avatar_1" }
        val localArl = UserPreferences.getDeezerArlToken(appContext).trim().takeIf { it.isNotBlank() }

        val trusted = com.aura.amp.AuraConnectManager.node?.pairedPeers?.value.orEmpty().map { p ->
            no.aura.connect.model.TrustedPeerDevice(
                deviceId = p.device.id,
                name = p.device.name,
                platform = p.device.platform.name,
                sharedSecretBase64 = p.sharedKeyBase64,
                host = p.lastEndpoint?.host.orEmpty(),
                port = p.lastEndpoint?.port ?: 0,
            )
        }

        val base = lastSnapshot
        val likedTracks = PlaylistManager.likedTracks.value
        val playlists = PlaylistManager.userPlaylists.value
        val followed = FollowManager.followedArtists.value
        val localStats = ListeningStatsManager.readRawState(appContext)
        val deletedIds = com.aura.amp.data.AuraSyncStore.deletedPlaylistIds(appContext, profileId)
        val handoffAmpBundle = AuraAmpBundle(
            likedTrackIds = likedTracks.map { it.id },
            followedArtistIds = followed.map { FollowManager.syncId(it) },
            totalPlaybackMs = localStats.totalPlaybackMs,
            weekPlaybackMs = localStats.weekPlaybackMs,
            weekStartEpochDay = localStats.weekStartEpochDay,
            tracksPlayed = localStats.tracksPlayed,
            updatedAt = now,
        )
        val profilePocketJson = buildJsonObject {
            put("updatedAt", JsonPrimitive(now))
            put("likedTracks", buildJsonArray { likedTracks.forEach { add(trackToJson(it)) } })
            put("playlists", buildJsonArray {
                playlists.forEach { pl ->
                    val plTracks = PlaylistManager.tracksOf(pl.id)
                    add(buildJsonObject {
                        put("id", JsonPrimitive(pl.id))
                        put("name", JsonPrimitive(pl.name))
                        put("subtitle", JsonPrimitive(pl.subtitle))
                        put("coverUrl", JsonPrimitive(pl.coverUrl))
                        put("tracks", buildJsonArray { plTracks.forEach { add(trackToJson(it)) } })
                    })
                }
            })
            put("followedArtists", buildJsonArray {
                followed.forEach { a ->
                    add(buildJsonObject {
                        put("id", JsonPrimitive(a.id))
                        put("name", JsonPrimitive(a.name))
                        put("cover", JsonPrimitive(a.cover))
                    })
                }
            })
            if (deletedIds.isNotEmpty()) {
                put("deletedPlaylistIds", buildJsonArray { deletedIds.forEach { add(JsonPrimitive(it)) } })
            }
        }
        val existingLib = base?.modules?.get(MODULE_KEY_AMP_LIBRARY) as? JsonObject
        val existingByProfile = (existingLib?.get("byProfile") as? JsonObject)?.toMutableMap() ?: linkedMapOf()
        existingByProfile[profileId] = profilePocketJson
        val ampLibraryJson = buildJsonObject {
            put("updatedAt", JsonPrimitive(now))
            put("byProfile", JsonObject(existingByProfile))
        }
        val profile = AuraProfile(
            id = profileId,
            name = activeName,
            avatarKey = localAvatar,
            credentials = ProfileCredentials(deezerArl = localArl, updatedAt = now),
            updatedAt = now,
        )

        return if (base != null) {
            val mergedProfiles = base.core.profiles.filterNot { canonicalProfileId(it.id) == canonicalProfileId(profileId) } + profile
            val nextModules = LinkedHashMap(base.modules)
            nextModules[AuraAmpBundle.MODULE_KEY] = AuraJson.encodeToJsonElement(AuraAmpBundle.serializer(), handoffAmpBundle)
            nextModules[MODULE_KEY_AMP_LIBRARY] = ampLibraryJson
            base.copy(
                createdAt = now,
                sourceApp = "AuraAmp",
                core = base.core.copy(
                    activeProfileId = profileId,
                    profiles = mergedProfiles,
                    trustedPeers = if (trusted.isNotEmpty()) trusted else base.core.trustedPeers,
                ),
                modules = nextModules,
            )
        } else {
            AuraSnapshot(
                snapshotId = "amp-local-$now",
                createdAt = now,
                sourceApp = "AuraAmp",
                sourceDeviceId = "auraamp-android",
                core = CoreBundle(
                    activeProfileId = profileId,
                    profiles = listOf(profile),
                    trustedPeers = trusted,
                ),
                modules = mapOf(
                    AuraAmpBundle.MODULE_KEY to AuraJson.encodeToJsonElement(AuraAmpBundle.serializer(), handoffAmpBundle),
                    MODULE_KEY_AMP_LIBRARY to ampLibraryJson,
                ),
            )
        }
    }

    private fun trackToJson(t: Track): JsonObject = buildJsonObject {
        put("id", JsonPrimitive(t.id))
        put("title", JsonPrimitive(t.title))
        put("artist", JsonPrimitive(t.artist))
        put("album", JsonPrimitive(t.album))
        put("coverUrl", JsonPrimitive(t.coverUrl))
        put("durationMs", JsonPrimitive(t.durationSeconds * 1000L))
        put("origin", JsonPrimitive(t.origin))
    }

    fun syncLike(context: Context, track: Track, isLiked: Boolean) {
        val pid = UserPreferences.getAuraCoreProfileId(context)
        com.aura.amp.data.AuraSyncStore.recordLike(context, pid, track, isLiked)
        scheduleDebouncedPush(context)
    }

    fun syncFollow(context: Context, artist: FollowedArtist, following: Boolean) {
        val pid = UserPreferences.getAuraCoreProfileId(context)
        com.aura.amp.data.AuraSyncStore.recordFollow(context, pid, artist, following)
        scheduleDebouncedPush(context)
    }

    fun syncPlaylist(context: Context, playlist: Playlist, isDelete: Boolean = false) {
        val pid = UserPreferences.getAuraCoreProfileId(context)
        com.aura.amp.data.AuraSyncStore.recordPlaylist(context, pid, playlist, isDelete)
        scheduleDebouncedPush(context)
    }

    fun syncPlaylistItem(context: Context, playlistId: String, track: Track, isDelete: Boolean = false) {
        val pid = UserPreferences.getAuraCoreProfileId(context)
        com.aura.amp.data.AuraSyncStore.recordPlaylistItem(context, pid, playlistId, track, isDelete)
        scheduleDebouncedPush(context)
    }

    fun syncPlaylistTracks(context: Context, playlistId: String, tracks: List<Track>) {
        if (tracks.isEmpty()) return
        val pid = UserPreferences.getAuraCoreProfileId(context)
        tracks.forEach { tr ->
            com.aura.amp.data.AuraSyncStore.recordPlaylistItem(context, pid, playlistId, tr, isDelete = false)
        }
        scheduleDebouncedPush(context)
    }

    fun syncProgress(context: Context, track: Track, positionMs: Long, durationMs: Long, status: String = "PLAYING") {
        val pid = UserPreferences.getAuraCoreProfileId(context)
        com.aura.amp.data.AuraSyncStore.recordProgress(context, pid, track, positionMs, durationMs, status)
    }

    private suspend fun flushPendingMutations(context: Context, cleanUrl: String, token: String, profileId: String) {
        val pending = com.aura.amp.data.AuraSyncStore.pendingMutations(context, profileId)
        if (pending.isEmpty()) return
        val devId = UserPreferences.getOrCreateAuraCoreDeviceId(context)
        for (mut in pending) {
            val ok = if (mut.entityType == "progress") {
                httpSendRaw(context, cleanUrl, "/api/v1/sync/progress", "POST", token, mut.profileId, mut.payloadJson)
            } else {
                val req = no.aura.sdk.AuraSdkBridge.buildSyncDispatchRequest(
                    baseUrl = cleanUrl,
                    token = token,
                    profileId = mut.profileId,
                    deviceId = devId,
                    module = mut.module,
                    action = mut.action,
                    payloadJson = mut.payloadJson,
                    timestampMs = mut.timestampMs,
                ).getOrNull() ?: continue
                httpSendRaw(context, cleanUrl, "/api/auraconnect/dispatch", "POST", token, mut.profileId, req.bodyJson)
            }
            if (ok) {
                com.aura.amp.data.AuraSyncStore.acknowledgeMutation(context, mut.profileId, mut.id)
            } else {
                break
            }
        }
    }

    /** Admin-only manual system backup: pushes full snapshot and triggers AuraCore system backup. */
    suspend fun createSystemBackup(context: Context): Result<String> = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val baseUrl = UserPreferences.getAuraCoreServerUrl(appContext).trim().trimEnd('/')
        val token = UserPreferences.getAuraCoreAccessToken(appContext)
        if (baseUrl.isBlank() || token.isBlank()) {
            return@withContext Result.failure(IllegalStateException("Not connected to AuraCore."))
        }
        val profileId = UserPreferences.getAuraCoreProfileId(appContext)
        val pushed = pushCurrentSnapshot(appContext, baseUrl, token, profileId)
        val created = httpSendRaw(context, baseUrl, "/api/v1/backup/create", "POST", token, profileId, "{}")
        if (pushed || created) {
            Result.success(tr("System backup saved."))
        } else {
            Result.failure(IllegalStateException("System backup failed."))
        }
    }

    /** Import profile, credentials (Deezer ARL), language, and library from an [AuraSnapshot] (Transfer from…). */
    suspend fun importSnapshot(context: Context, snapshot: AuraSnapshot): Boolean = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        lastSnapshot = snapshot
        val activeProf = snapshot.core.profiles.firstOrNull { it.id == snapshot.core.activeProfileId }
            ?: snapshot.core.profiles.firstOrNull()
        val lang = snapshot.core.globalPreferences.language.trim()
        if (lang.isNotBlank()) {
            UserPreferences.setAppLanguage(appContext, lang)
        }
        activeProf?.credentials?.deezerArl?.trim()?.takeIf { it.length >= 32 }?.let { arl ->
            UserPreferences.setDeezerArlToken(appContext, arl)
        }
        snapshot.decodeModule<AuraAmpBundle>(AuraAmpBundle.MODULE_KEY)?.let { amp ->
            ListeningStatsManager.mergeRemoteStats(
                context = appContext,
                totalMs = amp.totalPlaybackMs,
                weekStartDay = amp.weekStartEpochDay,
                weekMs = amp.weekPlaybackMs,
                tracksPlayed = amp.tracksPlayed,
            )
        }
        true
    }

    /** Applies a snapshot received directly over P2P AuraConnect (without requiring AuraServer). */
    suspend fun applyPeerSnapshot(context: Context, snapshot: AuraSnapshot): Boolean = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        if (!UserPreferences.isAuraSyncEnabled(appContext)) return@withContext false
        val profileId = canonicalProfileId(UserPreferences.getAuraCoreProfileId(appContext))
        if (canonicalProfileId(snapshot.core.activeProfileId) != profileId) {
            return@withContext false
        }
        lastSnapshot = snapshot
        val remoteProf = snapshot.core.profiles.firstOrNull { canonicalProfileId(it.id) == profileId }
        remoteProf?.credentials?.deezerArl?.trim()?.takeIf { it.length >= 32 }?.let { arl ->
            if (UserPreferences.getDeezerArlToken(appContext).trim().isBlank()) {
                UserPreferences.setDeezerArlToken(appContext, arl)
            }
        }
        val ampLibraryEl = snapshot.modules[MODULE_KEY_AMP_LIBRARY] as? JsonObject
        val profilePocket = (ampLibraryEl?.get("byProfile") as? JsonObject)?.get(profileId) as? JsonObject ?: ampLibraryEl
        val remoteLikes = mutableListOf<Track>()
        val remotePlaylists = mutableListOf<Playlist>()
        val remoteTracksMap = mutableMapOf<String, List<Track>>()
        val remoteFollows = mutableListOf<FollowedArtist>()
        val remoteDeletedIds = linkedSetOf<String>()
        if (profilePocket != null) {
            (profilePocket["likedTracks"] as? JsonArray)?.forEach { el ->
                val item = el as? JsonObject ?: return@forEach
                val id = item["id"]?.jsonPrimitive?.content.orEmpty()
                if (id.isNotBlank()) {
                    remoteLikes.add(
                        Track(
                            id = id,
                            title = item["title"]?.jsonPrimitive?.content.orEmpty().ifBlank { "Unknown" },
                            artist = item["artist"]?.jsonPrimitive?.content.orEmpty().ifBlank { "Unknown Artist" },
                            album = item["album"]?.jsonPrimitive?.content.orEmpty(),
                            coverUrl = item["coverUrl"]?.jsonPrimitive?.content.orEmpty(),
                            durationSeconds = ((item["durationMs"]?.jsonPrimitive?.longOrNull ?: 0L) / 1000L).toInt().coerceAtLeast(0),
                            origin = inferOrigin(id),
                            isLiked = true,
                        )
                    )
                }
            }
            (profilePocket["playlists"] as? JsonArray)?.forEach { el ->
                val plObj = el as? JsonObject ?: return@forEach
                val plId = plObj["id"]?.jsonPrimitive?.content.orEmpty()
                if (plId.isBlank()) return@forEach
                val name = plObj["name"]?.jsonPrimitive?.content.orEmpty().ifBlank { "Playlist" }
                val tracks = mutableListOf<Track>()
                (plObj["tracks"] as? JsonArray)?.forEach { tEl ->
                    val tObj = tEl as? JsonObject ?: return@forEach
                    val tid = tObj["id"]?.jsonPrimitive?.content.orEmpty()
                    if (tid.isNotBlank()) {
                        tracks.add(
                            Track(
                                id = tid,
                                title = tObj["title"]?.jsonPrimitive?.content.orEmpty().ifBlank { "Unknown" },
                                artist = tObj["artist"]?.jsonPrimitive?.content.orEmpty().ifBlank { "Unknown Artist" },
                                album = tObj["album"]?.jsonPrimitive?.content.orEmpty(),
                                coverUrl = tObj["coverUrl"]?.jsonPrimitive?.content.orEmpty(),
                                durationSeconds = ((tObj["durationMs"]?.jsonPrimitive?.longOrNull ?: 0L) / 1000L).toInt().coerceAtLeast(0),
                                origin = inferOrigin(tid),
                            )
                        )
                    }
                }
                remotePlaylists.add(Playlist(id = plId, name = name, subtitle = "${tracks.size} Songs", trackCount = tracks.size, coverUrl = tracks.firstOrNull()?.coverUrl.orEmpty()))
                remoteTracksMap[plId] = tracks
            }
            (profilePocket["followedArtists"] as? JsonArray)?.forEach { el ->
                val item = el as? JsonObject ?: return@forEach
                val name = item["name"]?.jsonPrimitive?.content.orEmpty()
                if (name.isNotBlank()) remoteFollows.add(FollowedArtist(name = name, cover = item["cover"]?.jsonPrimitive?.content.orEmpty(), id = item["id"]?.jsonPrimitive?.content.orEmpty()))
            }
            (profilePocket["deletedPlaylistIds"] as? JsonArray)?.forEach { el ->
                el.jsonPrimitive.content.trim().takeIf { it.isNotBlank() }?.let(remoteDeletedIds::add)
            }
        }
        withContext(Dispatchers.Main) {
            PlaylistManager.removePlaylistsById(appContext, remoteDeletedIds + com.aura.amp.data.AuraSyncStore.deletedPlaylistIds(appContext, profileId), profileId)
            PlaylistManager.mergeRemoteLikes(appContext, remoteLikes, profileId)
            PlaylistManager.mergeRemotePlaylists(appContext, remotePlaylists, remoteTracksMap, profileId)
            FollowManager.mergeRemote(appContext, remoteFollows, profileId)
        }
        snapshot.decodeModule<AuraAmpBundle>(AuraAmpBundle.MODULE_KEY)?.let { amp ->
            ListeningStatsManager.mergeRemoteStats(appContext, amp.totalPlaybackMs, amp.weekStartEpochDay, amp.weekPlaybackMs, amp.tracksPlayed)
        }
        val now = System.currentTimeMillis()
        UserPreferences.setAuraSyncLastAt(appContext, now)
        _syncStatus.value = _syncStatus.value.copy(
            active = true,
            lastSyncedAt = now,
            likesCount = PlaylistManager.likedTracks.value.size,
            playlistsCount = PlaylistManager.userPlaylists.value.size,
            followedCount = FollowManager.followedArtists.value.size,
            activeProfileId = profileId,
            message = tr("Synced directly with local device"),
        )
        true
    }

    suspend fun applyPeerBundle(context: Context, bundle: no.aura.connect.modules.sync.ProfileBundle): Boolean = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        if (!UserPreferences.isAuraSyncEnabled(appContext)) return@withContext false
        val profileId = canonicalProfileId(UserPreferences.getAuraCoreProfileId(appContext))
        if (canonicalProfileId(bundle.profileId) != profileId) return@withContext false
        bundle.deezerArl?.trim()?.takeIf { it.length >= 32 }?.let { arl ->
            if (UserPreferences.getDeezerArlToken(appContext).trim().isBlank()) {
                UserPreferences.setDeezerArlToken(appContext, arl)
            }
        }
        val likes = bundle.likedTracks.map { t ->
            Track(id = t.id, title = t.title, artist = t.artist, album = t.album, coverUrl = t.coverUrl.orEmpty(), origin = t.source.ifBlank { inferOrigin(t.id) }, durationSeconds = (t.durationMs / 1000L).toInt().coerceAtLeast(0), isLiked = true)
        }
        val pls = mutableListOf<Playlist>()
        val tracksMap = mutableMapOf<String, List<Track>>()
        bundle.playlists.forEach { pl ->
            val ts = pl.tracks.map { t -> Track(id = t.id, title = t.title, artist = t.artist, album = t.album, coverUrl = t.coverUrl.orEmpty(), origin = t.source.ifBlank { inferOrigin(t.id) }, durationSeconds = (t.durationMs / 1000L).toInt().coerceAtLeast(0)) }
            pls.add(Playlist(id = pl.id, name = pl.title, subtitle = pl.description.ifBlank { "${ts.size} Songs" }, trackCount = ts.size, coverUrl = ts.firstOrNull()?.coverUrl.orEmpty()))
            tracksMap[pl.id] = ts
        }
        withContext(Dispatchers.Main) {
            PlaylistManager.mergeRemoteLikes(appContext, likes, profileId)
            PlaylistManager.mergeRemotePlaylists(appContext, pls, tracksMap, profileId)
        }
        val now = System.currentTimeMillis()
        UserPreferences.setAuraSyncLastAt(appContext, now)
        _syncStatus.value = _syncStatus.value.copy(
            active = true,
            lastSyncedAt = now,
            likesCount = PlaylistManager.likedTracks.value.size,
            playlistsCount = PlaylistManager.userPlaylists.value.size,
            followedCount = FollowManager.followedArtists.value.size,
            activeProfileId = profileId,
            message = tr("Synced directly with local device"),
        )
        true
    }

    /** Unified AuraSync entrypoint: syncs with AuraServer (if paired) and/or trusted P2P devices (without AuraServer). */
    suspend fun syncAll(context: Context): Result<String> = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        if (!UserPreferences.isAuraSyncEnabled(appContext)) {
            val msg = tr("AuraSync is disabled.")
            _syncStatus.value = _syncStatus.value.copy(message = msg)
            return@withContext Result.failure(IllegalStateException(msg))
        }
        val hasServer = UserPreferences.isAuraCoreConnected(appContext)
        val hasPeers = com.aura.amp.AuraConnectManager.pairedTvs.value.isNotEmpty()
        if (!hasServer && !hasPeers) {
            val msg = tr("Pair an AuraServer or a local device first.")
            _syncStatus.value = _syncStatus.value.copy(message = msg)
            return@withContext Result.failure(IllegalStateException(msg))
        }
        val notes = mutableListOf<String>()
        var anySuccess = false
        var lastErr: Throwable? = null
        if (hasServer) {
            pullAndMerge(appContext, force = true)
                .onSuccess {
                    anySuccess = true
                    notes += "AuraServer"
                }
                .onFailure { lastErr = it }
        }
        if (hasPeers) {
            com.aura.amp.AuraConnectManager.syncWithPairedPeers()
                .onSuccess { count ->
                    if (count > 0) {
                        anySuccess = true
                        notes += tr("%s local device(s)", count)
                    }
                }
                .onFailure { lastErr = it }
        }
        val now = System.currentTimeMillis()
        return@withContext if (anySuccess) {
            UserPreferences.setAuraSyncLastAt(appContext, now)
            val msg = tr("Synced with %s", notes.joinToString(" + "))
            _syncStatus.value = _syncStatus.value.copy(
                active = true,
                lastSyncedAt = now,
                likesCount = PlaylistManager.likedTracks.value.size,
                playlistsCount = PlaylistManager.userPlaylists.value.size,
                followedCount = FollowManager.followedArtists.value.size,
                message = msg,
            )
            Result.success(msg)
        } else {
            val errMsg = lastErr?.message ?: tr("No sync target answered.")
            _syncStatus.value = _syncStatus.value.copy(message = tr("Sync failed: %s", errMsg))
            Result.failure(lastErr ?: IllegalStateException(errMsg))
        }
    }

    // ---- Low-level HTTP helpers ----

    private suspend fun putRemoteProfile(
        context: Context,
        cleanUrl: String,
        token: String,
        profileId: String,
        name: String,
        avatar: String,
        isKids: Boolean
    ): Boolean {
        val body = JSONObject().apply {
            put("profile_id", profileId)
            put("name", name)
            if (avatar.isNotBlank()) put("avatar", avatar)
            put("is_kids", isKids)
        }
        return httpSendRaw(context, cleanUrl, "/api/v1/profiles/${encodePathSegment(profileId)}", "PUT", token, profileId, body.toString())
    }

    private suspend fun httpGet(
        context: Context,
        baseUrl: String,
        path: String,
        token: String,
        profileId: String? = null,
        timeoutMs: Int = 8000
    ): Pair<Int, String>? = runCatching {
        if (MobileAuraGuard.active(context)) return@runCatching MobileAuraGuard.request(context, baseUrl, token, "GET", path, profileId)
        val conn = AuraCoreTls.openProtected(URL("${baseUrl.trimEnd('/')}$path")).apply {
            requestMethod = "GET"
            connectTimeout = 6000
            readTimeout = timeoutMs
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/json")
            if (!profileId.isNullOrBlank()) setRequestProperty("X-Profile-ID", profileId)
        }
        try {
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.use { it.readText() }.orEmpty()
            code to text
        } finally {
            conn.disconnect()
        }
    }.getOrNull()

    private suspend fun httpSendRaw(
        context: Context,
        baseUrl: String,
        path: String,
        method: String,
        token: String,
        profileId: String,
        rawBody: String?,
        timeoutMs: Int = 5000
    ): Boolean = runCatching {
        if (MobileAuraGuard.active(context)) return@runCatching (MobileAuraGuard.request(context, baseUrl, token, method, path, profileId, rawBody)?.first ?: 0) in 200..299
        val conn = AuraCoreTls.openProtected(URL("${baseUrl.trimEnd('/')}$path")).apply {
            requestMethod = method
            connectTimeout = timeoutMs
            readTimeout = timeoutMs
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("X-Profile-ID", profileId)
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Accept", "application/json")
            if (rawBody != null) doOutput = true
        }
        try {
            if (rawBody != null) {
                conn.outputStream.use { it.write(rawBody.toByteArray(Charsets.UTF_8)) }
            }
            conn.responseCode in 200..299
        } finally {
            conn.disconnect()
        }
    }.getOrDefault(false)

    private fun encodePathSegment(raw: String): String =
        URLEncoder.encode(raw, "UTF-8").replace("+", "%20")

    private fun resolveUrl(mediaBase: String, raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isBlank()) return ""
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) return trimmed
        return "${mediaBase.trimEnd('/')}/${trimmed.trimStart('/')}"
    }

    private fun inferOrigin(trackId: String): String = when {
        trackId.startsWith("amc:") -> "amc"
        trackId.startsWith("deezer:") -> "deezer"
        trackId.startsWith("plex:") -> "plex"
        trackId.startsWith("emby:") -> "emby"
        trackId.startsWith("jellyfin:") -> "jellyfin"
        trackId.startsWith("local:") -> "local"
        else -> "deezer"
    }
}
