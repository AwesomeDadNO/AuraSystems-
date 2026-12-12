package no.aura.amp.desktop.model

import androidx.compose.ui.graphics.Color
import no.aura.amp.desktop.core.AuraCoreConnectionInfo
import no.aura.amp.desktop.core.MusicVideoItem
import no.aura.amp.desktop.core.TrendingArtistItem

enum class RailSection(val label: String) {
    HOME("Home"),
    BROWSE("Browse"),
    SEARCH("Search"),
    FOLLOWING("Following"),
    NOTIFICATIONS("Notifications"),
    LIBRARY("Artist"),
    PLAYLISTS("Playlists"),
    MUSIC_VIDEOS("Music Videos"),
    LYRICS("Lyrics"),
    AUDIO("Settings"),
    PROFILE("Profile"),
    ABOUT("About AuraAmp"),
}

enum class ContextKind {
    HOME,
    ARTIST,
    PLAYLIST,
    QUEUE,
    SESSION,
    SERVER,
    CHARTS,
    ALBUM,
}

enum class HomeRightPane {
    OVERVIEW,
    QUEUE,
    FAVORITES,
    CHARTS,
}

enum class RepeatMode {
    OFF,
    ALL,
    ONE,
}

data class ContextCardModel(
    val id: String,
    val kind: ContextKind,
    val eyebrow: String,
    val title: String,
    val subtitle: String = "",
    val hasLiveEqualizer: Boolean = false,
    val hasBroadcastIcon: Boolean = false,
    val closable: Boolean = false,
)

/**
 * Visual palette for procedural high-craft album & artist artwork so the UI renders
 * vibrantly offline and immediately on launch, while cleanly acting as fallback behind Coil 3 images.
 */
data class ArtworkPalette(
    val primary: Color,
    val secondary: Color,
    val highlight: Color,
    val accent: Color,
    val motif: ArtworkMotif = ArtworkMotif.PORTRAIT,
)

enum class ArtworkMotif {
    PORTRAIT,
    NEON_SUN,
    MONOCHROME_VINYL,
    CRIMSON_STAGE,
    AMBER_HORIZON,
    MIDNIGHT_WAVE,
}

data class TrackItem(
    val id: String,
    val number: Int,
    val title: String,
    val artist: String,
    val album: String,
    val durationSec: Int,
    val qualityLabel: String = "FLAC 24-bit • 192 kHz",
    val playCountLabel: String = "",
    val likesCount: Int = 0,
    val isLiked: Boolean = false,
    val artwork: ArtworkPalette,
    val coverUrl: String = "",
    val streamUrl: String = "",
    val previewUrl: String = "",
    val localPath: String = "",
    val origin: String = "demo",
    val sourceRef: String = "",
)

data class AlbumItem(
    val id: String,
    val title: String,
    val artist: String,
    val year: String,
    val format: String = "FLAC 24-bit",
    val artwork: ArtworkPalette,
    val coverUrl: String = "",
    val artistId: String = "",
    val trackCount: Int = 0,
)

data class ArtistSummary(
    val name: String,
    val imageUrl: String = "",
    val artwork: ArtworkPalette = DemoCatalog.artWeekndPortrait,
    val trackCount: Int = 0,
    val albumCount: Int = 0,
)

data class OutputDevice(
    val id: String,
    val name: String,
    val transport: String,
    val spec: String,
    val active: Boolean = false,
    val isRemoteAuraPlay: Boolean = false,
    val isLocalAudio: Boolean = false,
    val isSonos: Boolean = false,
    val isPaired: Boolean = false,
    val deviceId: String = "",
    val host: String = "",
    val port: Int = 0,
)

data class ListenerAvatar(
    val initials: String,
    val name: String,
    val tint: Color,
)

