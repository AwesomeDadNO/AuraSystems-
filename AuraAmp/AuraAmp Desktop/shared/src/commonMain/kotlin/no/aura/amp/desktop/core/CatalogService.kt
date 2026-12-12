package no.aura.amp.desktop.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import no.aura.amp.desktop.model.AlbumItem
import no.aura.amp.desktop.model.ArtistSummary
import no.aura.amp.desktop.model.ArtworkPalette
import no.aura.amp.desktop.model.DemoCatalog
import no.aura.amp.desktop.model.TrackItem

data class EclipseStatus(
    val connected: Boolean = false,
    val maskedToken: String = "",
    val statusMessage: String = "No Deezer ARL connected (30s preview active)",
)

data class TrendingArtistItem(
    val id: String,
    val name: String,
    val imageUrl: String = "",
    val subtitle: String = "Trending on Deezer",
    val fansCount: Long = 0L,
    val artwork: ArtworkPalette = DemoCatalog.artWeekndPortrait,
    val featuredTrack: TrackItem? = null,
)

data class ArtistShowcaseData(
    val artistId: String,
    val name: String,
    val imageUrl: String,
    val fansCount: Long = 0L,
    val newRelease: TrackItem? = null,
    val topTracks: List<TrackItem> = emptyList(),
    val albums: List<AlbumItem> = emptyList(),
)

data class CatalogSearchResults(
    val tracks: List<TrackItem> = emptyList(),
    val albums: List<AlbumItem> = emptyList(),
    val artists: List<ArtistSummary> = emptyList(),
)

data class ArtistReleaseAlert(
    val id: String,
    val albumId: String,
    val artistName: String,
    val artistId: String,
    val title: String,
    val recordType: String,
    val releaseDate: String,
    val coverUrl: String,
    val artwork: ArtworkPalette,
    val isUnread: Boolean = true,
)

data class BrowseGenre(
    val id: String,
    val name: String,
    val subtitle: String,
    val accentHex: Long,
    val secondaryHex: Long,
)

data class BrowseMood(
    val id: String,
    val name: String,
    val iconEmoji: String,
    val searchTag: String,
    val accentHex: Long,
    val secondaryHex: Long,
)

fun defaultBrowseMoods(): List<BrowseMood> = listOf(
    BrowseMood("mood_happy", "Happy", "☀️", "happy feel good", 0xFFE67E22, 0xFF873600),
    BrowseMood("mood_chill", "Chill", "🌊", "chill acoustic lofi", 0xFF2980B9, 0xFF1B4F72),
    BrowseMood("mood_focus", "Focus", "🎧", "deep focus ambient study", 0xFF16A085, 0xFF0E6251),
    BrowseMood("mood_energetic", "Energetic", "⚡", "workout running energy", 0xFFD35400, 0xFF6E2C00),
    BrowseMood("mood_sad", "Sad", "🌧️", "sad melancholy sorrow", 0xFF5D6D7E, 0xFF2C3E50),
    BrowseMood("mood_romantic", "Romantic", "❤️", "romantic love ballads", 0xFFC0392B, 0xFF641E16),
    BrowseMood("mood_relaxed", "Relaxed", "☁️", "relax slow evening calm", 0xFF27AE60, 0xFF145A32),
    BrowseMood("mood_sleep", "Sleep", "🌙", "sleep ambient bedtime", 0xFF8E44AD, 0xFF4A235A),
    BrowseMood("mood_motivated", "Motivated", "🎯", "motivation victory pump", 0xFFF39C12, 0xFF7D6608),
    BrowseMood("mood_party", "Party", "✨", "party dance club celebration", 0xFFE91E63, 0xFF880E4F),
)

data class ResolvedAudioStream(
    val url: String,
    val formatLabel: String = "",
)

interface CatalogGateway {
    val eclipseStatus: StateFlow<EclipseStatus>

