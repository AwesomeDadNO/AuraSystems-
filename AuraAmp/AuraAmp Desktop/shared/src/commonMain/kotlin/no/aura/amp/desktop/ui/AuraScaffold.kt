package no.aura.amp.desktop.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import no.aura.amp.desktop.audio.EqualizerState
import no.aura.amp.desktop.core.ArtistReleaseAlert
import no.aura.amp.desktop.core.AuraPlayDevice
import no.aura.amp.desktop.core.AuraSyncSnapshot
import no.aura.amp.desktop.core.BrowseGenre
import no.aura.amp.desktop.core.DiscoveredCoreServer
import no.aura.amp.desktop.core.EclipseStatus
import no.aura.amp.desktop.core.FollowedArtist
import no.aura.amp.desktop.core.LyricsResult
import no.aura.amp.desktop.core.MediaServerKind
import no.aura.amp.desktop.core.MediaServerStatus
import no.aura.amp.desktop.core.MusicVideoItem
import no.aura.amp.desktop.core.PendingSasPrompt
import no.aura.amp.desktop.core.PlexPinState
import no.aura.amp.desktop.core.PreferredAudioQuality
import no.aura.amp.desktop.core.SpotifyAuthStatus
import no.aura.amp.desktop.core.SpotifyPlaylistSummary
import no.aura.amp.desktop.core.TopWidgetType
import no.aura.amp.desktop.core.TrendingArtistItem
import no.aura.amp.desktop.core.UserPlaylist
import no.aura.amp.desktop.core.UserProfile
import no.aura.amp.desktop.i18n.t
import no.aura.amp.desktop.model.AlbumItem
import no.aura.amp.desktop.model.ArtistSummary
import no.aura.amp.desktop.model.AuraDesktopState
import no.aura.amp.desktop.model.ContextKind
import no.aura.amp.desktop.model.HomeRightPane
import no.aura.amp.desktop.model.OutputDevice
import no.aura.amp.desktop.model.RailSection
import no.aura.amp.desktop.model.TrackItem
import no.aura.amp.desktop.theme.AuraColors
import no.aura.amp.desktop.theme.auraBackdrop
import no.aura.amp.desktop.ui.components.AuraArtworkImage
import no.aura.amp.desktop.ui.components.AuraNavigationRail
import no.aura.amp.desktop.ui.components.ContextHeaderRow
import no.aura.amp.desktop.ui.components.EqualizerPanel
import no.aura.amp.desktop.ui.components.PlayerBottomBar
import no.aura.amp.desktop.ui.components.ScreensaverOverlay
import no.aura.amp.desktop.ui.components.ScreensaverSelectionMode
import no.aura.amp.desktop.ui.components.ScreensaverWallpaper
import no.aura.amp.desktop.ui.components.TopWidgetCardData
import no.aura.amp.desktop.ui.components.auraTvFocusable
import no.aura.amp.desktop.ui.screens.AboutScreen
import no.aura.amp.desktop.ui.screens.ArtistShowcaseScreen
import no.aura.amp.desktop.ui.screens.BrowseScreen
import no.aura.amp.desktop.ui.screens.FollowingScreen
import no.aura.amp.desktop.ui.screens.HomeTrendingScreen
import no.aura.amp.desktop.ui.screens.LyricsScreen
import no.aura.amp.desktop.ui.screens.MusicVideosScreen
import no.aura.amp.desktop.ui.screens.NotificationsScreen
import no.aura.amp.desktop.ui.screens.PlaylistsScreen
import no.aura.amp.desktop.ui.screens.ProfileScreen
import no.aura.amp.desktop.ui.screens.SearchScreen
import no.aura.amp.desktop.ui.screens.ServerDeviceScreen
import no.aura.amp.desktop.ui.screens.SessionQueueScreen
import no.aura.amp.desktop.ui.screens.defaultFallbackTrendingArtists
import no.aura.amp.desktop.ui.screens.toAlbumItem

/**
 * 4-Zone Frameless Shell shared 100% between Desktop and TV:
 *  - Full-bleed artist hero backdrop bleeding underneath the left rail & top context cards (Mode A)
 *  - Zone 1: Top Context Header Row (dynamic translucent tabs)
 *  - Zone 2: Dynamic Canvas (Artist Showcase / RemotePlay / AuraMusic / iTunes Charts / Album / Server / Search / Lyrics)
 *  - Zone 3: Persistent Bottom Dock (anchored flush to the bottom edge)
 *  - Zone 4: Left Icon Rail (68.dp wide, edge-focused on TV)
 */