data class AuraDesktopState(
    val isTvMode: Boolean = false,
    val activeRail: RailSection = RailSection.HOME,
    val activeContextId: String = "home_trending",
    val historyBack: List<String> = emptyList(),
    val historyForward: List<String> = emptyList(),
    val contexts: List<ContextCardModel> = emptyList(),
    val trendingArtists: List<TrendingArtistItem> = emptyList(),
    val trendingTracks: List<TrackItem> = emptyList(),
    val activeHeroIndex: Int = 0,
    val artistName: String = "",
    val artistImageUrl: String = "",
    val artistArtwork: ArtworkPalette = DemoCatalog.artWeekndPortrait,
    val artistAudioSpec: String = "",
    val isFollowingArtist: Boolean = false,
    val newRelease: TrackItem? = null,
    val popularTracks: List<TrackItem> = emptyList(),
    val albums: List<AlbumItem> = emptyList(),
    val libraryTracks: List<TrackItem> = emptyList(),
    val syncedLikedTracks: List<TrackItem> = emptyList(),
    val mediaServerTracks: List<TrackItem> = emptyList(),
    val localTracks: List<TrackItem> = emptyList(),
    val chartsTracks: List<TrackItem> = emptyList(),
    val chartsAlbums: List<AlbumItem> = emptyList(),
    val openAlbumTitle: String = "",
    val openAlbumArtist: String = "",
    val openAlbumTracks: List<TrackItem> = emptyList(),
    val sessionTitle: String = "RemotePlay",
    val sessionHost: String = "LISTENING SESSION • AuraPlay v2",
    val sessionDescription: String = "Synchronized lossless listening across AuraBox TV & speakers — seamlessly in sync between living room and desktop.",
    val sessionStatus: String = "AURAPLAY v2 • READY",
    val sessionJoined: Boolean = false,
    val sessionListeners: List<ListenerAvatar> = emptyList(),
    val sessionTracks: List<TrackItem> = emptyList(),
    val playlistTitle: String = "AuraMusic Library",
    val playlistTracks: List<TrackItem> = emptyList(),
    val currentTrackId: String = "",
    val isPlaying: Boolean = false,
    val progress: Float = 0f,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val activeAudioFormatLabel: String = "",
    val isShuffle: Boolean = false,
    val repeatMode: RepeatMode = RepeatMode.ALL,
    val outputDevices: List<OutputDevice> = emptyList(),
    val showOutputPicker: Boolean = false,
    val showQuickPlaylistPicker: Boolean = false,
    val showEqualizerPopover: Boolean = false,
    val isScreensaverActive: Boolean = false,
    val isEditingWidgets: Boolean = false,
    val highlightAboutQualityInfo: Boolean = false,
    val homeRightPane: HomeRightPane = HomeRightPane.OVERVIEW,
    val pinnedFavoritesId: String = "sys_liked",
    val pinnedFavoritesTitle: String = "My Favorites",
    val selectedPlaylistId: String = "sys_library",
    val activeSourceTitle: String = "AuraMusic Library",
    val activeSourceContextId: String = "playlist_gold",
    val previousContextTitle: String = "",
    val previousContextId: String = "",
    val activeQueueTracks: List<TrackItem> = emptyList(),
    val activeTrackOverride: TrackItem? = null,
    val playingArtistImageUrl: String = "",
    val musicVideos: List<MusicVideoItem> = emptyList(),
    val auraCoreInfo: AuraCoreConnectionInfo = AuraCoreConnectionInfo(),
    val playbackNotice: String? = null,
) {
    val allTracks: List<TrackItem>
        get() = (listOfNotNull(activeTrackOverride) + activeQueueTracks + syncedLikedTracks + localTracks + libraryTracks + mediaServerTracks + openAlbumTracks + trendingTracks + chartsTracks + popularTracks + sessionTracks + playlistTracks + listOfNotNull(newRelease))
            .distinctBy { it.id }

    val currentTrack: TrackItem
        get() = activeTrackOverride?.takeIf { it.id == currentTrackId }
            ?: allTracks.firstOrNull { it.id == currentTrackId }
            ?: allTracks.firstOrNull()
            ?: TrackItem(
                id = "",
                number = 0,
                title = "",
                artist = "",
                album = "",
                durationSec = 0,
                artwork = DemoCatalog.artMonochrome,
            )

    val activeContext: ContextCardModel
        get() = contexts.firstOrNull { it.id == activeContextId }
            ?: contexts.firstOrNull()
            ?: ContextCardModel(
                id = "home_trending",
                kind = ContextKind.HOME,
                eyebrow = "TRENDING",
                title = "HOME",
            )

    val activeOutput: OutputDevice
        get() = outputDevices.firstOrNull { it.active }
            ?: outputDevices.firstOrNull()
            ?: OutputDevice("local_desktop", "This Computer", "Local Audio", "Bit-perfect FLAC / MP3 / WAV", active = true, isLocalAudio = true)
}

fun formatDuration(seconds: Int): String {
    if (seconds <= 0) return "--:--"
    val safe = seconds.coerceAtLeast(0)
    val m = safe / 60
    val s = safe % 60
    return "$m:${s.toString().padStart(2, '0')}"
}

fun paletteForKey(key: String): ArtworkPalette {
    val palettes = listOf(
        DemoCatalog.artAfterHours,
        DemoCatalog.artTakeMyBreath,
        DemoCatalog.artStarboy,
        DemoCatalog.artDawnFm,
        DemoCatalog.artMonochrome,
    )
    val idx = (key.hashCode() and Int.MAX_VALUE) % palettes.size
    return palettes[idx]
}