    fun currentArl(): String = ""
    suspend fun validateAndSaveArl(arlToken: String): Result<EclipseStatus>
    suspend fun clearArl()
    suspend fun resolveStreamUrl(
        track: TrackItem,
        preferredQuality: PreferredAudioQuality = PreferredAudioQuality.LOSSLESS,
    ): String
    suspend fun resolveStreamWithQuality(
        track: TrackItem,
        preferredQuality: PreferredAudioQuality = PreferredAudioQuality.LOSSLESS,
    ): ResolvedAudioStream = ResolvedAudioStream(resolveStreamUrl(track, preferredQuality))
    suspend fun loadArtistShowcase(artistName: String, artistId: String = ""): ArtistShowcaseData?
    suspend fun loadAlbumTracks(albumId: String, albumTitle: String, artistName: String, fallbackCover: String = ""): List<TrackItem>
    suspend fun fetchDeezerTrendingArtists(limit: Int = 5): List<TrendingArtistItem>
    suspend fun fetchDeezerTrendingTracks(limit: Int = 20): List<TrackItem>
    suspend fun fetchEditorialNewReleases(limit: Int = 14): List<AlbumItem>
    suspend fun fetchGenreTracks(genreId: String, limit: Int = 20): List<TrackItem>
    suspend fun fetchFollowedArtistsNewReleases(followed: List<FollowedArtist>): List<ArtistReleaseAlert>
    suspend fun fetchItunesTopSongs(country: String = "no", limit: Int = 20): List<TrackItem>
    suspend fun fetchItunesTopAlbums(country: String = "no", limit: Int = 12): List<AlbumItem>
    suspend fun searchCatalog(query: String): CatalogSearchResults
    suspend fun matchExternalTrack(isrc: String, title: String, artist: String, fallbackCover: String = ""): TrackItem?
}

object NoOpCatalogGateway : CatalogGateway {
    private val _eclipse = MutableStateFlow(EclipseStatus())
    override val eclipseStatus: StateFlow<EclipseStatus> = _eclipse.asStateFlow()

    override suspend fun validateAndSaveArl(arlToken: String): Result<EclipseStatus> =
        Result.failure(UnsupportedOperationException("Ingen Eclipse-klient i forhåndsvisningsmodus"))

    override suspend fun clearArl() = Unit
    override suspend fun resolveStreamUrl(track: TrackItem, preferredQuality: PreferredAudioQuality): String =
        track.streamUrl.ifBlank { track.previewUrl }

    override suspend fun loadArtistShowcase(artistName: String, artistId: String): ArtistShowcaseData? = null
    override suspend fun loadAlbumTracks(albumId: String, albumTitle: String, artistName: String, fallbackCover: String): List<TrackItem> = emptyList()
    override suspend fun fetchDeezerTrendingArtists(limit: Int): List<TrendingArtistItem> = emptyList()
    override suspend fun fetchDeezerTrendingTracks(limit: Int): List<TrackItem> = emptyList()
    override suspend fun fetchEditorialNewReleases(limit: Int): List<AlbumItem> = emptyList()
    override suspend fun fetchGenreTracks(genreId: String, limit: Int): List<TrackItem> = emptyList()
    override suspend fun fetchFollowedArtistsNewReleases(followed: List<FollowedArtist>): List<ArtistReleaseAlert> = emptyList()
    override suspend fun fetchItunesTopSongs(country: String, limit: Int): List<TrackItem> = emptyList()
    override suspend fun fetchItunesTopAlbums(country: String, limit: Int): List<AlbumItem> = emptyList()
    override suspend fun searchCatalog(query: String): CatalogSearchResults = CatalogSearchResults()
    override suspend fun matchExternalTrack(isrc: String, title: String, artist: String, fallbackCover: String): TrackItem? = null
}

fun defaultBrowseGenres(): List<BrowseGenre> = listOf(
    BrowseGenre("132", "Pop", "Hits & radio favorites", 0xFFD94F2A, 0xFF5A1A14),
    BrowseGenre("116", "Hip-Hop / Rap", "Beats & flow", 0xFF7B3FA0, 0xFF28123D),
    BrowseGenre("106", "Electronic", "House, techno & synth", 0xFF1A8C8A, 0xFF0A2E33),
    BrowseGenre("152", "Rock", "Guitars & classics", 0xFFC0392B, 0xFF3E1210),
    BrowseGenre("165", "R&B / Soul", "Smooth grooves", 0xFFB9770E, 0xFF3D2408),
    BrowseGenre("85", "Alternative", "Indie & fresh sounds", 0xFF2E6DA4, 0xFF10253E),
    BrowseGenre("113", "Dance / Workout", "High energy", 0xFFD45A18, 0xFF471C07),
    BrowseGenre("129", "Jazz & Chill", "Late night & focus", 0xFF2C785C, 0xFF0D2920),
)