@Composable
fun AuraScaffold(
    state: AuraDesktopState,
    searchQuery: String,
    isSearchingRemote: Boolean,
    matchingArtists: List<ArtistSummary>,
    matchingAlbums: List<AlbumItem>,
    matchingTracks: List<TrackItem>,
    lyricsResult: LyricsResult,
    activeLyricLine: String?,
    userPlaylists: List<UserPlaylist>,
    likedTracks: List<TrackItem>,
    profiles: List<UserProfile>,
    activeProfile: UserProfile,
    followedArtists: List<FollowedArtist>,
    syncSnapshot: AuraSyncSnapshot,
    trendingArtists: List<TrendingArtistItem>,
    topWidgetCards: List<TopWidgetCardData>,
    availableWidgetsToAdd: List<TopWidgetType>,
    equalizerState: EqualizerState,
    releaseAlerts: List<ArtistReleaseAlert>,
    isRefreshingAlerts: Boolean,
    browseSelectedGenre: BrowseGenre?,
    browseGenreTracks: List<TrackItem>,
    isLoadingBrowseGenre: Boolean,
    browseNewReleases: List<AlbumItem>,
    spotifyStatus: SpotifyAuthStatus,
    spotifyPlaylists: List<SpotifyPlaylistSummary>,
    spotifyFeedback: String?,
    isBusySpotify: Boolean,
    discoveredCoreServers: List<DiscoveredCoreServer>,
    isBusyCore: Boolean,
    coreFeedback: String?,
    eclipseStatus: EclipseStatus,
    eclipseFeedback: String?,
    isBusyEclipse: Boolean,
    plexStatus: MediaServerStatus,
    jellyfinStatus: MediaServerStatus,
    embyStatus: MediaServerStatus,
    plexPin: PlexPinState?,
    mediaServerFeedback: String?,
    isBusyMediaServer: Boolean,
    discoveredAuraPlay: List<AuraPlayDevice>,
    auraPlayStatus: String?,
    auraPlayReceiverReady: Boolean,
    isAuraPlayConnected: Boolean,
    pendingSas: PendingSasPrompt?,
    isVlcAvailable: Boolean,
    onSearchQueryChange: (String) -> Unit,
    onSelectSearchArtist: (ArtistSummary) -> Unit,
    onOpenArtistByName: (String) -> Unit,
    onOpenArtistWithId: (String, String) -> Unit,
    onSelectHeroIndex: (Int) -> Unit,
    onSelectHomeRightPane: (HomeRightPane) -> Unit,
    onPinFavoritesSource: (id: String, title: String) -> Unit,
    onMoveQueueItem: (Int, Int) -> Unit,
    onPlayNextInQueue: (Int) -> Unit,
    onRemoveLocalQueueItem: (Int) -> Unit,
    onToggleQuickPlaylistPicker: () -> Unit,
    onToggleEqualizerPopover: () -> Unit,
    onToggleEqEnabled: (Boolean) -> Unit,
    onSelectEqPreset: (String) -> Unit,
    onSetEqPreamp: (Float) -> Unit,
    onSetEqBand: (Int, Float) -> Unit,
    onSaveEqPreset: (String) -> Unit,
    onDeleteEqPreset: (String) -> Unit,
    onResetEqFlat: () -> Unit,
    onRefreshAlerts: () -> Unit,
    onMarkAllAlertsRead: () -> Unit,
    onSelectBrowseGenre: (BrowseGenre?) -> Unit,
    onConnectSpotify: () -> Unit,
    onDisconnectSpotify: () -> Unit,
    onImportSpotifyPlaylist: (String, String) -> Unit,
    onImportSpotifyLiked: () -> Unit,
    onToggleQueuePanel: () -> Unit,
    onOpenRemotePlaySession: () -> Unit,
    onToggleFollowArtistItem: (FollowedArtist) -> Unit,
    onSwitchProfile: (String) -> Unit,
    onCreateProfile: (String, Int) -> Unit,
    onUpdateProfileName: (String) -> Unit,
    onSelectAvatar: (Int) -> Unit,
    onUploadCustomPhoto: () -> Unit,
    onClearCustomPhoto: () -> Unit,
    onDeleteProfile: (String) -> Unit,
    onSelectQuality: (PreferredAudioQuality) -> Unit,
    onSelectScreensaverIdle: (Int) -> Unit,
    onSelectScreensaverMode: (String) -> Unit = {},
    onSelectScreensaverWallpaper: (String) -> Unit = {},
    onSelectAlbum: (AlbumItem) -> Unit,
    onSelectRail: (RailSection) -> Unit,
    onSelectContext: (String) -> Unit,
    onCloseContext: (String) -> Unit,
    onClickTopWidget: (TopWidgetCardData) -> Unit,
    onDismissEphemeralCard: (String) -> Unit,
    onToggleEditWidgets: () -> Unit,
    onAddTopWidget: (TopWidgetType) -> Unit,
    onRemoveTopWidget: (TopWidgetType) -> Unit,
    onMoveTopWidget: (TopWidgetType, Int) -> Unit,
    onResetTopWidgets: () -> Unit,
    onHistoryBack: () -> Unit,
    onHistoryForward: () -> Unit,
    onToggleFollow: () -> Unit,
    onPlayTrack: (TrackItem) -> Unit,
    onPlayTrackFromQueue: (TrackItem, List<TrackItem>) -> Unit,
    onSelectPlaylist: (String) -> Unit,
    onCreatePlaylist: (String, String) -> Unit,
    onDeletePlaylist: (String) -> Unit,
    onAddCurrentTrackToPlaylist: (String) -> Unit,
    onRemoveTrackFromPlaylist: (String, String) -> Unit,
    onToggleScreensaver: () -> Unit,
    onDismissScreensaver: () -> Unit,
    onToggleLike: (String) -> Unit,
    onTogglePlay: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onSeek: (Float) -> Unit,
    onSeekToMs: (Long) -> Unit,
    onToggleSessionJoin: () -> Unit,
    onRemoveRemoteQueueItem: ((Int) -> Unit)?,
    onToggleOutputPicker: () -> Unit,
    onSelectOutput: (String) -> Unit,
    onToggleTvMode: () -> Unit,
    onDiscoverCore: () -> Unit,
    onActivateAuraGuard: (Boolean) -> Unit,
    onTailnetAction: (Boolean) -> Unit,
    onPairCore: (String, String) -> Unit,
    onSyncCore: () -> Unit,
    onUnpairCore: () -> Unit,
    isAdmin: Boolean = true,
    onCreateSystemBackup: () -> Unit = {},
    localHandoffApps: List<no.aura.connect.handoff.InstalledAuraApp> = emptyList(),
    pairedAuraPlayDevices: List<AuraPlayDevice> = emptyList(),
    onRefreshTransferSources: () -> Unit = {},
    onTransferFromApp: (String) -> Unit = {},
    onTransferFromDevice: (AuraPlayDevice) -> Unit = {},
    onTransferFromCore: () -> Unit = {},
    onForgetPairedDevice: (String) -> Unit = {},
    onSelectLanguage: (no.aura.connect.model.AuraLanguage) -> Unit = {},
    onSaveDeezerArl: (String) -> Unit,
    onClearDeezerArl: () -> Unit,
    onStartPlexPin: () -> Unit,
    onPollPlexPin: (Long) -> Unit,
    onConnectJellyfin: (String, String, String) -> Unit,
    onConnectEmby: (String, String, String) -> Unit,
    onDisconnectMediaServer: (MediaServerKind) -> Unit,
    onScanAuraPlay: () -> Unit,
    onPairAuraPlay: (AuraPlayDevice, String) -> Unit,
    onPairManualAuraPlay: (String, String) -> Unit,
    onSendPlaylistsToTv: () -> Unit,
    onSendArlToTv: () -> Unit,
    onConfirmSas: (Boolean) -> Unit,
    auraPlayPairingCode: String? = null,
    auraPlayLocalEndpoint: String? = null,
    onOpenAuraPlayPairing: () -> Unit = {},
    onCloseAuraPlayPairing: () -> Unit = {},
    volume: Float = 0.85f,
    isMuted: Boolean = false,
    onSetVolume: (Float) -> Unit = {},
    onToggleMute: () -> Unit = {},
    onOpenLocalFiles: () -> Unit,
    onOpenLocalFolder: () -> Unit = {},
    onOpenAbout: (highlightQualityInfo: Boolean) -> Unit = {},
    onOpenExternalUrl: (String) -> Unit = {},
    onPlayMusicVideo: (MusicVideoItem) -> Unit = {},
    screensaverWallpaperContent: (@Composable (ScreensaverWallpaper) -> Unit)? = null,
    forceTvRailExpanded: Boolean = false,
    onRegisterBackHandler: ((() -> Boolean) -> Unit) = {},
    modifier: Modifier = Modifier,
) {
    val topCardsFocus = remember { FocusRequester() }
    val contentFocus = remember { FocusRequester() }
    val dockPlayFocus = remember { FocusRequester() }
    val railFocus = remember { FocusRequester() }
    var railHasFocus by remember { mutableStateOf(false) }

    androidx.compose.runtime.SideEffect {
        onRegisterBackHandler {
            when {
                state.isScreensaverActive -> {
                    onDismissScreensaver()
                    true
                }
                state.historyBack.isNotEmpty() -> {
                    onHistoryBack()
                    true
                }
                state.activeRail != RailSection.HOME || state.activeContext.kind != ContextKind.HOME -> {
                    onSelectRail(RailSection.HOME)
                    true
                }
                !railHasFocus -> {
                    runCatching { railFocus.requestFocus() }
                    true
                }
                else -> false
            }
        }
    }
    val searchFieldFocus = remember { FocusRequester() }

    var isTextInputFocused by remember { mutableStateOf(false) }

    LaunchedEffect(state.isTvMode, state.activeContextId, state.activeRail) {
        if (state.isTvMode && state.activeRail != RailSection.SEARCH) {
            kotlinx.coroutines.delay(70L)
            runCatching { contentFocus.requestFocus() }
        }
    }

    val isOverlayRail =
        state.activeRail == RailSection.SEARCH ||
            state.activeRail == RailSection.BROWSE ||
            state.activeRail == RailSection.NOTIFICATIONS ||
            state.activeRail == RailSection.MUSIC_VIDEOS ||
            state.activeRail == RailSection.LYRICS ||
            state.activeRail == RailSection.FOLLOWING ||
            state.activeRail == RailSection.PROFILE ||
            state.activeRail == RailSection.AUDIO ||
            state.activeRail == RailSection.ABOUT

    val showHomeHero = !isOverlayRail && state.activeContext.kind == ContextKind.HOME
    val showArtistHero = !isOverlayRail && state.activeContext.kind == ContextKind.ARTIST
    val showFullBleedHero = showHomeHero || showArtistHero

    val safeHeroes = trendingArtists.ifEmpty { defaultFallbackTrendingArtists() }
    val activeHero = safeHeroes[state.activeHeroIndex.coerceIn(0, safeHeroes.lastIndex)]
    val showNowPlayingHero = showHomeHero &&
        (state.homeRightPane == HomeRightPane.QUEUE || state.homeRightPane == HomeRightPane.FAVORITES)
    val heroImageUrl = when {
        showNowPlayingHero -> state.playingArtistImageUrl.ifBlank { state.currentTrack.coverUrl }
        showHomeHero -> activeHero.imageUrl
        else -> state.artistImageUrl
    }
    val heroPalette = when {
        showNowPlayingHero -> state.currentTrack.artwork
        showHomeHero -> activeHero.artwork
        else -> state.artistArtwork
    }
    val heroContentDesc = when {
        showNowPlayingHero -> state.currentTrack.artist
        showHomeHero -> activeHero.name
        else -> state.artistName
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .auraBackdrop()
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val cmdOrCtrl = event.isMetaPressed || event.isCtrlPressed
                when {
                    cmdOrCtrl && event.key == Key.K -> {
                        onSelectRail(RailSection.SEARCH)
                        runCatching { searchFieldFocus.requestFocus() }
                        true
                    }
                    cmdOrCtrl && event.key == Key.O -> {
                        onOpenLocalFiles()
                        true
                    }
                    cmdOrCtrl && event.key == Key.T -> {
                        onToggleTvMode()
                        true
                    }
                    cmdOrCtrl && event.isShiftPressed && event.key == Key.S -> {
                        onToggleScreensaver()
                        true
                    }
                    event.key == Key.Escape -> {
                        when {
                            state.isScreensaverActive -> {
                                onDismissScreensaver()
                                true
                            }
                            state.isEditingWidgets -> {
                                onToggleEditWidgets()
                                true
                            }
                            state.showOutputPicker -> {
                                onToggleOutputPicker()
                                true
                            }
                            state.showQuickPlaylistPicker -> {
                                onToggleQuickPlaylistPicker()
                                true
                            }
                            state.showEqualizerPopover -> {
                                onToggleEqualizerPopover()
                                true
                            }
                            state.activeRail == RailSection.SEARCH -> {
                                if (searchQuery.isNotEmpty()) {
                                    onSearchQueryChange("")
                                } else {
                                    isTextInputFocused = false
                                    onSelectContext(state.activeContextId)
                                }
                                true
                            }
                            else -> false
                        }
                    }
                    !isTextInputFocused && event.key == Key.Spacebar -> {
                        onTogglePlay()
                        true
                    }
                    !isTextInputFocused && cmdOrCtrl && event.key == Key.DirectionLeft -> {
                        onPrevious()
                        true
                    }
                    !isTextInputFocused && cmdOrCtrl && event.key == Key.DirectionRight -> {
                        onNext()
                        true
                    }
                    !isTextInputFocused && event.isAltPressed && event.key == Key.DirectionLeft -> {
                        onHistoryBack()
                        true
                    }
                    !isTextInputFocused && event.isAltPressed && event.key == Key.DirectionRight -> {
                        onHistoryForward()
                        true
                    }
                    else -> false
                }
            },
    ) {
        // ---- Full-bleed alpha-masked Hero Portrait (Trending Home OR Artist Showcase) bleeding behind Rail & Top Context Cards ----
        if (showFullBleedHero) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .fillMaxWidth(0.56f)
                    .fillMaxHeight()
                    .padding(bottom = 82.dp),
            ) {
                AuraArtworkImage(
                    imageUrl = heroImageUrl,
                    palette = heroPalette,
                    contentDescription = heroContentDesc,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                        .drawWithContent {
                            drawContent()
                            // Calm, seamless horizontal fade into the dark forest-green right column
                            drawRect(
                                brush = Brush.horizontalGradient(
                                    colorStops = arrayOf(
                                        0.0f to Color.Black,
                                        0.48f to Color.Black,
                                        0.78f to Color.Black.copy(alpha = 0.24f),
                                        1.0f to Color.Transparent,
                                    )
                                ),
                                blendMode = BlendMode.DstIn,
                            )
                            // Soft vertical fade at very top edge and smoothly into the bottom dock
                            drawRect(
                                brush = Brush.verticalGradient(
                                    colorStops = arrayOf(
                                        0.0f to Color.Black.copy(alpha = 0.52f),
                                        0.10f to Color.Black,
                                        0.80f to Color.Black,
                                        1.0f to Color.Black.copy(alpha = 0.08f),
                                    )
                                ),
                                blendMode = BlendMode.DstIn,
                            )
                        },
                )
                // Gentle dark readability gradient behind left rail & hero typography
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.horizontalGradient(
                                colorStops = arrayOf(
                                    0.0f to AuraColors.BgBottom.copy(alpha = 0.56f),
                                    0.22f to AuraColors.BgBottom.copy(alpha = 0.24f),
                                    0.60f to Color.Transparent,
                                )
                            )
                        )
                )
            }
        }

        // TV Safe-Zone / Overscan margin wraps all interactive chrome (including bottom dock & timeline)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .then(
                    if (state.isTvMode) Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                    else Modifier
                ),
        ) {
            // Upper area: Left Rail (Zone 4) + Top Context Cards (Zone 1) + Dynamic Canvas (Zone 2)
            // On TV: rail overlays cleanly when expanded from 50.dp -> 192.dp so content never jumps/squeezes!
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(start = if (state.isTvMode) 50.dp else 68.dp),
                ) {
                    ContextHeaderRow(
                        cards = topWidgetCards,
                        availableWidgetsToAdd = availableWidgetsToAdd,
                        isEditingWidgets = state.isEditingWidgets,
                        isPlaying = state.isPlaying,
                        isTvMode = state.isTvMode,
                        canGoBack = state.historyBack.isNotEmpty(),
                        canGoForward = state.historyForward.isNotEmpty(),
                        onBack = onHistoryBack,
                        onForward = onHistoryForward,
                        onClickCard = onClickTopWidget,
                        onDismissEphemeral = onDismissEphemeralCard,
                        onToggleEditWidgets = onToggleEditWidgets,
                        onAddWidget = onAddTopWidget,
                        onRemoveWidget = onRemoveTopWidget,
                        onMoveWidget = onMoveTopWidget,
                        onResetWidgets = onResetTopWidgets,
                        topCardsFocusRequester = topCardsFocus,
                        contentFocusRequester = contentFocus,
                        railFocusRequester = railFocus,
                    )

                    // Zone 2: Dynamic Canvas
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                    ) {
                        when {
                            state.activeRail == RailSection.MUSIC_VIDEOS -> MusicVideosScreen(
                                videos = state.musicVideos,
                                isTvMode = state.isTvMode,
                                onPlayVideo = onPlayMusicVideo,
                                contentFocusRequester = contentFocus,
                                topCardsFocusRequester = topCardsFocus,
                                dockPlayFocusRequester = dockPlayFocus,
                                railFocusRequester = railFocus,
                            )

                            state.activeRail == RailSection.SEARCH -> SearchScreen(
                                query = searchQuery,
                                onQueryChange = onSearchQueryChange,
                                isSearchingRemote = isSearchingRemote,
                                matchingArtists = matchingArtists,
                                matchingAlbums = matchingAlbums,
                                matchingTracks = matchingTracks,
                                currentTrackId = state.currentTrackId,
                                isPlaying = state.isPlaying,
                                progress = state.progress,
                                onSelectArtist = onSelectSearchArtist,
                                onSelectAlbum = onSelectAlbum,
                                onPlayTrack = onPlayTrack,
                                onToggleLike = onToggleLike,
                                onTextInputFocusChanged = { isTextInputFocused = it },
                                searchFieldFocusRequester = searchFieldFocus,
                                topCardsFocusRequester = topCardsFocus,
                                dockPlayFocusRequester = dockPlayFocus,
                                railFocusRequester = railFocus,
                                isTvMode = state.isTvMode,
                            )

                            state.activeRail == RailSection.LYRICS -> LyricsScreen(
                                track = state.currentTrack,
                                audioFormatLabel = state.activeAudioFormatLabel,
                                isPlaying = state.isPlaying,
                                positionMs = state.positionMs,
                                lyricsResult = lyricsResult,
                                onSeekToMs = onSeekToMs,
                                contentFocusRequester = contentFocus,
                                topCardsFocusRequester = topCardsFocus,
                                dockPlayFocusRequester = dockPlayFocus,
                                railFocusRequester = railFocus,
                            )

                            state.activeRail == RailSection.BROWSE -> BrowseScreen(
                                selectedGenre = browseSelectedGenre,
                                genreTracks = browseGenreTracks,
                                isLoadingGenre = isLoadingBrowseGenre,
                                newReleases = browseNewReleases,
                                trendingTracks = state.trendingTracks.ifEmpty { state.chartsTracks },
                                chartsAlbums = state.chartsAlbums,
                                currentTrackId = state.currentTrackId,
                                isPlaying = state.isPlaying,
                                onSelectGenre = onSelectBrowseGenre,
                                onPlayTrack = onPlayTrackFromQueue,
                                onToggleLike = onToggleLike,
                                onOpenAlbum = onSelectAlbum,
                                onOpenArtist = onOpenArtistByName,
                                isTvMode = state.isTvMode,
                                contentFocusRequester = contentFocus,
                                railFocusRequester = railFocus,
                                topCardsFocusRequester = topCardsFocus,
                            )

                            state.activeRail == RailSection.NOTIFICATIONS -> NotificationsScreen(
                                alerts = releaseAlerts,
                                isRefreshing = isRefreshingAlerts,
                                followedCount = followedArtists.size,
                                onRefresh = onRefreshAlerts,
                                onMarkAllRead = onMarkAllAlertsRead,
                                onOpenRelease = { alert -> onSelectAlbum(alert.toAlbumItem()) },
                                onOpenArtist = onOpenArtistWithId,
                                isTvMode = state.isTvMode,
                                contentFocusRequester = contentFocus,
                                railFocusRequester = railFocus,
                                topCardsFocusRequester = topCardsFocus,
                            )

                            state.activeRail == RailSection.PROFILE -> ProfileScreen(
                                profiles = profiles,
                                activeProfile = activeProfile,
                                syncSnapshot = syncSnapshot,
                                isTvMode = state.isTvMode,
                                likedCount = likedTracks.size,
                                playlistCount = userPlaylists.size,
                                followedCount = followedArtists.size,
                                onSwitchProfile = onSwitchProfile,
                                onCreateProfile = onCreateProfile,
                                onUpdateProfileName = onUpdateProfileName,
                                onSelectAvatar = onSelectAvatar,
                                onUploadCustomPhoto = onUploadCustomPhoto,
                                onClearCustomPhoto = onClearCustomPhoto,
                                onDeleteProfile = onDeleteProfile,
                                onSelectQuality = onSelectQuality,
                                onSelectScreensaverIdle = onSelectScreensaverIdle,
                                onSelectScreensaverMode = onSelectScreensaverMode,
                                onSelectScreensaverWallpaper = onSelectScreensaverWallpaper,
                                equalizerState = equalizerState,
                                onToggleEqEnabled = onToggleEqEnabled,
                                onSelectEqPreset = onSelectEqPreset,
                                onSetEqPreamp = onSetEqPreamp,
                                onSetEqBand = onSetEqBand,
                                onSaveEqPreset = onSaveEqPreset,
                                onDeleteEqPreset = onDeleteEqPreset,
                                onResetEqFlat = onResetEqFlat,
                                onToggleTvMode = onToggleTvMode,
                                onSyncNow = onSyncCore,
                                onLaunchScreensaver = onToggleScreensaver,
                                onOpenAbout = onOpenAbout,
                                onOpenAuraCore = { onSelectRail(RailSection.AUDIO) },
                                contentFocusRequester = contentFocus,
                                railFocusRequester = railFocus,
                                topCardsFocusRequester = topCardsFocus,
                            )

                            state.activeRail == RailSection.ABOUT -> AboutScreen(
                                highlightQualityInfo = state.highlightAboutQualityInfo,
                                onOpenExternalUrl = onOpenExternalUrl,
                                onBackToSettings = { onSelectRail(RailSection.AUDIO) },
                                isTvMode = state.isTvMode,
                                contentFocusRequester = contentFocus,
                                railFocusRequester = railFocus,
                                topCardsFocusRequester = topCardsFocus,
                            )

                            state.activeRail == RailSection.FOLLOWING -> FollowingScreen(
                                followedArtists = followedArtists,
                                trendingArtists = safeHeroes,
                                onOpenArtist = onOpenArtistWithId,
                                onToggleFollow = onToggleFollowArtistItem,
                                isTvMode = state.isTvMode,
                                contentFocusRequester = contentFocus,
                                railFocusRequester = railFocus,
                                topCardsFocusRequester = topCardsFocus,
                            )

                            state.activeRail == RailSection.AUDIO || state.activeContext.kind == ContextKind.SERVER -> ServerDeviceScreen(
                                devices = state.outputDevices,
                                onSelectOutput = onSelectOutput,
                                contentFocusRequester = contentFocus,
                                topCardsFocusRequester = topCardsFocus,
                                dockPlayFocusRequester = dockPlayFocus,
                                railFocusRequester = railFocus,
                                auraCoreInfo = state.auraCoreInfo,
                                discoveredCoreServers = discoveredCoreServers,
                                isBusyCore = isBusyCore,
                                coreFeedback = coreFeedback,
                                onDiscoverCore = onDiscoverCore,
                                onActivateAuraGuard = onActivateAuraGuard,
                                onTailnetAction = onTailnetAction,
                                onPairCore = onPairCore,
                                syncSnapshot = syncSnapshot,
                                onSyncCore = onSyncCore,
                                onUnpairCore = onUnpairCore,
                                isAdmin = isAdmin,
                                onCreateSystemBackup = onCreateSystemBackup,
                                localHandoffApps = localHandoffApps,
                                pairedAuraPlayDevices = pairedAuraPlayDevices,
                                onRefreshTransferSources = onRefreshTransferSources,
                                onTransferFromApp = onTransferFromApp,
                                onTransferFromDevice = onTransferFromDevice,
                                onTransferFromCore = onTransferFromCore,
                                onForgetPairedDevice = onForgetPairedDevice,
                                onSelectLanguage = onSelectLanguage,
                                eclipseStatus = eclipseStatus,
                                eclipseFeedback = eclipseFeedback,
                                isBusyEclipse = isBusyEclipse,
                                onSaveDeezerArl = onSaveDeezerArl,
                                onClearDeezerArl = onClearDeezerArl,
                                plexStatus = plexStatus,
                                jellyfinStatus = jellyfinStatus,
                                embyStatus = embyStatus,
                                plexPin = plexPin,
                                mediaServerFeedback = mediaServerFeedback,
                                isBusyMediaServer = isBusyMediaServer,
                                onStartPlexPin = onStartPlexPin,
                                onPollPlexPin = onPollPlexPin,
                                onConnectJellyfin = onConnectJellyfin,
                                onConnectEmby = onConnectEmby,
                                onDisconnectMediaServer = onDisconnectMediaServer,
                                discoveredAuraPlay = discoveredAuraPlay,
                                auraPlayStatus = auraPlayStatus,
                                auraPlayReceiverReady = auraPlayReceiverReady,
                                isAuraPlayConnected = isAuraPlayConnected,
                                pendingSas = pendingSas,
                                onScanAuraPlay = onScanAuraPlay,
                                onPairAuraPlay = onPairAuraPlay,
                                onPairManualAuraPlay = onPairManualAuraPlay,
                                onSendPlaylistsToTv = onSendPlaylistsToTv,
                                onSendArlToTv = onSendArlToTv,
                                onConfirmSas = onConfirmSas,
                                auraPlayPairingCode = auraPlayPairingCode,
                                auraPlayLocalEndpoint = auraPlayLocalEndpoint,
                                onOpenAuraPlayPairing = onOpenAuraPlayPairing,
                                onCloseAuraPlayPairing = onCloseAuraPlayPairing,
                                localTracksCount = state.localTracks.size,
                                isVlcAvailable = isVlcAvailable,
                                isTvMode = state.isTvMode,
                                onToggleTvMode = onToggleTvMode,
                                screensaverIdleMinutes = activeProfile.screensaverIdleMinutes,
                                screensaverMode = activeProfile.screensaverMode,
                                selectedScreensaverId = activeProfile.selectedScreensaverId,
                                onSelectScreensaverIdle = onSelectScreensaverIdle,
                                onSelectScreensaverMode = onSelectScreensaverMode,
                                onSelectScreensaverWallpaper = onSelectScreensaverWallpaper,
                                onLaunchScreensaver = onToggleScreensaver,
                                onOpenLocalFiles = onOpenLocalFiles,
                                onOpenLocalFolder = onOpenLocalFolder,
                                onTextInputFocusChanged = { isTextInputFocused = it },
                            )

                            state.activeContext.kind == ContextKind.HOME -> HomeTrendingScreen(
                                state = state,
                                trendingArtists = safeHeroes,
                                activeHeroIndex = state.activeHeroIndex,
                                followedArtists = followedArtists,
                                userPlaylists = userPlaylists,
                                likedTracks = likedTracks,
                                onSelectHeroIndex = onSelectHeroIndex,
                                onSelectRightPane = onSelectHomeRightPane,
                                onPinFavoritesSource = onPinFavoritesSource,
                                onMoveQueueItem = onMoveQueueItem,
                                onPlayNextInQueue = onPlayNextInQueue,
                                onRemoveQueueItem = onRemoveLocalQueueItem,
                                onToggleShuffle = onToggleShuffle,
                                onTogglePlay = onTogglePlay,
                                onOpenArtist = onOpenArtistWithId,
                                onToggleFollowArtist = onToggleFollowArtistItem,
                                onOpenFollowingView = { onSelectRail(RailSection.FOLLOWING) },
                                onPlayTrack = onPlayTrackFromQueue,
                                onToggleLike = onToggleLike,
                                onOpenAlbum = onSelectAlbum,
                                contentFocusRequester = contentFocus,
                                topCardsFocusRequester = topCardsFocus,
                                dockPlayFocusRequester = dockPlayFocus,
                                railFocusRequester = railFocus,
                            )

                            state.activeContext.kind == ContextKind.ARTIST -> ArtistShowcaseScreen(
                                artistName = state.artistName,
                                audioSpec = state.activeAudioFormatLabel.ifBlank { state.artistAudioSpec },
                                isFollowing = state.isFollowingArtist,
                                newRelease = state.newRelease,
                                popularTracks = state.popularTracks,
                                albums = state.albums,
                                currentTrackId = state.currentTrackId,
                                isPlaying = state.isPlaying,
                                onToggleFollow = onToggleFollow,
                                onPlayTrack = onPlayTrack,
                                onToggleLike = onToggleLike,
                                onSelectAlbum = onSelectAlbum,
                                contentFocusRequester = contentFocus,
                                topCardsFocusRequester = topCardsFocus,
                                dockPlayFocusRequester = dockPlayFocus,
                                railFocusRequester = railFocus,
                                artistImageUrl = state.artistImageUrl,
                                artistArtwork = state.artistArtwork,
                            )

                            state.activeContext.kind == ContextKind.QUEUE -> SessionQueueScreen(
                                eyebrow = "${t("Playback Queue").uppercase()} • ${state.activeSourceTitle.uppercase()}",
                                title = t("Up Next"),
                                description = t("Jump directly to any track in your queue or toggle shuffle."),
                                isLiveSession = false,
                                statusLabel = "${state.activeQueueTracks.size} ${t("tracks").uppercase()}",
                                actionLabel = if (state.isShuffle) t("Shuffle ON") else t("Shuffle"),
                                listeners = emptyList(),
                                tracks = state.activeQueueTracks,
                                currentTrackId = state.currentTrackId,
                                isPlaying = state.isPlaying,
                                progress = state.progress,
                                onPrimaryAction = onToggleShuffle,
                                onPlayTrack = { tr -> onPlayTrackFromQueue(tr, state.activeQueueTracks) },
                                onToggleLike = onToggleLike,
                                contentFocusRequester = contentFocus,
                                topCardsFocusRequester = topCardsFocus,
                                dockPlayFocusRequester = dockPlayFocus,
                                railFocusRequester = railFocus,
                                onClickArtist = onOpenArtistByName,
                            )

                            state.activeContext.kind == ContextKind.SESSION -> SessionQueueScreen(
                                eyebrow = state.sessionHost,
                                title = state.sessionTitle,
                                description = state.sessionDescription,
                                isLiveSession = true,
                                statusLabel = state.sessionStatus,
                                actionLabel = if (state.sessionJoined) t("Disconnect TV") else t("Cast Queue to TV"),
                                listeners = state.sessionListeners,
                                tracks = state.sessionTracks,
                                currentTrackId = state.currentTrackId,
                                isPlaying = state.isPlaying,
                                progress = state.progress,
                                onPrimaryAction = onToggleSessionJoin,
                                onPlayTrack = onPlayTrack,
                                onToggleLike = onToggleLike,
                                contentFocusRequester = contentFocus,
                                topCardsFocusRequester = topCardsFocus,
                                dockPlayFocusRequester = dockPlayFocus,
                                railFocusRequester = railFocus,
                                onClickArtist = onOpenArtistByName,
                                onRemoveFromQueue = onRemoveRemoteQueueItem,
                            )

                            state.activeContext.kind == ContextKind.CHARTS -> SessionQueueScreen(
                                eyebrow = t("Top Charts").uppercase(),
                                title = t("Top Songs"),
                                description = if (eclipseStatus.connected) {
                                    t("Full-length playback via Deezer & Eclipse.")
                                } else {
                                    t("Top songs — connect Deezer ARL (Eclipse) for full-length playback.")
                                },
                                isLiveSession = false,
                                statusLabel = "${state.chartsTracks.size} ${t("tracks").uppercase()} • ITUNES / DEEZER",
                                actionLabel = t("Play All"),
                                listeners = emptyList(),
                                tracks = state.chartsTracks,
                                currentTrackId = state.currentTrackId,
                                isPlaying = state.isPlaying,
                                progress = state.progress,
                                onPrimaryAction = { state.chartsTracks.firstOrNull()?.let(onPlayTrack) },
                                onPlayTrack = onPlayTrack,
                                onToggleLike = onToggleLike,
                                contentFocusRequester = contentFocus,
                                topCardsFocusRequester = topCardsFocus,
                                dockPlayFocusRequester = dockPlayFocus,
                                railFocusRequester = railFocus,
                                onClickArtist = onOpenArtistByName,
                            )

                            state.activeContext.kind == ContextKind.ALBUM -> SessionQueueScreen(
                                eyebrow = "${t("Album").uppercase()} • ${state.openAlbumArtist.uppercase()}",
                                title = state.openAlbumTitle.ifBlank { t("Album") },
                                description = "${t("Tracks")} — ${state.openAlbumArtist}.",
                                isLiveSession = false,
                                statusLabel = "${state.openAlbumTracks.size} ${t("tracks").uppercase()}",
                                actionLabel = t("Play All"),
                                listeners = emptyList(),
                                tracks = state.openAlbumTracks,
                                currentTrackId = state.currentTrackId,
                                isPlaying = state.isPlaying,
                                progress = state.progress,
                                onPrimaryAction = { state.openAlbumTracks.firstOrNull()?.let(onPlayTrack) },
                                onPlayTrack = onPlayTrack,
                                onToggleLike = onToggleLike,
                                contentFocusRequester = contentFocus,
                                topCardsFocusRequester = topCardsFocus,
                                dockPlayFocusRequester = dockPlayFocus,
                                railFocusRequester = railFocus,
                                onClickArtist = onOpenArtistByName,
                            )

                            state.activeContext.kind == ContextKind.PLAYLIST -> PlaylistsScreen(
                                selectedPlaylistId = state.selectedPlaylistId,
                                userPlaylists = userPlaylists,
                                likedTracks = likedTracks,
                                libraryTracks = (state.libraryTracks + state.mediaServerTracks + state.localTracks)
                                    .distinctBy { it.id }
                                    .ifEmpty { state.playlistTracks },
                                currentTrack = state.currentTrack,
                                currentTrackId = state.currentTrackId,
                                isPlaying = state.isPlaying,
                                progress = state.progress,
                                onSelectPlaylist = onSelectPlaylist,
                                onCreatePlaylist = onCreatePlaylist,
                                onDeletePlaylist = onDeletePlaylist,
                                onAddCurrentTrackToPlaylist = onAddCurrentTrackToPlaylist,
                                onRemoveTrackFromPlaylist = onRemoveTrackFromPlaylist,
                                onPlayTrack = onPlayTrackFromQueue,
                                onToggleLike = onToggleLike,
                                onClickArtist = onOpenArtistByName,
                                onTextInputFocusChanged = { isTextInputFocused = it },
                                spotifyStatus = spotifyStatus,
                                spotifyPlaylists = spotifyPlaylists,
                                spotifyFeedback = spotifyFeedback,
                                isBusySpotify = isBusySpotify,
                                onConnectSpotify = onConnectSpotify,
                                onDisconnectSpotify = onDisconnectSpotify,
                                onImportSpotifyPlaylist = onImportSpotifyPlaylist,
                                onImportSpotifyLiked = onImportSpotifyLiked,
                                onOpenLocalFiles = onOpenLocalFiles,
                                onOpenLocalFolder = onOpenLocalFolder,
                                contentFocusRequester = contentFocus,
                                topCardsFocusRequester = topCardsFocus,
                                dockPlayFocusRequester = dockPlayFocus,
                                railFocusRequester = railFocus,
                            )

                            else -> Unit
                        }
                    }
                }

                // Zone 4: Left Rail overlays cleanly on top when expanded on TV (56.dp -> 200.dp)
                AuraNavigationRail(
                    activeSection = state.activeRail,
                    activeProfile = activeProfile,
                    onSelectSection = onSelectRail,
                    railFocusRequester = railFocus,
                    contentFocusRequester = contentFocus,
                    dockPlayFocusRequester = dockPlayFocus,
                    isTvMode = state.isTvMode,
                    hasMusicVideos = state.musicVideos.isNotEmpty(),
                    unreadNotificationsCount = releaseAlerts.count { it.isUnread },
                    isScreensaverActive = state.isScreensaverActive,
                    onToggleScreensaver = onToggleScreensaver,
                    onExpandedChanged = { railHasFocus = it },
                    forceExpandedForPreview = forceTvRailExpanded,
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .zIndex(20f),
                )
            }

            // Zone 3: Persistent Bottom Dock (anchored seamlessly flush to bottom edge / TV safe-zone)
            PlayerBottomBar(
                track = state.currentTrack,
                isPlaying = state.isPlaying,
                progress = state.progress,
                isShuffle = state.isShuffle,
                repeatMode = state.repeatMode,
                activeOutput = state.activeOutput,
                isTvMode = state.isTvMode,
                onTogglePlay = onTogglePlay,
                onPrevious = onPrevious,
                onNext = onNext,
                onToggleShuffle = onToggleShuffle,
                onCycleRepeat = onCycleRepeat,
                onSeek = onSeek,
                onToggleOutputPicker = onToggleOutputPicker,
                onToggleTvMode = onToggleTvMode,
                dockPlayFocusRequester = dockPlayFocus,
                contentFocusRequester = contentFocus,
                positionMs = state.positionMs,
                durationMs = state.durationMs,
                audioFormatLabel = state.activeAudioFormatLabel,
                onToggleLikeCurrent = { onToggleLike(state.currentTrack.id) },
                onToggleEqualizer = onToggleEqualizerPopover,
                isEqualizerActive = equalizerState.enabled,
                isEqualizerOpen = state.showEqualizerPopover,
                onToggleQuickPlaylistPicker = onToggleQuickPlaylistPicker,
                isPlaylistPickerOpen = state.showQuickPlaylistPicker,
                onToggleQueuePanel = onToggleQueuePanel,
                isQueueOpen = (!isOverlayRail && state.activeContext.kind == ContextKind.HOME && state.homeRightPane == HomeRightPane.QUEUE) ||
                    (!isOverlayRail && state.activeContext.kind == ContextKind.QUEUE),
                volume = volume,
                isMuted = isMuted,
                onSetVolume = onSetVolume,
                onToggleMute = onToggleMute,
                onClickArtist = onOpenArtistByName,
            )
        }

        AnimatedVisibility(
            visible = !state.playbackNotice.isNullOrBlank(),
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(start = 86.dp, bottom = 92.dp),
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(AuraColors.CardSurface)
                    .border(1.dp, AuraColors.AccentBorder, RoundedCornerShape(8.dp))
                    .padding(horizontal = 14.dp, vertical = 8.dp),
            ) {
                Text(
                    text = state.playbackNotice.orEmpty(),
                    color = AuraColors.TextPrimary,
                    fontSize = 12.sp,
                )
            }
        }

        AnimatedVisibility(
            visible = state.showEqualizerPopover,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 20.dp, bottom = 92.dp)
                .width(560.dp),
        ) {
            EqualizerPanel(
                state = equalizerState,
                onToggleEnabled = onToggleEqEnabled,
                onSelectPreset = onSelectEqPreset,
                onSetPreamp = onSetEqPreamp,
                onSetBand = onSetEqBand,
                onSaveCustomPreset = onSaveEqPreset,
                onDeleteCustomPreset = onDeleteEqPreset,
                onResetFlat = onResetEqFlat,
                compact = true,
                onClose = onToggleEqualizerPopover,
            )
        }

        AnimatedVisibility(
            visible = state.showQuickPlaylistPicker,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 96.dp, bottom = 92.dp),
        ) {
            QuickPlaylistPopover(
                trackTitle = state.currentTrack.title,
                playlists = userPlaylists,
                onSelectPlaylist = { plId ->
                    onAddCurrentTrackToPlaylist(plId)
                    onToggleQuickPlaylistPicker()
                },
                onOpenAllPlaylists = {
                    onToggleQuickPlaylistPicker()
                    onSelectRail(RailSection.PLAYLISTS)
                },
            )
        }

        AnimatedVisibility(
            visible = state.showOutputPicker,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 20.dp, bottom = 92.dp),
        ) {
            OutputDevicePopover(
                devices = state.outputDevices,
                discoveredAuraPlay = discoveredAuraPlay,
                auraPlayStatus = auraPlayStatus,
                onSelect = onSelectOutput,
                onScan = onScanAuraPlay,
                onPairDiscovered = { dev ->
                    onToggleOutputPicker()
                    onPairAuraPlay(dev, "")
                },
                onOpenRemotePlay = {
                    onToggleOutputPicker()
                    onOpenRemotePlaySession()
                },
                onOpenSettings = {
                    onToggleOutputPicker()
                    onSelectRail(RailSection.AUDIO)
                },
            )
        }

        // Global AuraPlay / AuraConnect SAS pairing approval modal (visible on ANY screen, auto-focused for TV D-pad!)
        if (pendingSas != null) {
            val approveFocus = remember { FocusRequester() }
            LaunchedEffect(pendingSas.sasCode, pendingSas.deviceName) {
                kotlinx.coroutines.delay(60L)
                runCatching { approveFocus.requestFocus() }
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(50f)
                    .background(Color.Black.copy(alpha = 0.74f))
                    .clickable(enabled = false) {},
                contentAlignment = Alignment.Center,
            ) {
                val modalShape = RoundedCornerShape(18.dp)
                Column(
                    modifier = Modifier
                        .width(440.dp)
                        .clip(modalShape)
                        .background(AuraColors.CardSurface)
                        .border(2.dp, AuraColors.Accent, modalShape)
                        .padding(26.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Text(
                        text = if (pendingSas.isIncoming) t("AURAPLAY • INCOMING PAIRING") else t("AURAPLAY • CONFIRM CODE"),
                        color = AuraColors.Accent,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.2.sp,
                    )
                    Text(
                        text = if (pendingSas.isIncoming) {
                            "${pendingSas.deviceName} — ${t("wants to connect to AuraAmp")}"
                        } else {
                            "${pendingSas.deviceName} — ${t("Confirm pairing code")}"
                        },
                        color = AuraColors.TextPrimary,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color.Black.copy(alpha = 0.35f))
                            .border(1.5.dp, AuraColors.AccentBorder, RoundedCornerShape(12.dp))
                            .padding(horizontal = 28.dp, vertical = 14.dp),
                    ) {
                        Text(
                            text = pendingSas.sasCode,
                            color = Color.White,
                            fontSize = 40.sp,
                            fontWeight = FontWeight.Black,
                            letterSpacing = 6.sp,
                        )
                    }
                    Text(
                        text = t("Verify that this code matches the other device, then press Approve."),
                        color = AuraColors.TextSecondary,
                        fontSize = 12.5.sp,
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val btnShape = RoundedCornerShape(99.dp)
                        Box(
                            modifier = Modifier
                                .auraTvFocusable(
                                    isTvMode = state.isTvMode,
                                    shape = btnShape,
                                    focusScale = 1.07f,
                                    onClick = { onConfirmSas(false) },
                                )
                                .background(Color.White.copy(alpha = 0.12f), btnShape)
                                .border(1.dp, AuraColors.Hairline, btnShape)
                                .padding(horizontal = 22.dp, vertical = 11.dp),
                        ) {
                            Text(t("Reject"), color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                        }
                        Box(
                            modifier = Modifier
                                .auraTvFocusable(
                                    isTvMode = state.isTvMode,
                                    shape = btnShape,
                                    focusRequester = approveFocus,
                                    focusScale = 1.08f,
                                    focusTintAlpha = 0f,
                                    focusBorderColor = Color.White,
                                    onClick = { onConfirmSas(true) },
                                )
                                .background(AuraColors.Accent, btnShape)
                                .padding(horizontal = 26.dp, vertical = 11.dp),
                        ) {
                            Text(t("Approve"), color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }

        // Full-window Ambient Screensaver Mode overlay (with live MP4 wallpaper support)
        var selectedWallpaper by remember {
            mutableStateOf(ScreensaverWallpaper.fromId(activeProfile.selectedScreensaverId))
        }
        LaunchedEffect(state.isScreensaverActive, activeProfile.screensaverMode, activeProfile.selectedScreensaverId) {
            if (state.isScreensaverActive) {
                selectedWallpaper = when (ScreensaverSelectionMode.fromId(activeProfile.screensaverMode)) {
                    ScreensaverSelectionMode.RANDOM -> ScreensaverWallpaper.entries.random()
                    ScreensaverSelectionMode.SELECTED,
                    ScreensaverSelectionMode.PHOTO_SLIDESHOW -> ScreensaverWallpaper.fromId(activeProfile.selectedScreensaverId)
                }
            }
        }
        AnimatedVisibility(
            visible = state.isScreensaverActive,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize(),
        ) {
            ScreensaverOverlay(
                track = state.currentTrack,
                audioFormatLabel = state.activeAudioFormatLabel,
                activeLyricLine = activeLyricLine,
                isPlaying = state.isPlaying,
                progress = state.progress,
                positionMs = state.positionMs,
                durationMs = state.durationMs,
                onTogglePlay = onTogglePlay,
                onPrevious = onPrevious,
                onNext = onNext,
                onDismiss = onDismissScreensaver,
                selectedWallpaper = selectedWallpaper,
                onCycleWallpaper = {
                    val nextWp = selectedWallpaper.next()
                    selectedWallpaper = nextWp
                    if (ScreensaverSelectionMode.fromId(activeProfile.screensaverMode) == ScreensaverSelectionMode.SELECTED) {
                        onSelectScreensaverWallpaper(nextWp.id)
                    }
                },
                wallpaperBackground = screensaverWallpaperContent,
                isTvMode = state.isTvMode,
            )
        }
    }
}

@Composable
private fun QuickPlaylistPopover(
    trackTitle: String,
    playlists: List<UserPlaylist>,
    onSelectPlaylist: (String) -> Unit,
    onOpenAllPlaylists: () -> Unit,
) {
    val shape = RoundedCornerShape(12.dp)
    Column(
        modifier = Modifier
            .width(280.dp)
            .clip(shape)
            .background(AuraColors.CardSurface)
            .border(1.dp, AuraColors.AccentBorder, shape)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = t("Add to Playlist").uppercase(),
            color = AuraColors.Accent,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.9.sp,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
        Text(
            text = trackTitle,
            color = AuraColors.TextSecondary,
            fontSize = 11.5.sp,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 6.dp),
        )
        if (playlists.isEmpty()) {
            Text(
                text = t("No custom playlists yet."),
                color = AuraColors.TextMuted,
                fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
            )
        } else {
            playlists.take(6).forEach { pl ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(AuraColors.CardSurfaceSubtle)
                        .clickable { onSelectPlaylist(pl.id) }
                        .padding(horizontal = 10.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = pl.name,
                        color = AuraColors.TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "${pl.tracks.size} ${t("tracks")}",
                        color = AuraColors.TextSecondary,
                        fontSize = 11.sp,
                    )
                }
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(AuraColors.AccentTint)
                .clickable(onClick = onOpenAllPlaylists)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = t("Open All Playlists"),
                color = AuraColors.Accent,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

@Composable
private fun OutputDevicePopover(
    devices: List<OutputDevice>,
    discoveredAuraPlay: List<AuraPlayDevice>,
    auraPlayStatus: String?,
    onSelect: (String) -> Unit,
    onScan: () -> Unit,
    onPairDiscovered: (AuraPlayDevice) -> Unit,
    onOpenRemotePlay: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val shape = RoundedCornerShape(12.dp)
    val unpaired = discoveredAuraPlay.filter { !it.isPaired }
    Column(
        modifier = Modifier
            .width(340.dp)
            .clip(shape)
            .background(AuraColors.CardSurface)
            .border(1.dp, AuraColors.AccentBorder, shape)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "${t("Playing On").uppercase()} • AURAPLAY v2",
                color = AuraColors.TextSecondary,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.9.sp,
            )
            Text(
                text = t("Scan"),
                color = AuraColors.Accent,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .clickable(onClick = onScan)
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
        devices.forEach { device ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (device.active) AuraColors.AccentTint else AuraColors.CardSurfaceSubtle)
                    .clickable { onSelect(device.id) }
                    .padding(horizontal = 10.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = if (device.isRemoteAuraPlay) Icons.Rounded.Tv else Icons.Rounded.Speaker,
                    contentDescription = null,
                    tint = if (device.active) AuraColors.Accent else AuraColors.TextSecondary,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = device.name,
                        color = if (device.active) AuraColors.Accent else AuraColors.TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "${device.transport} • ${device.spec}",
                        color = AuraColors.TextSecondary,
                        fontSize = 11.sp,
                    )
                }
                if (device.active) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        tint = AuraColors.Accent,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }

        if (unpaired.isNotEmpty()) {
            Text(
                text = t("DISCOVERED ON LOCAL NETWORK"),
                color = AuraColors.TextSecondary,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.8.sp,
                modifier = Modifier.padding(start = 6.dp, top = 4.dp),
            )
            unpaired.take(4).forEach { dev ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(AuraColors.CardSurfaceSubtle)
                        .clickable { onPairDiscovered(dev) }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Tv,
                        contentDescription = null,
                        tint = AuraColors.Accent,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = dev.name,
                            color = AuraColors.TextPrimary,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "${dev.host}:${dev.port}",
                            color = AuraColors.TextSecondary,
                            fontSize = 10.5.sp,
                        )
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(99.dp))
                            .background(AuraColors.Accent)
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        Text(t("Connect"), color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        if (!auraPlayStatus.isNullOrBlank()) {
            Text(
                text = auraPlayStatus,
                color = AuraColors.TextSecondary,
                fontSize = 11.sp,
                modifier = Modifier.padding(horizontal = 6.dp),
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color.White.copy(alpha = 0.08f))
                    .clickable(onClick = onOpenSettings)
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "Par med IP / kode",
                    color = Color.White,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(8.dp))
                    .background(AuraColors.AccentTint)
                    .clickable(onClick = onOpenRemotePlay)
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "RemotePlay-kø →",
                    color = AuraColors.Accent,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}