object DemoCatalog {
    val artWeekndPortrait = ArtworkPalette(
        primary = Color(0xFF1A090B),
        secondary = Color(0xFF9C161D),
        highlight = Color(0xFFE5864D),
        accent = Color(0xFFFF7A00),
        motif = ArtworkMotif.PORTRAIT,
    )
    val artTakeMyBreath = ArtworkPalette(
        primary = Color(0xFF132238),
        secondary = Color(0xFFCF422C),
        highlight = Color(0xFFF3C382),
        accent = Color(0xFFFF7A00),
        motif = ArtworkMotif.NEON_SUN,
    )
    val artStarboy = ArtworkPalette(
        primary = Color(0xFF9C1125),
        secondary = Color(0xFF191D32),
        highlight = Color(0xFFFFD13B),
        accent = Color(0xFFFF7A00),
        motif = ArtworkMotif.CRIMSON_STAGE,
    )
    val artAfterHours = ArtworkPalette(
        primary = Color(0xFF1B1917),
        secondary = Color(0xFF6B1E14),
        highlight = Color(0xFFE09F63),
        accent = Color(0xFFFF7A00),
        motif = ArtworkMotif.AMBER_HORIZON,
    )
    val artDawnFm = ArtworkPalette(
        primary = Color(0xFF0E1D2A),
        secondary = Color(0xFF285873),
        highlight = Color(0xFFC8E4EE),
        accent = Color(0xFFFF7A00),
        motif = ArtworkMotif.MIDNIGHT_WAVE,
    )
    val artMonochrome = ArtworkPalette(
        primary = Color(0xFF17181A),
        secondary = Color(0xFF45484C),
        highlight = Color(0xFFD6DCE0),
        accent = Color(0xFFFF7A00),
        motif = ArtworkMotif.MONOCHROME_VINYL,
    )

    val contexts = listOf(
        ContextCardModel(
            id = "home_trending",
            kind = ContextKind.HOME,
            eyebrow = "TRENDING",
            title = "DEEZER • HOME",
            hasLiveEqualizer = true,
        ),
        ContextCardModel(
            id = "artist_weeknd",
            kind = ContextKind.ARTIST,
            eyebrow = "ARTIST",
            title = "THE WEEKND",
        ),
        ContextCardModel(
            id = "playlist_gold",
            kind = ContextKind.PLAYLIST,
            eyebrow = "AURAMUSIC",
            title = "AURAMUSIC LIBRARY",
        ),
        ContextCardModel(
            id = "queue_now",
            kind = ContextKind.QUEUE,
            eyebrow = "UP NEXT",
            title = "Playback Queue",
        ),
        ContextCardModel(
            id = "session_remote",
            kind = ContextKind.SESSION,
            eyebrow = "LISTENING SESSION",
            title = "RemotePlay",
            hasBroadcastIcon = true,
        ),
        ContextCardModel(
            id = "charts_itunes",
            kind = ContextKind.CHARTS,
            eyebrow = "TOP CHARTS",
            title = "ITUNES TOP CHARTS",
        ),
        ContextCardModel(
            id = "server_auracore",
            kind = ContextKind.SERVER,
            eyebrow = "SERVER • DEVICE",
            title = "AuraCore • Sources",
            subtitle = "Local audio engine",
        ),
    )

    val newRelease = TrackItem(
        id = "nr_breath",
        number = 0,
        title = "Take My Breath",
        artist = "The Weeknd",
        album = "Dawn FM",
        durationSec = 339,
        qualityLabel = "FLAC 24-bit • 96 kHz",
        playCountLabel = "312 932 441",
        likesCount = 28,
        isLiked = true,
        artwork = artTakeMyBreath,
    )

    val popularTracks = listOf(
        TrackItem(
            id = "t1",
            number = 1,
            title = "Blinding Lights",
            artist = "The Weeknd",
            album = "After Hours",
            durationSec = 200,
            qualityLabel = "FLAC 24-bit • 192 kHz",
            playCountLabel = "2 972 932 930",
            likesCount = 41,
            isLiked = true,
            artwork = artAfterHours,
        ),
        TrackItem(
            id = "t2",
            number = 2,
            title = "Take My Breath",
            artist = "The Weeknd",
            album = "Dawn FM",
            durationSec = 339,
            qualityLabel = "FLAC 24-bit • 96 kHz",
            playCountLabel = "312 932 441",
            likesCount = 23,
            isLiked = true,
            artwork = artTakeMyBreath,
        ),
        TrackItem(
            id = "t3",
            number = 3,
            title = "Save Your Tears",
            artist = "The Weeknd",
            album = "After Hours",
            durationSec = 215,
            qualityLabel = "FLAC 24-bit • 192 kHz",
            playCountLabel = "222 930 242",
            likesCount = 19,
            isLiked = true,
            artwork = artAfterHours,
        ),
        TrackItem(
            id = "t4",
            number = 4,
            title = "Starboy",
            artist = "The Weeknd, Daft Punk",
            album = "Starboy",
            durationSec = 230,
            qualityLabel = "FLAC 24-bit • 96 kHz",
            playCountLabel = "114 234 923",
            likesCount = 14,
            isLiked = false,
            artwork = artStarboy,
        ),
    )

