package no.aura.amp.desktop.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import no.aura.amp.desktop.model.AlbumItem
import no.aura.amp.desktop.model.ArtworkPalette
import no.aura.amp.desktop.model.TrackItem
import no.aura.connect.model.AuraSnapshot

data class DiscoveredCoreServer(
    val serverId: String,
    val serverName: String,
    val baseUrl: String,
    val apiVersion: Int = 1,
    val tlsPin: String = "",
)

data class AuraMusicEngineStatus(
    val available: Boolean = false,
    val discover: Boolean = false,
    val sources: Boolean = false,
    val download: Boolean = false,
    val service: String = "",
)

data class AuraCoreConnectionInfo(
    val connected: Boolean = false,
    val serverId: String = "",
    val serverName: String = "",
    val baseUrl: String = "",
    val plainUrl: String = "",
    val tlsPinned: Boolean = false,
    val artistsCount: Int = 0,
    val albumsCount: Int = 0,
    val tracksCount: Int = 0,
    val musicEngine: AuraMusicEngineStatus = AuraMusicEngineStatus(),
    val statusMessage: String = "Ikke tilkoblet AuraCore / AuraMusicEngine",
    val guardAvailable: Boolean = false,
    val guardActive: Boolean = false,
    val guardWanted: Boolean = true,
    val tailnetStatus: String = "",
    val tailnetAddress: String? = null,
    val tailnetConfigured: Boolean = false,
    val tailnetEnabled: Boolean = true,
    val connectionState: String = "DISCONNECTED",
    val certEpoch: Long = 0L,
    val certNotAfterUnix: Long = 0L,
    val rePairRequired: Boolean = false,
    val deviceIdentityPin: String = "",
)

data class AuraCorePlaylist(
    val id: String,
    val title: String,
    val description: String,
    val coverUrl: String,
    val tracks: List<TrackItem>,
)

data class MusicVideoItem(
    val id: String,
    val title: String,
    val artist: String,
    val quality: String = "",
    val durationSec: Int = 0,
    val width: Int = 0,
    val height: Int = 0,
    val container: String = "mp4",
    val posterUrl: String = "",
    val streamUrl: String = "",
    val artwork: ArtworkPalette,
)

data class PagedAuraCoreTracks(
    val tracks: List<TrackItem>,
    val total: Int,
    val offset: Int,
    val limit: Int,
)

data class AuraCoreLibraryData(
    val tracks: List<TrackItem>,
    val albums: List<AlbumItem>,
    val playlists: List<AuraCorePlaylist>,
    val likedTracks: List<TrackItem>,
    val likedTrackIds: Set<String>,
    val followedArtists: List<FollowedArtist>,
    val remoteProfiles: List<UserProfile>,
    val musicVideos: List<MusicVideoItem> = emptyList(),
    val artists: List<no.aura.amp.desktop.model.ArtistSummary> = emptyList(),
    val genres: List<String> = emptyList(),
    val serverUnavailable: Boolean = false,
    val deletedPlaylistIds: Set<String> = emptySet(),
    val connectionInfo: AuraCoreConnectionInfo,
)

interface AuraCoreRepository {
    val connectionInfo: StateFlow<AuraCoreConnectionInfo>
    val syncSnapshot: StateFlow<AuraSyncSnapshot>

    suspend fun discoverServers(timeoutMs: Long = 3_000L): List<DiscoveredCoreServer>
    suspend fun claimCode(
        baseUrl: String,
        code: String,
        deviceName: String = "AuraAmp Desktop",
    ): Result<AuraCoreConnectionInfo>
    suspend fun reconnect(): Result<AuraCoreConnectionInfo> = Result.success(connectionInfo.value)
    suspend fun ensureAuraGuard(): Boolean = false
    suspend fun refreshTailnet(manual: Boolean = false) {}
    suspend fun turnOffTailnet() {}
    suspend fun setAuraGuardWanted(enabled: Boolean): Boolean = false
    suspend fun loadLibrary(): Result<AuraCoreLibraryData>
    suspend fun fetchTracksPage(
        query: String = "",
        genre: String = "",
        limit: Int = 100,
        offset: Int = 0,
    ): Result<PagedAuraCoreTracks> = Result.success(PagedAuraCoreTracks(emptyList(), 0, offset, limit))
    fun isLiveProxyUrl(url: String): Boolean = false
    suspend fun resolveTrackStreamUrl(track: TrackItem): String = track.streamUrl
    suspend fun search(query: String): Result<List<TrackItem>>
    suspend fun syncLike(track: TrackItem, isLiked: Boolean)
    suspend fun syncFollow(artist: FollowedArtist, following: Boolean)
    suspend fun syncPlaylist(playlist: UserPlaylist, isDelete: Boolean = false)
    suspend fun syncPlaylistItem(playlistId: String, track: TrackItem, isDelete: Boolean = false)
    suspend fun syncProgress(track: TrackItem, positionMs: Long, durationMs: Long, playing: Boolean)
    fun setActiveProfileId(profileId: String) = Unit
    suspend fun syncProfile(profile: UserProfile)
    suspend fun pushSnapshot(snapshot: AuraSnapshot): Boolean = false
    suspend fun pullSnapshot(): AuraSnapshot? = null
    suspend fun reconcileSync(): Result<Unit> = Result.success(Unit)
    fun setSyncEnabled(enabled: Boolean) = Unit
    fun recordSyncOutcome(
        likesCount: Int,
        playlistsCount: Int,
        followedCount: Int,
        statusMessage: String,
        errorMessage: String? = null,
    ) = Unit
    suspend fun createSystemBackup(snapshot: AuraSnapshot): Result<String> = Result.failure(UnsupportedOperationException("Not connected"))
    suspend fun observeEvents(onLibraryUpdated: () -> Unit)
    suspend fun unpair()
}

object NoOpAuraCoreRepository : AuraCoreRepository {
    private val _info = MutableStateFlow(AuraCoreConnectionInfo())
    override val connectionInfo: StateFlow<AuraCoreConnectionInfo> = _info.asStateFlow()
    private val _sync = MutableStateFlow(AuraSyncSnapshot())
    override val syncSnapshot: StateFlow<AuraSyncSnapshot> = _sync.asStateFlow()

    override suspend fun discoverServers(timeoutMs: Long): List<DiscoveredCoreServer> = emptyList()
    override suspend fun claimCode(baseUrl: String, code: String, deviceName: String): Result<AuraCoreConnectionInfo> =
        Result.failure(UnsupportedOperationException("Ingen AuraCore-klient i forhåndsvisningsmodus"))
    override suspend fun loadLibrary(): Result<AuraCoreLibraryData> =
        Result.failure(UnsupportedOperationException("Ikke tilkoblet"))
    override suspend fun search(query: String): Result<List<TrackItem>> = Result.success(emptyList())
    override suspend fun syncLike(track: TrackItem, isLiked: Boolean) = Unit
    override suspend fun syncFollow(artist: FollowedArtist, following: Boolean) = Unit
    override suspend fun syncPlaylist(playlist: UserPlaylist, isDelete: Boolean) = Unit
    override suspend fun syncPlaylistItem(playlistId: String, track: TrackItem, isDelete: Boolean) = Unit
    override suspend fun syncProgress(track: TrackItem, positionMs: Long, durationMs: Long, playing: Boolean) = Unit
    override suspend fun syncProfile(profile: UserProfile) = Unit
    override suspend fun observeEvents(onLibraryUpdated: () -> Unit) = Unit
    override suspend fun unpair() = Unit
}