    val albums = listOf(
        AlbumItem("alb1", "Starboy", "The Weeknd", "2016", "FLAC 24-bit", artStarboy),
        AlbumItem("alb2", "After Hours", "The Weeknd", "2020", "FLAC 24-bit • 192 kHz", artAfterHours),
        AlbumItem("alb3", "Dawn FM", "The Weeknd", "2022", "FLAC 24-bit • 96 kHz", artDawnFm),
        AlbumItem("alb4", "A Little Piece", "Kiyomi", "2025", "FLAC 16-bit", artMonochrome),
    )

    val sessionTracks = listOf(
        TrackItem("s1", 1, "Take My Breath", "The Weeknd", "Dawn FM", 339, "FLAC 24-bit • 96 kHz", likesCount = 23, isLiked = true, artwork = artTakeMyBreath),
        TrackItem("s2", 2, "Two Words", "Kanye West", "The College Dropout", 266, "FLAC 24-bit • 192 kHz", likesCount = 12, isLiked = true, artwork = artAfterHours),
        TrackItem("s3", 3, "Survival of the Fittest", "Mobb Deep", "The Infamous", 224, "FLAC 16-bit • 44.1 kHz", likesCount = 23, isLiked = true, artwork = artMonochrome),
        TrackItem("s4", 4, "Finish Line", "Elton John, Stevie Wonder", "The Lockdown Sessions", 264, "FLAC 24-bit • 96 kHz", likesCount = 23, isLiked = true, artwork = artDawnFm),
        TrackItem("s5", 5, "A Little Piece", "Kiyomi", "Quiet Tape", 218, "FLAC 24-bit • 96 kHz", likesCount = 18, isLiked = true, artwork = artMonochrome),
        TrackItem("s6", 6, "What I've Done", "Linkin Park", "Minutes to Midnight", 205, "FLAC 24-bit • 96 kHz", likesCount = 23, isLiked = false, artwork = artStarboy),
    )

    val playlistTracks = listOf(
        TrackItem("p1", 1, "Blinding Lights", "The Weeknd", "After Hours", 200, "FLAC 24-bit • 192 kHz", likesCount = 41, isLiked = true, artwork = artAfterHours),
        TrackItem("p2", 2, "A Little Piece", "Kiyomi", "Quiet Tape", 218, "FLAC 24-bit • 96 kHz", likesCount = 18, isLiked = true, artwork = artMonochrome),
        TrackItem("p3", 3, "I Wanna Be Yours", "Arctic Monkeys", "AM", 184, "FLAC 16-bit • 44.1 kHz", likesCount = 31, isLiked = true, artwork = artDawnFm),
        TrackItem("p4", 4, "Shelter", "Porter Robinson, Madeon", "Shelter", 219, "FLAC 24-bit • 96 kHz", likesCount = 27, isLiked = true, artwork = artTakeMyBreath),
        TrackItem("p5", 5, "GODS", "League of Legends, NewJeans", "Worlds 2023", 220, "FLAC 24-bit • 96 kHz", likesCount = 35, isLiked = false, artwork = artStarboy),
    )

    val listeners = listOf(
        ListenerAvatar("TV", "Living Room TV", Color(0xFFFF7A00)),
        ListenerAvatar("SB", "Sonos Beam", Color(0xFF1F7A68)),
        ListenerAvatar("MB", "MacBook Pro", Color(0xFF5D6D7E)),
        ListenerAvatar("PH", "Galaxy S", Color(0xFFC05621)),
    )

    val outputs = listOf(
        OutputDevice("local_desktop", "This Computer", "Local Audio", "Bit-perfect FLAC / MP3 / WAV", active = true, isLocalAudio = true),
        OutputDevice("usb_dac", "USB-DAC", "Exclusive Output", "Bit-perfect 24-bit • 192 kHz", active = false, isLocalAudio = true),
    )
}
