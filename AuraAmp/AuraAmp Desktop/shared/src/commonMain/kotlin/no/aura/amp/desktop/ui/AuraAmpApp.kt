package no.aura.amp.desktop.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import no.aura.amp.desktop.audio.AudioEngine
import no.aura.amp.desktop.audio.EqualizerStore
import no.aura.amp.desktop.audio.InMemoryEqualizerStore
import no.aura.amp.desktop.audio.PlaybackStatus
import no.aura.amp.desktop.audio.StaticAudioEngine
import no.aura.amp.desktop.core.CompanionShelf
import no.aura.amp.desktop.core.CompanionTrack
import no.aura.amp.desktop.core.nextCompanionTracks
import no.aura.amp.desktop.core.ArtistReleaseAlert
import no.aura.amp.desktop.core.AuraCoreLibraryData
import no.aura.amp.desktop.core.AuraCoreRepository
import no.aura.amp.desktop.core.AuraPlayGateway
import no.aura.amp.desktop.core.BrowseGenre
import no.aura.amp.desktop.core.CatalogGateway
import no.aura.amp.desktop.core.CatalogSearchResults
import no.aura.amp.desktop.core.DiscoveredCoreServer
import no.aura.amp.desktop.core.EditableTrackMetadata
import no.aura.amp.desktop.core.FollowedArtist
import no.aura.amp.desktop.core.InMemoryPlaylistStore
import no.aura.amp.desktop.core.InMemoryTopWidgetStore
import no.aura.amp.desktop.core.InMemoryUserProfileStore
import no.aura.amp.desktop.core.LocalAuraPlaybackBridge
import no.aura.amp.desktop.core.LocalMetadataStore
import no.aura.amp.desktop.core.LyricsFetcher
import no.aura.amp.desktop.core.LyricsResult
import no.aura.amp.desktop.core.MediaServerKind
import no.aura.amp.desktop.core.MediaServersGateway
import no.aura.amp.desktop.core.MusicVideoItem
import no.aura.amp.desktop.core.NoOpAuraCoreRepository
import no.aura.amp.desktop.core.NoOpAuraPlayGateway
import no.aura.amp.desktop.core.NoOpCatalogGateway
import no.aura.amp.desktop.core.NoOpLyricsFetcher
import no.aura.amp.desktop.core.NoOpMediaServersGateway
import no.aura.amp.desktop.core.NoOpSpotifyImportGateway
import no.aura.amp.desktop.core.PlaylistStore
import no.aura.amp.desktop.core.PlexPinState
import no.aura.amp.desktop.core.SpotifyImportGateway
import no.aura.amp.desktop.core.TopWidgetStore
import no.aura.amp.desktop.core.TopWidgetType
import no.aura.amp.desktop.core.UserPlaylist
import no.aura.amp.desktop.core.UserProfileStore
import no.aura.amp.desktop.i18n.t
import no.aura.amp.desktop.ui.components.AuraTrackContextActions
import no.aura.amp.desktop.ui.components.LocalAuraTrackContextActions
import no.aura.amp.desktop.ui.components.LocalMetadataEditorDialog
import no.aura.amp.desktop.ui.components.ScreensaverWallpaper
import no.aura.amp.desktop.ui.components.TopWidgetCardData
import no.aura.amp.desktop.ui.screens.PLAYLIST_LIBRARY
import no.aura.amp.desktop.ui.screens.PLAYLIST_LIKED
import no.aura.amp.desktop.ui.screens.defaultFallbackTrendingArtists
import no.aura.amp.desktop.model.AlbumItem
import no.aura.amp.desktop.model.ArtistSummary
import no.aura.amp.desktop.model.AuraDesktopState
import no.aura.amp.desktop.model.ContextCardModel
import no.aura.amp.desktop.model.ContextKind
import no.aura.amp.desktop.model.HomeRightPane
import no.aura.amp.desktop.model.ListenerAvatar
import no.aura.amp.desktop.model.OutputDevice
import no.aura.amp.desktop.model.RailSection
import no.aura.amp.desktop.model.RepeatMode
import no.aura.amp.desktop.model.TrackItem
import no.aura.amp.desktop.model.paletteForKey
import no.aura.amp.desktop.theme.AuraAmpDesktopTheme
import no.aura.amp.desktop.theme.AuraColors
import no.aura.amp.desktop.ui.components.ConfigureAuraImageLoader
import no.aura.connect.model.AuraProfile
import no.aura.connect.model.AuraSnapshot
import no.aura.connect.model.CoreBundle
import no.aura.connect.model.GlobalPreferences
import no.aura.connect.model.ProfileCredentials
import no.aura.connect.model.ProfileRole
import no.aura.connect.modules.bundles.AuraAmpBundle
import no.aura.connect.modules.sync.AuraSyncModule
import no.aura.connect.util.currentTimeMillis

/**
 * Shared root composable for AuraAmp Desktop & TV.
 *
 * Connects:
 *  - Real [AudioEngine] (libVLC on Desktop) — zero simulated timers
 *  - Deezer API + Eclipse ARL full-length streams + iTunes Norway Top Charts ([CatalogGateway])
 *  - AuraMusic Library / AuraCore with TLS-pinned HTTPS ([AuraCoreRepository])
 *  - Media Servers: Plex, Jellyfin, Emby ([MediaServersGateway])
 *  - AuraPlay v2 casting & RemotePlay session ([AuraPlayGateway])
 */
@Composable
fun AuraAmpApp(
    initialState: AuraDesktopState = AuraDesktopState(),
    audioEngine: AudioEngine? = null,
    auraCore: AuraCoreRepository = NoOpAuraCoreRepository,
    auraPlay: AuraPlayGateway = NoOpAuraPlayGateway,
    catalog: CatalogGateway = NoOpCatalogGateway,
    mediaServers: MediaServersGateway = NoOpMediaServersGateway,
    playlistStore: PlaylistStore = remember { InMemoryPlaylistStore() },
    userProfileStore: UserProfileStore = remember { InMemoryUserProfileStore() },
    topWidgetStore: TopWidgetStore = remember { InMemoryTopWidgetStore() },
    equalizerStore: EqualizerStore = remember { InMemoryEqualizerStore() },
    spotifyImport: SpotifyImportGateway = NoOpSpotifyImportGateway,
    lyricsFetcher: LyricsFetcher = NoOpLyricsFetcher,
    initialReleaseAlerts: List<ArtistReleaseAlert> = emptyList(),
    initialBrowseNewReleases: List<AlbumItem> = emptyList(),
    onPickLocalAudioFiles: (suspend () -> List<TrackItem>)? = null,
    onPickLocalAudioFolder: (suspend () -> List<TrackItem>)? = null,
    onPickProfilePhotoBase64: (suspend () -> String?)? = null,
    onOpenExternalUrl: (String) -> Unit = {},
    onPlayMusicVideo: ((MusicVideoItem) -> Unit)? = null,
    screensaverWallpaperContent: (@Composable (ScreensaverWallpaper) -> Unit)? = null,
    forceTvRailExpanded: Boolean = false,
    onRegisterBackHandler: ((() -> Boolean) -> Unit) = {},
    modifier: Modifier = Modifier,
    onCompanionShelf: ((CompanionShelf) -> Unit)? = null,
) {
    ConfigureAuraImageLoader()

    val scope = rememberCoroutineScope()
    val engine = remember(audioEngine, initialState) {
        audioEngine ?: StaticAudioEngine(
            initialTrack = initialState.currentTrack,
            initialQueue = initialState.allTracks,
            initialPositionMs = (initialState.currentTrack.durationSec * 1000L * initialState.progress.coerceIn(0f, 1f)).toLong(),
            initialDurationMs = initialState.currentTrack.durationSec * 1000L,
            initialStatus = if (initialState.isPlaying) PlaybackStatus.PLAYING else PlaybackStatus.PAUSED,
            initialRepeatMode = initialState.repeatMode,
            initialShuffle = initialState.isShuffle,
        )
    }

    var state by remember { mutableStateOf(initialState) }
    var searchQuery by remember { mutableStateOf("") }
    var remoteCoreSearchTracks by remember { mutableStateOf<List<TrackItem>>(emptyList()) }
    var catalogSearchResults by remember { mutableStateOf(CatalogSearchResults()) }
    var isSearchingRemote by remember { mutableStateOf(false) }
    var lyricsResult by remember { mutableStateOf<LyricsResult>(LyricsResult.Loading) }
    var discoveredCoreServers by remember { mutableStateOf<List<DiscoveredCoreServer>>(emptyList()) }
    var isBusyCore by remember { mutableStateOf(false) }
    var coreFeedback by remember { mutableStateOf<String?>(null) }

    var isBusyEclipse by remember { mutableStateOf(false) }
    var eclipseFeedback by remember { mutableStateOf<String?>(null) }
    var plexPin by remember { mutableStateOf<PlexPinState?>(null) }
    var isBusyMediaServer by remember { mutableStateOf(false) }
    var mediaServerFeedback by remember { mutableStateOf<String?>(null) }
    var transientNotice by remember { mutableStateOf<String?>(null) }

    // Release notifications, Spotify-style Browse, and Spotify Import state
    var releaseAlerts by remember { mutableStateOf(initialReleaseAlerts) }
    var seenAlertIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var isRefreshingAlerts by remember { mutableStateOf(false) }
    var browseSelectedGenre by remember { mutableStateOf<BrowseGenre?>(null) }
    var browseGenreTracks by remember { mutableStateOf<List<TrackItem>>(emptyList()) }
    var isLoadingBrowseGenre by remember { mutableStateOf(false) }
    var browseNewReleases by remember { mutableStateOf(initialBrowseNewReleases) }
    var spotifyFeedback by remember { mutableStateOf<String?>(null) }
    var isBusySpotify by remember { mutableStateOf(false) }
    var editingMetadataTrack by remember { mutableStateOf<TrackItem?>(null) }

    // Observe real AudioEngine state flows
    val engineTrack by engine.currentTrack.collectAsState()
    val enginePosMs by engine.positionMs.collectAsState()
    val engineDurMs by engine.durationMs.collectAsState()
    val engineStatus by engine.status.collectAsState()
    val engineFormat by engine.audioFormat.collectAsState()
    val engineRepeat by engine.repeatMode.collectAsState()
    val engineShuffle by engine.shuffle.collectAsState()
    val engineError by engine.errorMessage.collectAsState()

    // Observe AuraCore, AuraSync, Profiles, Eclipse/Deezer, Media Servers, Equalizer, Spotify & AuraPlay v2
    val auraCoreInfo by auraCore.connectionInfo.collectAsState()
    val syncSnapshot by auraCore.syncSnapshot.collectAsState()
    val profiles by userProfileStore.profiles.collectAsState()
    val activeProfile by userProfileStore.activeProfile.collectAsState()
    val followedArtists by userProfileStore.followedArtists.collectAsState()
    val savedLanguageCode by userProfileStore.appLanguage.collectAsState()
    val onboardingCompleted by userProfileStore.onboardingCompleted.collectAsState()
    var localHandoffApps by remember { mutableStateOf<List<no.aura.connect.handoff.InstalledAuraApp>>(emptyList()) }

    LaunchedEffect(savedLanguageCode) {
        no.aura.amp.desktop.i18n.AuraAmpI18n.language = no.aura.connect.model.AuraLanguage.fromCode(savedLanguageCode)
    }

    LaunchedEffect(Unit) {
        localHandoffApps = runCatching { auraPlay.discoverLocalHandoffApps() }.getOrDefault(emptyList())
    }
    val equalizerState by equalizerStore.state.collectAsState()
    val spotifyStatus by spotifyImport.authStatus.collectAsState()
    val spotifyPlaylists by spotifyImport.playlists.collectAsState()
    val eclipseStatus by catalog.eclipseStatus.collectAsState()
    val plexStatus by mediaServers.plexStatus.collectAsState()
    val jellyfinStatus by mediaServers.jellyfinStatus.collectAsState()
    val embyStatus by mediaServers.embyStatus.collectAsState()
    val mediaServerTracks by mediaServers.allTracks.collectAsState()
    val sonosOutputs by auraPlay.sonosSpeakers.collectAsState()
    var selectedSonosId by remember { mutableStateOf<String?>(null) }
    val isSonosActive = selectedSonosId != null
    val pairedAuraPlay by auraPlay.pairedDevices.collectAsState()
    val discoveredAuraPlay by auraPlay.discoveredDevices.collectAsState()
    val connectedAuraPlay by auraPlay.connectedDevice.collectAsState()
    val remotePlayState by auraPlay.remoteState.collectAsState()
    val auraPlayStatus by auraPlay.statusMessage.collectAsState()
    val auraPlayReceiverReady by auraPlay.receiverReady.collectAsState()
    val pendingSas by auraPlay.pendingSas.collectAsState()
    val auraPlayPairingCode by auraPlay.pairingCode.collectAsState()
    val auraPlayLocalEndpoint by auraPlay.localEndpoint.collectAsState()
    val userPlaylists by playlistStore.playlists.collectAsState()
    val pinnedWidgets by topWidgetStore.widgets.collectAsState()
    val engineQueue by engine.queue.collectAsState()
    val engineVolume by engine.volume.collectAsState()
    val engineMuted by engine.isMuted.collectAsState()
    var lastBundleUpdatedAt by remember { mutableStateOf(0L) }

    fun buildCurrentSnapshot(updatedAt: Long = lastBundleUpdatedAt.coerceAtLeast(1L), arlOverride: String? = null): AuraSnapshot =
        buildDesktopSyncSnapshot(
            updatedAt = updatedAt,
            isTvMode = state.isTvMode,
            activeProfile = userProfileStore.activeProfile.value,
            profiles = userProfileStore.profiles.value,
            activeArl = (arlOverride ?: catalog.currentArl()).trim().takeIf { it.length >= 32 },
            likes = (state.syncedLikedTracks + state.allTracks.filter { it.isLiked }).distinctBy { it.id },
            follows = userProfileStore.followedArtists.value,
            playlists = playlistStore.playlists.value,
            languageCode = no.aura.amp.desktop.i18n.AuraAmpI18n.language.code,
        )

    fun applyIncomingSnapshot(snapshot: AuraSnapshot): Boolean {
        if (!syncSnapshot.enabled) return false
        if (snapshot.createdAt <= lastBundleUpdatedAt && lastBundleUpdatedAt > 0L) return false
        val localProfileId = AuraSyncModule.canonicalProfileId(userProfileStore.activeProfile.value.id)
        if (snapshot.core.activeProfileId.isNotBlank() &&
            AuraSyncModule.canonicalProfileId(snapshot.core.activeProfileId) != localProfileId
        ) {
            return false
        }
        lastBundleUpdatedAt = snapshot.createdAt
        val parsed = parseIncomingSyncSnapshot(snapshot, localProfileId)
        parsed.languageCode?.let { code ->
            val resolved = no.aura.connect.model.AuraLanguage.fromCode(code)
            no.aura.amp.desktop.i18n.AuraAmpI18n.language = resolved
            userProfileStore.setAppLanguage(resolved.code)
        }
        userProfileStore.updateActiveProfile(
            name = parsed.profileName,
            avatarIndex = parsed.avatarIndex,
            customPhotoBase64 = parsed.customPhotoBase64,
            preferredQuality = parsed.preferredQuality,
            screensaverIdleMinutes = parsed.idleMinutes,
        )
        parsed.stats?.let { st ->
            userProfileStore.mergeListeningStats(st.totalMs, st.weekMs, st.weekStartDay, st.tracksPlayed)
        }
        if (parsed.playlists.isNotEmpty()) playlistStore.mergeRemote(parsed.playlists)
        if (parsed.likedTracks.isNotEmpty()) {
            val combinedLikes = (state.syncedLikedTracks + parsed.likedTracks).distinctBy { it.id }
            val likedIds = combinedLikes.map { it.id }.toSet()
            fun markLiked(list: List<TrackItem>): List<TrackItem> =
                list.map { if (it.id in likedIds) it.copy(isLiked = true) else it }
            state = state.copy(
                syncedLikedTracks = combinedLikes,
                libraryTracks = markLiked(state.libraryTracks),
                playlistTracks = markLiked(state.playlistTracks),
                popularTracks = markLiked(state.popularTracks),
                trendingTracks = markLiked(state.trendingTracks),
                chartsTracks = markLiked(state.chartsTracks),
            )
        }
        if (parsed.followedArtists.isNotEmpty()) userProfileStore.mergeFollowedArtists(parsed.followedArtists)
        val remoteArl = parsed.deezerArl
        if (remoteArl.length >= 32 && remoteArl != catalog.currentArl().trim()) {
            scope.launch { catalog.validateAndSaveArl(remoteArl) }
        }
        val totalLikes = (state.syncedLikedTracks + state.allTracks.filter { it.isLiked }).distinctBy { it.id }.size
        auraCore.recordSyncOutcome(
            likesCount = totalLikes,
            playlistsCount = playlistStore.playlists.value.size,
            followedCount = userProfileStore.followedArtists.value.size,
            statusMessage = no.aura.amp.desktop.i18n.t("Synced directly with peer device"),
        )
        val profLabel = parsed.profileName?.ifBlank { null } ?: no.aura.amp.desktop.i18n.t("Main Profile")
        transientNotice = "AuraConnect updated $profLabel${if (remoteArl.length >= 32) " (+ Deezer ARL)" else ""}"
        return true
    }

    fun broadcastProfileBundle(arlOverride: String? = null) {
        val now = currentTimeMillis()
        lastBundleUpdatedAt = now
        val snap = buildCurrentSnapshot(updatedAt = now, arlOverride = arlOverride)
        scope.launch {
            if (auraCoreInfo.connected) {
                auraCore.pushSnapshot(snap)
            }
            auraPlay.pushSnapshotToPeers(snap)
        }
    }

    fun syncBundleWithAuraCore() {
        if (!auraCoreInfo.connected) return
        scope.launch {
            val remote = auraCore.pullSnapshot()
            if (remote != null && remote.createdAt > lastBundleUpdatedAt) {
                applyIncomingSnapshot(remote)
                if (!auraCoreInfo.guardActive) auraPlay.pushSnapshotToPeers(remote)
            } else if (lastBundleUpdatedAt > 0L || catalog.currentArl().length >= 32) {
                val now = lastBundleUpdatedAt.takeIf { it > 0L } ?: currentTimeMillis()
                lastBundleUpdatedAt = now
                auraCore.pushSnapshot(buildCurrentSnapshot(updatedAt = now))
            }
        }
    }

    // Automatic startup/connect AuraSync bundle pull whenever AuraCore is connected
    LaunchedEffect(auraCoreInfo.connected) {
        if (auraCoreInfo.connected) {
            syncBundleWithAuraCore()
        }
    }

    DisposableEffect(auraPlay, engine, catalog) {
        auraPlay.attachLocalPlaybackBridge(
            bridge = object : LocalAuraPlaybackBridge {
                override fun resume() = engine.play()
                override fun pause() = engine.pause()
                override fun next() = engine.next()
                override fun previous() = engine.previous()
                override fun seek(positionMs: Long) = engine.seekTo(positionMs)
                override fun setShuffle(on: Boolean?) {
                    if (on == null) engine.toggleShuffle()
                    else if (engine.shuffle.value != on) engine.toggleShuffle()
                }
                override fun setRepeatMode(mode: RepeatMode) = engine.setRepeatMode(mode)
                override fun handoffFromRemote(tracks: List<TrackItem>, positionMs: Long) {
                    if (tracks.isEmpty()) return
                    scope.launch {
                        val quality = userProfileStore.activeProfile.value.preferredQuality
                        val first = tracks.first()
                        val resolvedUrl = catalog.resolveStreamUrl(first, quality)
                        val updated = tracks.mapIndexed { idx, t ->
                            if (idx == 0 && resolvedUrl.isNotBlank()) t.copy(streamUrl = resolvedUrl) else t
                        }
                        engine.setQueue(updated, startIndex = 0, autoPlay = true)
                        if (positionMs > 0L) engine.seekTo(positionMs)
                        state = state.copy(
                            currentTrackId = first.id,
                            activeTrackOverride = updated.first(),
                            activeQueueTracks = updated,
                            activeSourceTitle = "AuraPlay",
                        )
                        auraPlay.notifyLocalPlaybackChanged()
                        // Pre-resolve upcoming cast tracks in background so next/auto-advance plays smoothly
                        if (updated.size > 1) {
                            val prefetched = updated.toMutableList()
                            for (i in 1 until prefetched.size.coerceAtMost(25)) {
                                val item = prefetched[i]
                                if (item.streamUrl.isBlank() && item.localPath.isBlank()) {
                                    val url = runCatching { catalog.resolveStreamUrl(item, quality) }.getOrDefault("")
                                    if (url.isNotBlank()) {
                                        prefetched[i] = item.copy(streamUrl = url)
                                    }
                                }
                            }
                            engine.updateQueueKeepingCurrent(prefetched)
                            state = state.copy(activeQueueTracks = prefetched)
                        }
                    }
                }
                override fun addToQueue(track: TrackItem, playNext: Boolean) {
                    scope.launch {
                        val quality = userProfileStore.activeProfile.value.preferredQuality
                        val url = if (track.streamUrl.isBlank() && track.localPath.isBlank()) {
                            runCatching { catalog.resolveStreamUrl(track, quality) }.getOrDefault("")
                        } else {
                            track.streamUrl
                        }
                        val ready = if (url.isNotBlank()) track.copy(streamUrl = url) else track
                        val curQueue = engine.queue.value.ifEmpty { state.activeQueueTracks }.toMutableList()
                        val curTrack = engine.currentTrack.value
                        if (curQueue.isEmpty()) {
                            engine.setQueue(listOf(ready), startIndex = 0, autoPlay = true)
                            state = state.copy(
                                currentTrackId = ready.id,
                                activeTrackOverride = ready,
                                activeQueueTracks = listOf(ready),
                            )
                        } else {
                            val curIdx = curQueue.indexOfFirst { it.id == curTrack?.id }.coerceAtLeast(0)
                            val insertAt = if (playNext) (curIdx + 1).coerceAtMost(curQueue.size) else curQueue.size
                            curQueue.add(insertAt, ready)
                            engine.updateQueueKeepingCurrent(curQueue)
                            state = state.copy(activeQueueTracks = curQueue)
                        }
                        auraPlay.notifyLocalPlaybackChanged()
                    }
                }
                override fun removeFromQueue(index: Int) {
                    val curQueue = engine.queue.value.ifEmpty { state.activeQueueTracks }.toMutableList()
                    if (index !in curQueue.indices || curQueue.size <= 1) return
                    curQueue.removeAt(index)
                    engine.updateQueueKeepingCurrent(curQueue)
                    state = state.copy(activeQueueTracks = curQueue)
                    auraPlay.notifyLocalPlaybackChanged()
                }
                override fun moveInQueue(from: Int, to: Int) {
                    val curQueue = engine.queue.value.ifEmpty { state.activeQueueTracks }.toMutableList()
                    if (from !in curQueue.indices || to !in curQueue.indices || from == to) return
                    val item = curQueue.removeAt(from)
                    curQueue.add(to, item)
                    engine.updateQueueKeepingCurrent(curQueue)
                    state = state.copy(activeQueueTracks = curQueue)
                    auraPlay.notifyLocalPlaybackChanged()
                }
                override fun clearQueue() {
                    val cur = engine.currentTrack.value ?: state.currentTrack
                    val single = listOf(cur)
                    engine.updateQueueKeepingCurrent(single)
                    state = state.copy(activeQueueTracks = single)
                    auraPlay.notifyLocalPlaybackChanged()
                }
                override fun onReceivedDeezerArl(arl: String) {
                    scope.launch {
                        catalog.validateAndSaveArl(arl)
                    }
                }
                override fun onReceivedPlaylists(playlists: List<UserPlaylist>) {
                    playlistStore.mergeRemote(playlists)
                }
                override fun activeProfileId(): String = AuraSyncModule.canonicalProfileId(userProfileStore.activeProfile.value.id)
                override fun exportSnapshot(): AuraSnapshot =
                    buildCurrentSnapshot(updatedAt = lastBundleUpdatedAt.coerceAtLeast(1L))
                override fun applyRemoteSnapshot(snapshot: AuraSnapshot): Boolean =
                    applyIncomingSnapshot(snapshot)
                override fun snapshot(): Map<String, Any?> {
                    val tr = engine.currentTrack.value ?: state.currentTrack
                    val q = engine.queue.value.ifEmpty { state.activeQueueTracks }.ifEmpty { listOf(tr) }
                    val rep = when (engine.repeatMode.value) {
                        RepeatMode.ONE -> "one"
                        RepeatMode.ALL -> "all"
                        RepeatMode.OFF -> "off"
                    }
                    return linkedMapOf(
                        "auraplay" to 2,
                        "title" to tr.title,
                        "artist" to tr.artist,
                        "album" to tr.album,
                        "cover" to tr.coverUrl,
                        "playing" to (engine.status.value == PlaybackStatus.PLAYING || engine.status.value == PlaybackStatus.BUFFERING),
                        "positionMs" to engine.positionMs.value,
                        "durationMs" to engine.durationMs.value.takeIf { it > 0L }.let { it ?: (tr.durationSec * 1000L) },
                        "index" to q.indexOfFirst { it.id == tr.id }.coerceAtLeast(0),
                        "queueOffset" to 0,
                        "queueSize" to q.size,
                        "shuffle" to engine.shuffle.value,
                        "repeat" to (engine.repeatMode.value != RepeatMode.OFF),
                        "repeatMode" to rep,
                        "queue" to q.take(50).map { item ->
                            linkedMapOf(
                                "id" to item.id,
                                "title" to item.title,
                                "artist" to item.artist,
                                "cover" to item.coverUrl,
                            )
                        },
                    )
                }
            },
            arlSupplier = { catalog.currentArl() },
        )
        auraPlay.start()
        onDispose { }
    }

    // Notify any subscribed AuraPlay controller whenever local playback state or queue updates
    LaunchedEffect(engineTrack?.id, engineStatus, engineRepeat, engineShuffle, engineQueue.size) {
        auraPlay.notifyLocalPlaybackChanged()
    }
    LaunchedEffect(engineStatus) {
        while (engineStatus == PlaybackStatus.PLAYING) {
            delay(4_500L)
            auraPlay.notifyLocalPlaybackChanged()
        }
    }

    // Apply live 10-band libVLC Equalizer whenever EQ state changes or playback starts/switches track
    LaunchedEffect(equalizerState, engineStatus, engineTrack?.id) {
        engine.applyEqualizer(
            enabled = equalizerState.enabled,
            preampDb = equalizerState.preampDb,
            bandGainsDb = equalizerState.bands,
        )
    }

    fun refreshReleaseAlerts(artistsToCheck: List<FollowedArtist> = followedArtists) {
        if (catalog === NoOpCatalogGateway) return
        if (artistsToCheck.isEmpty()) {
            releaseAlerts = emptyList()
            return
        }
        scope.launch {
            isRefreshingAlerts = true
            val fetched = catalog.fetchFollowedArtistsNewReleases(artistsToCheck)
            releaseAlerts = fetched.map { alert ->
                if (alert.id in seenAlertIds) alert.copy(isUnread = false) else alert
            }
            isRefreshingAlerts = false
        }
    }

    fun applyAuraCoreLibrary(data: AuraCoreLibraryData) {
        val tracks = data.tracks
        val albums = data.albums
        if (data.deletedPlaylistIds.isNotEmpty()) {
            playlistStore.removePlaylistsById(data.deletedPlaylistIds)
        }
        if (data.playlists.isNotEmpty()) {
            playlistStore.mergeRemote(
                data.playlists.map { pl ->
                    UserPlaylist(id = pl.id, name = pl.title, description = pl.description, tracks = pl.tracks)
                }
            )
        }
        if (data.followedArtists.isNotEmpty()) {
            userProfileStore.mergeFollowedArtists(data.followedArtists)
        }
        if (data.remoteProfiles.isNotEmpty()) {
            userProfileStore.mergeRemoteProfiles(data.remoteProfiles)
        }
        val likedIds = data.likedTrackIds
        fun markLikes(list: List<TrackItem>): List<TrackItem> =
            if (likedIds.isEmpty()) list else list.map { t -> if (t.id in likedIds) t.copy(isLiked = true) else t }

        val serverAndLocalLibrary = (tracks + mediaServerTracks + state.localTracks).distinctBy { it.id }
        state = state.copy(
            auraCoreInfo = data.connectionInfo,
            libraryTracks = markLikes(tracks),
            syncedLikedTracks = data.likedTracks.map { it.copy(isLiked = true) },
            musicVideos = data.musicVideos,
            playlistTitle = "AuraMusic Library",
            playlistTracks = markLikes(serverAndLocalLibrary.ifEmpty { state.playlistTracks }),
            popularTracks = markLikes(state.popularTracks),
            trendingTracks = markLikes(state.trendingTracks),
            chartsTracks = markLikes(state.chartsTracks),
            albums = if (albums.isNotEmpty() && state.artistImageUrl.isBlank()) albums else state.albums,
            contexts = state.contexts.map { card ->
                when (card.kind) {
                    ContextKind.PLAYLIST -> card.copy(title = "AURAMUSIC LIBRARY")
                    ContextKind.SERVER -> card.copy(title = data.connectionInfo.serverName.ifBlank { "AuraCore • Kilder" })
                    else -> card
                }
            },
        )
    }

    fun openArtistShowcase(artistName: String, artistId: String = "") {
        val cleanName = artistName.substringBefore(",").trim().ifBlank { return }
        // Immediately switch to artist tab with local matches while Deezer hydrates full portrait & discography
        val localMatches = state.allTracks.filter { it.artist.contains(cleanName, ignoreCase = true) }
        val localAlbums = state.albums.filter { it.artist.contains(cleanName, ignoreCase = true) }
        state = state.copy(
            artistName = cleanName,
            artistImageUrl = localMatches.firstOrNull { it.coverUrl.isNotBlank() }?.coverUrl ?: state.artistImageUrl,
            artistArtwork = paletteForKey(cleanName),
            popularTracks = if (localMatches.isNotEmpty()) localMatches.take(8) else state.popularTracks,
            albums = if (localAlbums.isNotEmpty()) localAlbums else state.albums,
            newRelease = localMatches.firstOrNull() ?: state.newRelease,
            contexts = state.contexts.map { c ->
                if (c.kind == ContextKind.ARTIST) c.copy(title = cleanName.uppercase()) else c
            },
            historyBack = if (state.activeContextId != "artist_weeknd") state.historyBack + state.activeContextId else state.historyBack,
            historyForward = emptyList(),
            activeContextId = "artist_weeknd",
            activeRail = RailSection.LIBRARY,
        )

        if (catalog !== NoOpCatalogGateway) {
            scope.launch {
                val data = catalog.loadArtistShowcase(cleanName, artistId) ?: return@launch
                val fansText = if (data.fansCount > 0L) {
                    val formatted = data.fansCount.toString().reversed().chunked(3).joinToString(" ").reversed()
                    "$formatted FANS  •  ${if (eclipseStatus.connected) "DEEZER ECLIPSE" else "DEEZER"}"
                } else {
                    state.artistAudioSpec
                }
                state = state.copy(
                    artistName = data.name,
                    artistImageUrl = data.imageUrl.ifBlank { state.artistImageUrl },
                    artistAudioSpec = fansText,
                    newRelease = data.newRelease ?: state.newRelease,
                    popularTracks = if (data.topTracks.isNotEmpty()) data.topTracks.take(6) else state.popularTracks,
                    albums = if (data.albums.isNotEmpty()) data.albums else state.albums,
                    contexts = state.contexts.map { c ->
                        if (c.kind == ContextKind.ARTIST) c.copy(title = data.name.uppercase()) else c
                    },
                )
            }
        }
    }

    fun openAlbumContext(album: AlbumItem) {
        val tabId = "album_${album.id}"
        val existingTracks = state.allTracks.filter { it.album.equals(album.title, ignoreCase = true) }
        val newTab = ContextCardModel(
            id = tabId,
            kind = ContextKind.ALBUM,
            eyebrow = "ALBUM",
            title = album.title.uppercase(),
            closable = true,
        )
        val updatedContexts = if (state.contexts.any { it.id == tabId }) {
            state.contexts
        } else {
            val base = state.contexts.filter { it.kind != ContextKind.ALBUM }
            base.take(2) + newTab + base.drop(2)
        }
        state = state.copy(
            contexts = updatedContexts,
            historyBack = if (state.activeContextId != tabId) state.historyBack + state.activeContextId else state.historyBack,
            historyForward = emptyList(),
            activeContextId = tabId,
            activeRail = RailSection.LIBRARY,
            openAlbumTitle = album.title,
            openAlbumArtist = album.artist,
            openAlbumTracks = existingTracks,
        )
        if (catalog !== NoOpCatalogGateway && existingTracks.size < 2) {
            scope.launch {
                val tracks = catalog.loadAlbumTracks(album.id, album.title, album.artist, album.coverUrl)
                if (tracks.isNotEmpty() && state.activeContextId == tabId) {
                    state = state.copy(openAlbumTracks = tracks)
                }
            }
        }
    }

    // Hydrate live Deezer artist showcase + iTunes Norway charts + AuraCore + Media Servers on startup
    LaunchedEffect(auraCore, catalog, mediaServers) {
        if (auraCore.connectionInfo.value.connected) {
            launch { auraCore.loadLibrary().onSuccess(::applyAuraCoreLibrary) }
        }
        if (mediaServers !== NoOpMediaServersGateway) {
            launch {
                val srvTracks = mediaServers.refreshConnectedServers()
                if (srvTracks.isNotEmpty()) {
                    val combined = (state.libraryTracks + srvTracks + state.localTracks).distinctBy { it.id }
                    state = state.copy(
                        mediaServerTracks = srvTracks,
                        playlistTracks = combined.ifEmpty { state.playlistTracks },
                    )
                }
            }
        }
        if (catalog !== NoOpCatalogGateway) {
            launch {
                val trendingArtists = catalog.fetchDeezerTrendingArtists(limit = 5)
                val trendingTracks = catalog.fetchDeezerTrendingTracks(limit = 20)
                if (trendingArtists.isNotEmpty() || trendingTracks.isNotEmpty()) {
                    state = state.copy(
                        trendingArtists = trendingArtists.ifEmpty { state.trendingArtists },
                        trendingTracks = trendingTracks.ifEmpty { state.trendingTracks },
                    )
                }
            }
            launch {
                val showcase = catalog.loadArtistShowcase(state.artistName)
                if (showcase != null) {
                    val fansText = if (showcase.fansCount > 0L) {
                        val formatted = showcase.fansCount.toString().reversed().chunked(3).joinToString(" ").reversed()
                        "$formatted FANS  •  ${if (eclipseStatus.connected) "DEEZER ECLIPSE" else "DEEZER"}"
                    } else {
                        state.artistAudioSpec
                    }
                    state = state.copy(
                        artistName = showcase.name,
                        artistImageUrl = showcase.imageUrl,
                        artistAudioSpec = fansText,
                        newRelease = showcase.newRelease ?: state.newRelease,
                        popularTracks = if (showcase.topTracks.isNotEmpty()) showcase.topTracks.take(6) else state.popularTracks,
                        albums = if (showcase.albums.isNotEmpty()) showcase.albums else state.albums,
                    )
                }
            }
            launch {
                val topSongs = catalog.fetchItunesTopSongs(country = "no", limit = 25)
                val topAlbums = catalog.fetchItunesTopAlbums(country = "no", limit = 12)
                if (topSongs.isNotEmpty() || topAlbums.isNotEmpty()) {
                    state = state.copy(
                        chartsTracks = topSongs.ifEmpty { state.chartsTracks },
                        chartsAlbums = topAlbums.ifEmpty { state.chartsAlbums },
                    )
                }
            }
            launch {
                val editorial = catalog.fetchEditorialNewReleases(limit = 14)
                if (editorial.isNotEmpty()) {
                    browseNewReleases = editorial
                }
            }
        }
        if (spotifyImport.authStatus.value.connected) {
            launch { spotifyImport.fetchPlaylists() }
        }
    }

    // Automatically check for new releases from followed artists whenever the list changes
    LaunchedEffect(followedArtists, catalog) {
        if (catalog !== NoOpCatalogGateway && followedArtists.isNotEmpty()) {
            refreshReleaseAlerts(followedArtists)
        }
    }

    // Observe live AuraCore / AuraSync SSE events when connected
    LaunchedEffect(auraCoreInfo.connected, auraCoreInfo.guardActive) {
        if (!auraCoreInfo.connected) return@LaunchedEffect
        auraCore.observeEvents {
            scope.launch {
                auraCore.loadLibrary().onSuccess(::applyAuraCoreLibrary)
                syncBundleWithAuraCore()
            }
        }
    }

    // Auto-rotate the Trending full-bleed hero every 8 seconds while on the Home Overview/Charts page
    LaunchedEffect(state.activeContextId, state.activeRail, state.homeRightPane, state.trendingArtists.size) {
        if (state.activeContext.kind != ContextKind.HOME || state.activeRail != RailSection.HOME) return@LaunchedEffect
        if (state.homeRightPane == HomeRightPane.QUEUE || state.homeRightPane == HomeRightPane.FAVORITES) return@LaunchedEffect
        val heroCount = state.trendingArtists.ifEmpty { defaultFallbackTrendingArtists() }.size
        if (heroCount <= 1) return@LaunchedEffect
        while (true) {
            delay(8_000L)
            state = state.copy(activeHeroIndex = (state.activeHeroIndex + 1) % heroCount)
        }
    }

    // Auto-idle Screensaver timer configured per user profile
    LaunchedEffect(activeProfile.screensaverIdleMinutes, state.activeContextId, state.activeRail, state.isScreensaverActive) {
        val mins = activeProfile.screensaverIdleMinutes
        if (mins <= 0 || state.isScreensaverActive) return@LaunchedEffect
        delay(mins * 60_000L)
        state = state.copy(isScreensaverActive = true, showOutputPicker = false)
    }

    // Keep AuraMusic Library playlist updated when media server tracks change
    LaunchedEffect(mediaServerTracks) {
        if (mediaServerTracks.isNotEmpty()) {
            val combined = (state.libraryTracks + mediaServerTracks + state.localTracks).distinctBy { it.id }
            state = state.copy(
                mediaServerTracks = mediaServerTracks,
                playlistTracks = combined.ifEmpty { state.playlistTracks },
            )
        }
    }

    // Merge local outputs + real paired AuraPlay v2 devices + discovered Sonos speakers
    val mergedOutputs = remember(state.outputDevices, pairedAuraPlay, connectedAuraPlay, sonosOutputs, selectedSonosId) {
        val baseLocals = state.outputDevices.filter { !it.isRemoteAuraPlay && !it.isSonos }
        val remoteActiveId = connectedAuraPlay?.deviceId
        val updatedLocals = baseLocals.map { dev ->
            dev.copy(active = remoteActiveId == null && selectedSonosId == null && dev.active)
        }.let { list ->
            if (remoteActiveId == null && selectedSonosId == null && list.none { it.active } && list.isNotEmpty()) {
                list.mapIndexed { idx, d -> d.copy(active = idx == 0) }
            } else {
                list
            }
        }
        val auraPlayOutputs = pairedAuraPlay.map { tv ->
            OutputDevice(
                id = "auraplay:${tv.deviceId}",
                name = tv.name,
                transport = "AuraPlay v2 • ${tv.host}",
                spec = if (tv.deviceId == remoteActiveId) "Tilkoblet • Direkte kø" else "Paret ${tv.type}",
                active = tv.deviceId == remoteActiveId,
                isRemoteAuraPlay = true,
                isPaired = true,
                deviceId = tv.deviceId,
                host = tv.host,
                port = tv.port,
            )
        }
        val updatedSonos = sonosOutputs.map { sp ->
            sp.copy(active = sp.id == selectedSonosId)
        }
        updatedLocals + updatedSonos + auraPlayOutputs
    }

    val remoteQueueTracks = remember(remotePlayState) {
        val rs = remotePlayState ?: return@remember null
        if (rs.queueItems.isEmpty() && rs.title.isBlank()) return@remember null
        if (rs.queueItems.isNotEmpty()) {
            rs.queueItems.mapIndexed { idx, q ->
                TrackItem(
                    id = q.id.ifBlank { "remote_$idx" },
                    number = idx + 1,
                    title = q.title.ifBlank { "Ukjent spor" },
                    artist = q.artist.ifBlank { "Ukjent artist" },
                    album = if (idx == rs.index) rs.album else "",
                    durationSec = if (idx == rs.index && rs.durationMs > 0L) (rs.durationMs / 1000L).toInt() else 0,
                    qualityLabel = "AuraPlay v${rs.auraplayVersion}",
                    artwork = paletteForKey("${q.artist}|${q.title}"),
                    coverUrl = q.coverUrl,
                    origin = "remote",
                )
            }
        } else {
            listOf(
                TrackItem(
                    id = "remote_now",
                    number = 1,
                    title = rs.title,
                    artist = rs.artist,
                    album = rs.album,
                    durationSec = (rs.durationMs / 1000L).toInt(),
                    qualityLabel = "AuraPlay v${rs.auraplayVersion}",
                    artwork = paletteForKey("${rs.artist}|${rs.title}"),
                    coverUrl = rs.coverUrl,
                    origin = "remote",
                )
            )
        }
    }

    val isRemoteCasting = connectedAuraPlay != null
    val effectivePosMs = if (isRemoteCasting) (remotePlayState?.positionMs ?: 0L) else enginePosMs
    val effectiveDurMs = if (isRemoteCasting) {
        (remotePlayState?.durationMs ?: 0L)
    } else {
        engineDurMs.takeIf { it > 0L } ?: ((engineTrack?.durationSec ?: state.currentTrack.durationSec) * 1000L)
    }
    val effectiveProgress = if (effectiveDurMs > 0L) {
        (effectivePosMs.toFloat() / effectiveDurMs.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }
    val effectivePlaying = if (isRemoteCasting) {
        remotePlayState?.playing == true
    } else {
        engineStatus == PlaybackStatus.PLAYING || engineStatus == PlaybackStatus.BUFFERING
    }
    val effectiveRepeat = if (isRemoteCasting) (remotePlayState?.repeatMode ?: state.repeatMode) else engineRepeat
    val effectiveShuffle = if (isRemoteCasting) (remotePlayState?.shuffle ?: state.isShuffle) else engineShuffle
    if (onCompanionShelf != null) {
        val observer by rememberUpdatedState(onCompanionShelf)
        val queue = if (isRemoteCasting) remoteQueueTracks.orEmpty() else engineQueue.ifEmpty { state.activeQueueTracks }
        val index = if (isRemoteCasting) remotePlayState?.index ?: -1 else queue.indexOfFirst { it.id == (engineTrack?.id ?: state.currentTrackId) }
        val upcoming = if (effectiveShuffle || effectiveRepeat == RepeatMode.ONE) emptyList()
            else nextCompanionTracks(queue, index, effectiveRepeat == RepeatMode.ALL)
        val activePlName = state.activeSourceTitle.takeIf(String::isNotBlank)
            ?: state.pinnedFavoritesTitle.takeIf(String::isNotBlank)
        val activePlCount = when {
            queue.isNotEmpty() -> queue.size
            state.pinnedFavoritesId == PLAYLIST_LIKED -> state.syncedLikedTracks.size.coerceAtLeast(state.allTracks.count { it.isLiked })
            else -> userPlaylists.firstOrNull { it.id == state.pinnedFavoritesId }?.tracks?.size ?: state.playlistTracks.size
        }
        val shelf = CompanionShelf(
            upcoming = upcoming.map { CompanionTrack(it.title, it.artist, it.coverUrl, it.durationSec * 1000L) },
            playlist = activePlName,
            playlistCount = activePlCount,
        )
        LaunchedEffect(shelf) { observer(shelf) }
    }
    val effectiveTrackId = when {
        isRemoteCasting && remoteQueueTracks != null && remotePlayState != null -> {
            remoteQueueTracks.getOrNull(remotePlayState!!.index.coerceAtLeast(0))?.id
                ?: remoteQueueTracks.first().id
        }
        engineTrack != null -> engineTrack!!.id
        else -> state.currentTrackId
    }
    val effectiveFormatLabel = if (isRemoteCasting) {
        "AuraPlay v${remotePlayState?.auraplayVersion ?: 2} • ${connectedAuraPlay?.name.orEmpty()}"
    } else {
        engineFormat.displayLabel(fallback = "")
    }

    val effectiveQueueTracks = remember(isRemoteCasting, remoteQueueTracks, engineQueue, state.activeQueueTracks) {
        when {
            isRemoteCasting && !remoteQueueTracks.isNullOrEmpty() -> remoteQueueTracks
            engineQueue.isNotEmpty() -> engineQueue
            else -> state.activeQueueTracks
        }
    }

    val effectiveActiveTrack = remember(isRemoteCasting, remoteQueueTracks, remotePlayState, engineTrack, state.activeTrackOverride, state.syncedLikedTracks, state.libraryTracks) {
        val raw = when {
            isRemoteCasting && remoteQueueTracks != null && remotePlayState != null -> {
                remoteQueueTracks.getOrNull(remotePlayState!!.index.coerceAtLeast(0)) ?: remoteQueueTracks.firstOrNull()
            }
            engineTrack != null -> engineTrack
            else -> state.activeTrackOverride
        } ?: return@remember null
        val likedMatch = state.syncedLikedTracks.any { it.id == raw.id } ||
            (state.activeTrackOverride?.id == raw.id && state.activeTrackOverride?.isLiked == true)
        if (likedMatch && !raw.isLiked) raw.copy(isLiked = true) else raw
    }

    val effectiveState = state.copy(
        auraCoreInfo = auraCoreInfo,
        isFollowingArtist = followedArtists.any { it.name.equals(state.artistName, ignoreCase = true) },
        outputDevices = mergedOutputs,
        activeQueueTracks = effectiveQueueTracks,
        activeTrackOverride = effectiveActiveTrack,
        currentTrackId = effectiveTrackId,
        isPlaying = effectivePlaying,
        progress = effectiveProgress,
        positionMs = effectivePosMs,
        durationMs = effectiveDurMs,
        activeAudioFormatLabel = effectiveFormatLabel,
        repeatMode = effectiveRepeat,
        isShuffle = effectiveShuffle,
        sessionJoined = isRemoteCasting,
        sessionTitle = if (isRemoteCasting) "RemotePlay • ${connectedAuraPlay!!.name}" else "RemotePlay",
        sessionStatus = if (isRemoteCasting) {
            "AURAPLAY v${remotePlayState?.auraplayVersion ?: 2} • ${connectedAuraPlay!!.name.uppercase()}"
        } else {
            "AURAPLAY v2 • ${pairedAuraPlay.size} PARET"
        },
        sessionListeners = if (isRemoteCasting) {
            listOf(
                ListenerAvatar(connectedAuraPlay!!.name.take(2).uppercase(), connectedAuraPlay!!.name, AuraColors.Accent),
                ListenerAvatar("MC", "Mac", AuraColors.StatusOnline),
            )
        } else {
            state.sessionListeners
        },
        sessionTracks = remoteQueueTracks ?: state.sessionTracks,
        playbackNotice = transientNotice ?: engineError,
    )

    // Hydrate high-resolution artist portrait for the currently playing artist (used by Queue & Pinned Favorites Hero)
    val playingArtistPrimary = effectiveState.currentTrack.artist.substringBefore(",").trim()
    LaunchedEffect(playingArtistPrimary, catalog) {
        if (playingArtistPrimary.isBlank()) {
            state = state.copy(playingArtistImageUrl = "")
            return@LaunchedEffect
        }
        // Check local trending / followed artists first for instant display
        val quickMatch = state.trendingArtists.firstOrNull { it.name.equals(playingArtistPrimary, ignoreCase = true) }?.imageUrl
            ?.takeIf { it.isNotBlank() }
            ?: followedArtists.firstOrNull { it.name.equals(playingArtistPrimary, ignoreCase = true) }?.imageUrl
                ?.takeIf { it.isNotBlank() }
        state = state.copy(playingArtistImageUrl = quickMatch.orEmpty())
        if (quickMatch.isNullOrBlank() && catalog !== NoOpCatalogGateway) {
            val showcase = catalog.loadArtistShowcase(playingArtistPrimary)
            if (showcase != null && showcase.imageUrl.isNotBlank() &&
                effectiveState.currentTrack.artist.substringBefore(",").trim().equals(playingArtistPrimary, ignoreCase = true)
            ) {
                state = state.copy(playingArtistImageUrl = showcase.imageUrl)
            }
        }
    }

    LaunchedEffect(transientNotice) {
        if (!transientNotice.isNullOrBlank()) {
            delay(3_500L)
            transientNotice = null
        }
    }

    // Debounced AuraCore + Deezer search when Search view is active
    LaunchedEffect(searchQuery, state.activeRail, auraCoreInfo.connected) {
        if (state.activeRail != RailSection.SEARCH || searchQuery.isBlank()) {
            remoteCoreSearchTracks = emptyList()
            catalogSearchResults = CatalogSearchResults()
            isSearchingRemote = false
            return@LaunchedEffect
        }
        isSearchingRemote = true
        delay(260L)
        if (auraCoreInfo.connected) {
            auraCore.search(searchQuery).onSuccess { remoteCoreSearchTracks = it }
        }
        if (catalog !== NoOpCatalogGateway) {
            catalogSearchResults = catalog.searchCatalog(searchQuery)
        }
        isSearchingRemote = false
    }

    // Track listening stats per profile (synced via AuraSnapshot / AuraAmpBundle)
    var lastTrackedId by remember { mutableStateOf("") }
    LaunchedEffect(effectiveState.currentTrackId, effectivePlaying) {
        if (effectivePlaying && effectiveState.currentTrackId.isNotBlank() && effectiveState.currentTrackId != lastTrackedId) {
            lastTrackedId = effectiveState.currentTrackId
            userProfileStore.recordPlayback(deltaMs = 0L, trackStarted = true)
        }
    }
    LaunchedEffect(effectivePlaying) {
        if (!effectivePlaying) return@LaunchedEffect
        var ticks = 0
        while (true) {
            delay(10_000L)
            userProfileStore.recordPlayback(deltaMs = 10_000L, trackStarted = false)
            ticks++
            if (ticks % 6 == 0) {
                broadcastProfileBundle()
            }
        }
    }

    // Sync playback progress to AuraCore every 15s while playing
    LaunchedEffect(auraCoreInfo.connected, effectiveState.currentTrackId, effectivePlaying) {
        if (!auraCoreInfo.connected || !effectivePlaying) return@LaunchedEffect
        while (true) {
            delay(15_000L)
            auraCore.syncProgress(effectiveState.currentTrack, effectivePosMs, effectiveDurMs, playing = true)
        }
    }

    // Fetch synced/plain lyrics whenever Lyrics view OR Screensaver is active and currentTrack changes
    val currentTrackForLyrics = effectiveState.currentTrack
    LaunchedEffect(
        state.activeRail,
        state.isScreensaverActive,
        currentTrackForLyrics.id,
        currentTrackForLyrics.title,
        currentTrackForLyrics.artist,
    ) {
        if (state.activeRail != RailSection.LYRICS && !state.isScreensaverActive) return@LaunchedEffect
        lyricsResult = LyricsResult.Loading
        lyricsResult = lyricsFetcher.fetch(
            title = currentTrackForLyrics.title,
            artist = currentTrackForLyrics.artist,
            album = currentTrackForLyrics.album,
            durationSec = (effectiveDurMs / 1000L).toInt().takeIf { it > 0 } ?: currentTrackForLyrics.durationSec,
        )
    }

    val activeLyricLine = remember(lyricsResult, effectivePosMs) {
        val found = lyricsResult as? LyricsResult.Found ?: return@remember null
        if (found.synced.isNotEmpty()) {
            found.synced.lastOrNull { (it.timeMs ?: Long.MAX_VALUE) <= effectivePosMs }?.text
        } else {
            found.plain.firstOrNull { it.isNotBlank() }
        }
    }

    val likedTracks = remember(effectiveState.allTracks) {
        effectiveState.allTracks.filter { it.isLiked }
    }

    // Build live modular Top Widget cards + ephemeral ARTIST / ALBUM card while viewing them
    val isOverlayRailNow =
        effectiveState.activeRail == RailSection.SEARCH ||
            effectiveState.activeRail == RailSection.BROWSE ||
            effectiveState.activeRail == RailSection.NOTIFICATIONS ||
            effectiveState.activeRail == RailSection.MUSIC_VIDEOS ||
            effectiveState.activeRail == RailSection.LYRICS ||
            effectiveState.activeRail == RailSection.FOLLOWING ||
            effectiveState.activeRail == RailSection.PROFILE ||
            effectiveState.activeRail == RailSection.ABOUT

    val topWidgetCards = remember(
        pinnedWidgets,
        effectiveState,
        effectivePlaying,
        isRemoteCasting,
        connectedAuraPlay,
        remotePlayState,
        activeProfile,
        activeLyricLine,
        isOverlayRailNow,
        auraCoreInfo,
    ) {
        val curTrack = effectiveState.currentTrack
        val queue = effectiveState.activeQueueTracks
        val curIdx = queue.indexOfFirst { it.id == curTrack.id }
        val nextTrack = when {
            queue.isEmpty() -> null
            curIdx in 0 until queue.lastIndex -> queue[curIdx + 1]
            curIdx == queue.lastIndex && effectiveState.repeatMode == RepeatMode.ALL && queue.size > 1 -> queue.first()
            curIdx < 0 && queue.size > 1 -> queue[1]
            else -> null
        }
        val remainingCount = if (curIdx >= 0) (queue.size - curIdx - 1).coerceAtLeast(0) else queue.size

        buildList {
            // Ephemeral contextual card: appears when viewing an Artist (or Album) so TV/Desktop can navigate out easily,
            // and automatically disappears the instant the user activates any other widget/card!
            if (!isOverlayRailNow && effectiveState.activeContext.kind == ContextKind.ARTIST) {
                add(
                    TopWidgetCardData(
                        id = "ephemeral_artist",
                        widgetType = null,
                        eyebrow = "ARTIST",
                        title = effectiveState.artistName,
                        isActive = true,
                        isEphemeral = true,
                        ephemeralKind = "ARTIST",
                    )
                )
            } else if (!isOverlayRailNow && effectiveState.activeContext.kind == ContextKind.ALBUM) {
                add(
                    TopWidgetCardData(
                        id = "ephemeral_album",
                        widgetType = null,
                        eyebrow = "ALBUM",
                        title = effectiveState.openAlbumTitle.ifBlank { "Album" },
                        isActive = true,
                        isEphemeral = true,
                        ephemeralKind = "ALBUM",
                    )
                )
            }

            val effectiveWidgetTypes = if (effectiveState.isTvMode) {
                listOf(TopWidgetType.MINI_PLAYER, TopWidgetType.UP_NEXT, TopWidgetType.AUDIO_OUTPUT)
            } else {
                pinnedWidgets
            }
            effectiveWidgetTypes.forEach { type ->
                val isOnHome = !isOverlayRailNow && effectiveState.activeContext.kind == ContextKind.HOME
                when (type) {
                    TopWidgetType.UP_NEXT -> add(
                        TopWidgetCardData(
                            id = type.id,
                            widgetType = type,
                            eyebrow = "${t("Queue").uppercase()} · ${queue.size}",
                            title = if (nextTrack != null) "${t("Up Next")}: ${nextTrack.title}" else t("Queue is empty"),
                            isActive = (isOnHome && effectiveState.homeRightPane == HomeRightPane.QUEUE) ||
                                (!isOverlayRailNow && effectiveState.activeContext.kind == ContextKind.QUEUE),
                        )
                    )
                    TopWidgetType.AUDIO_OUTPUT -> {
                        val deviceEyebrow = if (isRemoteCasting) "REMOTEPLAY · LIVE" else t("Playing On").uppercase()
                        add(
                            TopWidgetCardData(
                                id = type.id,
                                widgetType = type,
                                eyebrow = deviceEyebrow,
                                title = effectiveState.activeOutput.name,
                                isActive = effectiveState.showOutputPicker ||
                                    (!isOverlayRailNow && effectiveState.activeContext.kind == ContextKind.SESSION),
                                isHighlighted = isRemoteCasting,
                                showBroadcast = isRemoteCasting,
                                showStatusDot = !isRemoteCasting,
                            )
                        )
                    }
                    TopWidgetType.ACTIVE_SOURCE -> add(
                        TopWidgetCardData(
                            id = type.id,
                            widgetType = type,
                            eyebrow = if (effectiveState.pinnedFavoritesId == PLAYLIST_LIKED) t("Favorites").uppercase() else t("Pinned Playlist").uppercase(),
                            title = t(effectiveState.pinnedFavoritesTitle),
                            isActive = isOnHome && effectiveState.homeRightPane == HomeRightPane.FAVORITES,
                        )
                    )
                    TopWidgetType.CHARTS -> add(
                        TopWidgetCardData(
                            id = type.id,
                            widgetType = type,
                            eyebrow = t("Top Charts").uppercase(),
                            title = t("Songs & Albums"),
                            isActive = (isOnHome && effectiveState.homeRightPane == HomeRightPane.CHARTS) ||
                                (!isOverlayRailNow && effectiveState.activeContext.kind == ContextKind.CHARTS),
                        )
                    )
                    TopWidgetType.MINI_PLAYER -> add(
                        TopWidgetCardData(
                            id = type.id,
                            widgetType = type,
                            eyebrow = if (effectivePlaying) t("Now Playing").uppercase() else t("Paused").uppercase(),
                            title = "${curTrack.title} • ${curTrack.artist}",
                            isActive = false,
                            isHighlighted = effectivePlaying,
                            showEqualizer = true,
                        )
                    )
                    TopWidgetType.REMOTE_PLAY -> {
                        val remoteCount = remotePlayState?.queueItems?.size ?: effectiveState.sessionTracks.size
                        val remoteTitle = when {
                            isRemoteCasting && remotePlayState?.playing == true ->
                                "Live • ${connectedAuraPlay?.name ?: "TV"}"
                            isRemoteCasting ->
                                "${connectedAuraPlay?.name ?: "TV"} • $remoteCount ${t("in queue")}"
                            remoteCount > 0 ->
                                "$remoteCount ${t("in queue")}"
                            else ->
                                t("Queue is empty")
                        }
                        add(
                            TopWidgetCardData(
                                id = type.id,
                                widgetType = type,
                                eyebrow = if (isRemoteCasting) "REMOTEPLAY · LIVE" else "REMOTEPLAY",
                                title = remoteTitle,
                                isActive = !isOverlayRailNow && effectiveState.activeContext.kind == ContextKind.SESSION,
                                isHighlighted = isRemoteCasting,
                                showBroadcast = true,
                            )
                        )
                    }
                    TopWidgetType.LYRICS -> add(
                        TopWidgetCardData(
                            id = type.id,
                            widgetType = type,
                            eyebrow = t("Lyrics").uppercase(),
                            title = activeLyricLine?.take(34) ?: t("Lyrics"),
                            isActive = effectiveState.activeRail == RailSection.LYRICS,
                        )
                    )
                    TopWidgetType.DISCOVER_MIX -> add(
                        TopWidgetCardData(
                            id = type.id,
                            widgetType = type,
                            eyebrow = t("Discover / Mix").uppercase(),
                            title = t("Shuffle Mix"),
                        )
                    )
                    TopWidgetType.RECENT_SOURCE -> add(
                        TopWidgetCardData(
                            id = type.id,
                            widgetType = type,
                            eyebrow = t("Recently Played").uppercase(),
                            title = effectiveState.previousContextTitle.ifBlank { "Trending · ${t("Home")}" },
                        )
                    )
                    TopWidgetType.SERVER_STATUS -> add(
                        TopWidgetCardData(
                            id = type.id,
                            widgetType = type,
                            eyebrow = t("Server & Sources").uppercase(),
                            title = if (auraCoreInfo.connected) "${auraCoreInfo.serverName} • ${auraCoreInfo.tracksCount} ${t("tracks")}" else "AuraCore",
                            isActive = !isOverlayRailNow && effectiveState.activeContext.kind == ContextKind.SERVER,
                            showStatusDot = true,
                        )
                    )
                    TopWidgetType.HOME_TRENDING -> add(
                        TopWidgetCardData(
                            id = type.id,
                            widgetType = type,
                            eyebrow = t("Home").uppercase(),
                            title = t("Browse"),
                            isActive = isOnHome && effectiveState.homeRightPane == HomeRightPane.OVERVIEW,
                        )
                    )
                }
            }
        }
    }

    val availableWidgetsToAdd = remember(pinnedWidgets) {
        TopWidgetType.entries.filterNot { it in pinnedWidgets }
    }

    val searchableTracks = remember(effectiveState.allTracks, remoteCoreSearchTracks, catalogSearchResults.tracks) {
        (remoteCoreSearchTracks + catalogSearchResults.tracks + effectiveState.allTracks).distinctBy { it.id }
    }
    val matchingTracks = remember(searchableTracks, searchQuery) {
        val q = searchQuery.trim()
        if (q.isEmpty()) searchableTracks.take(40)
        else searchableTracks.filter {
            it.title.contains(q, ignoreCase = true) ||
                it.artist.contains(q, ignoreCase = true) ||
                it.album.contains(q, ignoreCase = true)
        }
    }
    val matchingAlbums = remember(effectiveState.albums, effectiveState.chartsAlbums, catalogSearchResults.albums, searchQuery) {
        val allAlb = (catalogSearchResults.albums + effectiveState.albums + effectiveState.chartsAlbums).distinctBy { it.title.lowercase() }
        val q = searchQuery.trim()
        if (q.isEmpty()) allAlb
        else allAlb.filter { it.title.contains(q, ignoreCase = true) || it.artist.contains(q, ignoreCase = true) }
    }
    val matchingArtists = remember(searchableTracks, catalogSearchResults.artists, searchQuery) {
        val q = searchQuery.trim()
        val fromTracks = searchableTracks.groupBy { it.artist }.map { (artistName, tracks) ->
            ArtistSummary(
                name = artistName,
                imageUrl = tracks.firstOrNull { it.coverUrl.isNotBlank() }?.coverUrl.orEmpty(),
                artwork = paletteForKey(artistName),
                trackCount = tracks.size,
                albumCount = tracks.map { it.album }.distinct().size,
            )
        }
        (catalogSearchResults.artists + fromTracks)
            .distinctBy { it.name.lowercase() }
            .filter { q.isEmpty() || it.name.contains(q, ignoreCase = true) }
            .take(12)
    }

    fun activeTrackList(s: AuraDesktopState): List<TrackItem> = when (s.activeContext.kind) {
        ContextKind.HOME -> s.trendingTracks.ifEmpty { s.chartsTracks }
        ContextKind.ARTIST -> s.popularTracks
        ContextKind.QUEUE -> s.activeQueueTracks
        ContextKind.SESSION -> s.sessionTracks
        ContextKind.PLAYLIST -> s.playlistTracks
        ContextKind.CHARTS -> s.chartsTracks
        ContextKind.ALBUM -> s.openAlbumTracks
        ContextKind.SERVER -> s.localTracks.ifEmpty { s.libraryTracks.ifEmpty { s.popularTracks } }
    }

    fun sourceTitleForCurrentContext(s: AuraDesktopState): String = when (s.activeContext.kind) {
        ContextKind.HOME -> "Trending • Deezer"
        ContextKind.ARTIST -> s.artistName
        ContextKind.PLAYLIST -> when (s.selectedPlaylistId) {
            PLAYLIST_LIKED -> t("Liked Songs")
            PLAYLIST_LIBRARY -> s.playlistTitle
            else -> userPlaylists.firstOrNull { it.id == s.selectedPlaylistId }?.name ?: s.playlistTitle
        }
        ContextKind.CHARTS -> t("Top Charts")
        ContextKind.ALBUM -> s.openAlbumTitle.ifBlank { t("Album") }
        ContextKind.SESSION -> s.sessionTitle
        ContextKind.QUEUE -> s.activeSourceTitle
        ContextKind.SERVER -> "AuraCore • Library"
    }

    fun hydrateFromLocalAndLibrary(candidate: TrackItem): TrackItem {
        fun norm(title: String, artist: String): String =
            "${title.trim().lowercase()}|${artist.substringBefore(",").trim().lowercase()}"
        val key = norm(candidate.title, candidate.artist)
        val rawId = candidate.sourceRef.ifBlank { candidate.id.removePrefix("amc:") }

        // 1) Prefer live local file match if available
        if (candidate.localPath.isBlank() && state.localTracks.isNotEmpty()) {
            val localMatch = state.localTracks.firstOrNull { it.id == candidate.id }
                ?: state.localTracks.firstOrNull { norm(it.title, it.artist) == key }
            if (localMatch != null && localMatch.localPath.isNotBlank()) {
                return candidate.copy(
                    localPath = localMatch.localPath,
                    coverUrl = candidate.coverUrl.ifBlank { localMatch.coverUrl },
                    origin = "local",
                )
            }
        }

        // 2) Match against live AuraMusicEngine library (fixes playlist items with stale proxy ports or legacy IDs)
        if (state.libraryTracks.isNotEmpty()) {
            val libMatch = state.libraryTracks.firstOrNull { it.id == candidate.id }
                ?: state.libraryTracks.firstOrNull { it.id.removePrefix("amc:") == rawId || it.sourceRef == rawId }
                ?: state.libraryTracks.firstOrNull { norm(it.title, it.artist) == key }
            if (libMatch != null) {
                return candidate.copy(
                    streamUrl = libMatch.streamUrl.ifBlank { candidate.streamUrl },
                    coverUrl = libMatch.coverUrl.ifBlank { candidate.coverUrl },
                    qualityLabel = libMatch.qualityLabel.ifBlank { candidate.qualityLabel },
                    origin = "amc",
                    sourceRef = libMatch.sourceRef.ifBlank { rawId },
                )
            }
        }

        // 3) Match against connected media servers (Plex / Jellyfin / Emby)
        if (candidate.streamUrl.isBlank() && state.mediaServerTracks.isNotEmpty()) {
            val srvMatch = state.mediaServerTracks.firstOrNull { it.id == candidate.id }
                ?: state.mediaServerTracks.firstOrNull { norm(it.title, it.artist) == key }
            if (srvMatch != null && srvMatch.streamUrl.isNotBlank()) {
                return candidate.copy(
                    streamUrl = srvMatch.streamUrl,
                    coverUrl = candidate.coverUrl.ifBlank { srvMatch.coverUrl },
                    origin = srvMatch.origin,
                )
            }
        }

        return candidate
    }

    fun playTrackInContext(track: TrackItem, queueOverride: List<TrackItem>? = null, sourceLabelOverride: String? = null) {
        val rawList = queueOverride ?: activeTrackList(effectiveState).let { active ->
            if (active.any { it.id == track.id }) active else listOf(track) + active
        }
        val list = rawList.map(::hydrateFromLocalAndLibrary)
        val idx = list.indexOfFirst { it.id == track.id }.coerceAtLeast(0)
        val hydratedTrack = list.getOrNull(idx) ?: hydrateFromLocalAndLibrary(track)
        val sourceTitle = sourceLabelOverride ?: sourceTitleForCurrentContext(effectiveState)
        val sourceCtxId = if (effectiveState.activeContext.kind == ContextKind.QUEUE) {
            effectiveState.activeSourceContextId
        } else {
            effectiveState.activeContextId
        }
        state = state.copy(
            currentTrackId = hydratedTrack.id,
            activeTrackOverride = hydratedTrack,
            activeQueueTracks = list,
            activeSourceTitle = sourceTitle,
            activeSourceContextId = sourceCtxId,
        )

        if (isRemoteCasting) {
            auraPlay.handoffQueue(list, startIndex = idx, positionMs = 0L)
            return
        }

        // 1) Local file plays directly via libVLC
        if (hydratedTrack.localPath.isNotBlank()) {
            engine.setQueue(list, startIndex = idx, autoPlay = true)
            return
        }

        // 2) AuraMusicEngine / AuraCore track: ALWAYS verify the proxy URL belongs to the LIVE proxy instance!
        val isAmcTrack = hydratedTrack.origin.equals("amc", ignoreCase = true) || hydratedTrack.id.startsWith("amc:")
        if (isAmcTrack) {
            if (auraCore.isLiveProxyUrl(hydratedTrack.streamUrl)) {
                engine.setQueue(list, startIndex = idx, autoPlay = true)
                return
            }
            scope.launch {
                transientNotice = "Laster fra AuraMusicEngine…"
                val proxiedUrl = auraCore.resolveTrackStreamUrl(hydratedTrack)
                if (proxiedUrl.isNotBlank()) {
                    val resolvedTrack = hydratedTrack.copy(streamUrl = proxiedUrl)
                    val updatedQueue = list.map { if (it.id == hydratedTrack.id) resolvedTrack else it }
                    state = state.copy(activeQueueTracks = updatedQueue, activeTrackOverride = resolvedTrack)
                    transientNotice = null
                    engine.setQueue(updatedQueue, startIndex = idx, autoPlay = true)
                } else {
                    transientNotice = "Kunne ikke åpne AuraMusicEngine-sporet — sjekk AuraCore-tilkoblingen."
                    engine.setQueue(list, startIndex = idx, autoPlay = false)
                }
            }
            return
        }

        // 3) Plex / Jellyfin / Emby or other direct media server URLs play immediately
        val isDirectExternalServer = hydratedTrack.streamUrl.isNotBlank() &&
            !hydratedTrack.origin.equals("deezer", ignoreCase = true) &&
            !hydratedTrack.origin.equals("itunes", ignoreCase = true) &&
            !hydratedTrack.origin.equals("spotify", ignoreCase = true) &&
            !hydratedTrack.streamUrl.startsWith("http://127.0.0.1:")
        if (isDirectExternalServer) {
            engine.setQueue(list, startIndex = idx, autoPlay = true)
            return
        }

        // 4) Deezer / Eclipse / iTunes / Spotify-matched: always resolve at user's chosen PreferredAudioQuality
        scope.launch {
            val targetQuality = activeProfile.preferredQuality
            transientNotice = if (eclipseStatus.connected) {
                "Laster ${targetQuality.label} via Deezer / Eclipse…"
            } else {
                "Laster forhåndsvisning…"
            }
            val resolved = catalog.resolveStreamWithQuality(hydratedTrack, targetQuality)
            if (resolved.url.isNotBlank()) {
                val resolvedTrack = hydratedTrack.copy(
                    streamUrl = resolved.url,
                    qualityLabel = resolved.formatLabel.ifBlank { hydratedTrack.qualityLabel },
                )
                val updatedQueue = list.map { if (it.id == hydratedTrack.id) resolvedTrack else it }
                state = state.copy(activeQueueTracks = updatedQueue, activeTrackOverride = resolvedTrack)
                transientNotice = null
                engine.setQueue(updatedQueue, startIndex = idx, autoPlay = true)
            } else {
                // Last-resort fallback: if AuraCore is connected, check if the track exists in AuraMusicEngine
                val amcFallback = if (auraCoreInfo.connected) auraCore.resolveTrackStreamUrl(hydratedTrack) else ""
                if (amcFallback.isNotBlank()) {
                    val resolvedTrack = hydratedTrack.copy(streamUrl = amcFallback, origin = "amc")
                    val updatedQueue = list.map { if (it.id == hydratedTrack.id) resolvedTrack else it }
                    state = state.copy(activeQueueTracks = updatedQueue, activeTrackOverride = resolvedTrack)
                    transientNotice = null
                    engine.setQueue(updatedQueue, startIndex = idx, autoPlay = true)
                } else {
                    transientNotice = "Ingen lydstrøm funnet — koble til Deezer ARL (Eclipse), AuraCore eller åpne lokal fil (Cmd+O)."
                    engine.setQueue(list, startIndex = idx, autoPlay = false)
                }
            }
        }
    }

    fun playAdjacentInQueue(delta: Int) {
        val queue = effectiveState.activeQueueTracks
        if (queue.isEmpty()) {
            if (delta > 0) engine.next() else engine.previous()
            return
        }
        val curIdx = queue.indexOfFirst { it.id == effectiveState.currentTrackId }.coerceAtLeast(0)
        val targetIdx = if (effectiveShuffle && queue.size > 1) {
            (queue.indices - curIdx).random()
        } else {
            val raw = curIdx + delta
            when {
                raw in queue.indices -> raw
                effectiveRepeat == RepeatMode.ALL -> (raw + queue.size) % queue.size
                else -> raw.coerceIn(0, queue.lastIndex)
            }
        }
        val target = queue[targetIdx]
        playTrackInContext(target, queueOverride = queue, sourceLabelOverride = effectiveState.activeSourceTitle)
    }

    // If libVLC auto-advances on track finish to an unresolved Deezer/AMC/stale-proxy track, resolve & play it immediately
    LaunchedEffect(engineTrack?.id, engineStatus) {
        if (isRemoteCasting) return@LaunchedEffect
        val tr = engineTrack ?: return@LaunchedEffect
        val needsResolve = tr.localPath.isBlank() && (
            tr.streamUrl.isBlank() ||
                (tr.streamUrl.startsWith("http://127.0.0.1:") && !auraCore.isLiveProxyUrl(tr.streamUrl)) ||
                ((tr.origin.equals("amc", ignoreCase = true) || tr.id.startsWith("amc:")) && !auraCore.isLiveProxyUrl(tr.streamUrl))
            )
        if (needsResolve && (engineStatus == PlaybackStatus.ERROR || engineStatus == PlaybackStatus.IDLE)) {
            playTrackInContext(tr, queueOverride = effectiveQueueTracks, sourceLabelOverride = effectiveState.activeSourceTitle)
        }
    }

    fun openHomeRightPane(pane: HomeRightPane) {
        val alreadyShowing = !isOverlayRailNow &&
            state.activeContextId == "home_trending" &&
            state.homeRightPane == pane
        val nextPane = if (alreadyShowing && pane != HomeRightPane.OVERVIEW) HomeRightPane.OVERVIEW else pane
        val pushHistory = state.activeContextId != "home_trending"
        state = state.copy(
            historyBack = if (pushHistory) state.historyBack + state.activeContextId else state.historyBack,
            historyForward = if (pushHistory) emptyList() else state.historyForward,
            activeContextId = "home_trending",
            activeRail = RailSection.HOME,
            homeRightPane = nextPane,
            showOutputPicker = false,
            showQuickPlaylistPicker = false,
            showEqualizerPopover = false,
            isEditingWidgets = false,
        )
    }

    fun moveQueueItem(from: Int, to: Int) {
        val current = effectiveState.activeQueueTracks.toMutableList()
        if (from !in current.indices || to !in current.indices || from == to) return
        val item = current.removeAt(from)
        current.add(to, item)
        state = state.copy(activeQueueTracks = current)
    }

    fun playNextInQueue(index: Int) {
        val current = effectiveState.activeQueueTracks.toMutableList()
        if (index !in current.indices) return
        val curIdx = current.indexOfFirst { it.id == effectiveState.currentTrackId }
        val item = current.removeAt(index)
        val insertAt = if (curIdx >= 0) {
            val adjustedCur = if (index < curIdx) curIdx - 1 else curIdx
            (adjustedCur + 1).coerceIn(0, current.size)
        } else {
            0
        }
        current.add(insertAt, item)
        state = state.copy(activeQueueTracks = current)
        transientNotice = "«${item.title}» spilles neste"
    }

    fun removeLocalQueueItem(index: Int) {
        if (isRemoteCasting) {
            auraPlay.removeFromQueue(index)
            return
        }
        val current = effectiveState.activeQueueTracks.toMutableList()
        if (index !in current.indices || current.size <= 1) return
        current.removeAt(index)
        state = state.copy(activeQueueTracks = current)
    }

    fun switchContext(targetId: String) {
        val targetKind = state.contexts.firstOrNull { it.id == targetId }?.kind
        val mappedRail = when (targetKind) {
            ContextKind.HOME -> RailSection.HOME
            ContextKind.PLAYLIST -> RailSection.PLAYLISTS
            ContextKind.SERVER -> RailSection.AUDIO
            else -> RailSection.LIBRARY
        }
        val pushHistory = targetId != state.activeContextId
        val prevTitle = if (pushHistory) sourceTitleForCurrentContext(effectiveState) else state.previousContextTitle
        val prevId = if (pushHistory) state.activeContextId else state.previousContextId
        state = state.copy(
            historyBack = if (pushHistory) state.historyBack + state.activeContextId else state.historyBack,
            historyForward = if (pushHistory) emptyList() else state.historyForward,
            previousContextTitle = prevTitle,
            previousContextId = prevId,
            activeContextId = targetId,
            activeRail = mappedRail,
            showOutputPicker = false,
            showEqualizerPopover = false,
            isEditingWidgets = false,
        )
    }

    fun closeContext(tabId: String) {
        val remaining = state.contexts.filterNot { it.id == tabId && it.closable }
        val nextActive = if (state.activeContextId == tabId) {
            remaining.firstOrNull()?.id ?: "artist_weeknd"
        } else {
            state.activeContextId
        }
        state = state.copy(contexts = remaining, activeContextId = nextActive)
    }

    fun openLocalFiles() {
        val picker = onPickLocalAudioFiles ?: return
        scope.launch {
            val loaded = picker()
            if (loaded.isEmpty()) return@launch
            val combined = (loaded + state.localTracks).distinctBy { it.id }
            state = state.copy(
                localTracks = combined,
                playlistTitle = t("Local Files (libVLC)"),
                playlistTracks = combined,
                activeContextId = "playlist_gold",
                activeRail = RailSection.PLAYLISTS,
            )
            playTrackInContext(loaded.first(), queueOverride = combined)
        }
    }

    fun openLocalFolder() {
        val picker = onPickLocalAudioFolder ?: return
        scope.launch {
            val loaded = picker()
            if (loaded.isEmpty()) return@launch
            val combined = (loaded + state.localTracks).distinctBy { it.id }
            state = state.copy(
                localTracks = combined,
                playlistTitle = t("AuraLibrary (Local Folder)"),
                playlistTracks = combined,
                activeContextId = "playlist_gold",
                activeRail = RailSection.PLAYLISTS,
            )
            playTrackInContext(loaded.first(), queueOverride = combined)
        }
    }

    fun toggleLikeById(trackId: String) {
        var toggledTrack: TrackItem? = null
        fun toggleList(list: List<TrackItem>): List<TrackItem> = list.map { tr ->
            if (tr.id == trackId) {
                val liked = !tr.isLiked
                tr.copy(isLiked = liked, likesCount = (tr.likesCount + if (liked) 1 else -1).coerceAtLeast(0))
                    .also { toggledTrack = it }
            } else {
                tr
            }
        }
        val updatedActiveOverride = state.activeTrackOverride?.let { cur ->
            if (cur.id == trackId) {
                val liked = !cur.isLiked
                cur.copy(isLiked = liked, likesCount = (cur.likesCount + if (liked) 1 else -1).coerceAtLeast(0))
                    .also { toggledTrack = it }
            } else cur
        }
        val updatedQueue = toggleList(state.activeQueueTracks)
        val updatedSyncedLikes = toggledTrack?.let { toggled ->
            if (toggled.isLiked) {
                (listOf(toggled) + state.syncedLikedTracks).distinctBy { it.id }
            } else {
                state.syncedLikedTracks.filterNot { it.id == trackId }
            }
        } ?: state.syncedLikedTracks
        state = state.copy(
            activeTrackOverride = updatedActiveOverride,
            activeQueueTracks = updatedQueue,
            syncedLikedTracks = updatedSyncedLikes,
            trendingTracks = toggleList(state.trendingTracks),
            popularTracks = toggleList(state.popularTracks),
            sessionTracks = toggleList(state.sessionTracks),
            playlistTracks = toggleList(state.playlistTracks),
            chartsTracks = toggleList(state.chartsTracks),
            openAlbumTracks = toggleList(state.openAlbumTracks),
            libraryTracks = toggleList(state.libraryTracks),
            localTracks = toggleList(state.localTracks),
            newRelease = if (state.newRelease?.id == trackId) {
                state.newRelease?.copy(isLiked = !state.newRelease!!.isLiked)?.also { toggledTrack = it }
            } else {
                state.newRelease
            },
        )
        toggledTrack?.let { tr ->
            scope.launch { auraCore.syncLike(tr, tr.isLiked) }
        }
    }

    fun appendTrackToQueue(rawTrack: TrackItem) {
        val hydrated = hydrateFromLocalAndLibrary(rawTrack)
        if (isRemoteCasting) {
            auraPlay.addToQueue(hydrated, playNext = false)
            transientNotice = "${t("Added to queue")}: ${hydrated.title}"
            return
        }
        scope.launch {
            val quality = userProfileStore.activeProfile.value.preferredQuality
            val ready = if (hydrated.streamUrl.isBlank() && hydrated.localPath.isBlank()) {
                val resolved = runCatching { catalog.resolveStreamUrl(hydrated, quality) }.getOrDefault("")
                if (resolved.isNotBlank()) hydrated.copy(streamUrl = resolved) else hydrated
            } else {
                hydrated
            }
            val currentQueue = effectiveState.activeQueueTracks.toMutableList()
            if (currentQueue.isEmpty()) {
                engine.setQueue(listOf(ready), startIndex = 0, autoPlay = true)
                state = state.copy(
                    currentTrackId = ready.id,
                    activeTrackOverride = ready,
                    activeQueueTracks = listOf(ready),
                )
            } else {
                currentQueue.add(ready.copy(number = currentQueue.size + 1))
                engine.updateQueueKeepingCurrent(currentQueue)
                state = state.copy(activeQueueTracks = currentQueue)
            }
            auraPlay.notifyLocalPlaybackChanged()
            transientNotice = "${t("Added to queue")}: ${ready.title}"
        }
    }

    fun applyEditedLocalMetadata(track: TrackItem, newTitle: String, newArtist: String, newAlbum: String) {
        val cleanTitle = newTitle.trim().ifBlank { track.title }
        val cleanArtist = newArtist.trim().ifBlank { track.artist }
        val cleanAlbum = newAlbum.trim()
        if (track.localPath.isNotBlank()) {
            LocalMetadataStore.save(track.localPath, EditableTrackMetadata(cleanTitle, cleanArtist, cleanAlbum))
        }
        fun patch(list: List<TrackItem>): List<TrackItem> = list.map { t ->
            if (t.id == track.id || (track.localPath.isNotBlank() && t.localPath == track.localPath)) {
                t.copy(title = cleanTitle, artist = cleanArtist, album = cleanAlbum)
            } else {
                t
            }
        }
        val patchedQueue = patch(state.activeQueueTracks)
        val patchedEngineQueue = patch(engineQueue)
        if (patchedEngineQueue.isNotEmpty()) {
            engine.updateQueueKeepingCurrent(patchedEngineQueue)
        }
        playlistStore.updateTrackMetadata(track.id, cleanTitle, cleanArtist, cleanAlbum)
        state = state.copy(
            localTracks = patch(state.localTracks),
            playlistTracks = patch(state.playlistTracks),
            activeQueueTracks = patchedQueue,
            syncedLikedTracks = patch(state.syncedLikedTracks),
            activeTrackOverride = state.activeTrackOverride?.let { cur ->
                if (cur.id == track.id) cur.copy(title = cleanTitle, artist = cleanArtist, album = cleanAlbum) else cur
            },
        )
        editingMetadataTrack = null
        transientNotice = t("Saved metadata for %s", cleanTitle)
    }

    val contextMenuActions = AuraTrackContextActions(
        onAddToQueue = ::appendTrackToQueue,
        onToggleFavorite = { tr -> toggleLikeById(tr.id) },
        playlists = userPlaylists,
        onAddToPlaylist = { plId, tr ->
            playlistStore.addTrack(plId, tr)
            scope.launch { auraCore.syncPlaylistItem(plId, tr, isDelete = false) }
            val plName = userPlaylists.firstOrNull { it.id == plId }?.name ?: t("Playlists")
            transientNotice = t("Added %s to %s", tr.title, plName)
        },
        onCreatePlaylistAndAdd = { name, tr ->
            playlistStore.createPlaylist(name)?.let { created ->
                playlistStore.addTrack(created.id, tr)
                scope.launch {
                    auraCore.syncPlaylist(created, isDelete = false)
                    auraCore.syncPlaylistItem(created.id, tr, isDelete = false)
                }
                transientNotice = t("Added %s to %s", tr.title, created.name)
            }
        },
        onViewArtist = { artistName -> openArtistShowcase(artistName) },
        isArtistFollowed = { artistName ->
            val primary = artistName.substringBefore(",").trim()
            followedArtists.any { it.name.equals(primary, ignoreCase = true) || it.name.equals(artistName.trim(), ignoreCase = true) }
        },
        onToggleFollowArtist = { artistName, coverUrl ->
            val primary = artistName.substringBefore(",").trim().ifBlank { artistName.trim() }
            val artist = FollowedArtist(primary, coverUrl)
            val nowFollowing = userProfileStore.toggleFollowArtist(artist)
            scope.launch { auraCore.syncFollow(artist, nowFollowing) }
            transientNotice = if (nowFollowing) "${t("Following")} $primary" else "${t("Unfollowed")} $primary"
        },
        onEditLocalMetadata = { tr -> editingMetadataTrack = tr },
    )

    val serverExtraActions = no.aura.amp.desktop.ui.screens.ServerExtraActions(
        onReconnectCore = {
            scope.launch {
                isBusyCore = true
                coreFeedback = "Sjekker og kobler til AuraServer på nytt…"
                auraCore.reconnect().onSuccess { info ->
                    auraCore.loadLibrary().onSuccess { lib ->
                        applyAuraCoreLibrary(lib)
                        syncBundleWithAuraCore()
                        coreFeedback = "Tilkoblet ${info.serverName} (${lib.tracks.size} låter)."
                    }.onFailure { err ->
                        coreFeedback = "Tilkoblet ${info.serverName}, men bibliotek feilet: ${err.message}"
                    }
                }.onFailure { err -> coreFeedback = err.message ?: "Kunne ikke koble til AuraServer." }
                isBusyCore = false
            }
        },
        onToggleAuraSync = { enabled -> auraCore.setSyncEnabled(enabled) },
        onConnectPairedDevice = { peer -> auraPlay.connectPaired(peer.deviceId) { switchContext("session_remote") } },
    )

    val scaffoldCallbacks = DesktopScaffoldCallbacks(
        onConnectSpotify = {
            scope.launch {
                isBusySpotify = true
                spotifyImport.startOAuthLogin().onSuccess { st ->
                    spotifyImport.fetchPlaylists().onSuccess { list ->
                        spotifyFeedback = "Tilkoblet som ${st.userName} • ${list.size} spillelister"
                    }
                }.onFailure { err -> spotifyFeedback = err.message ?: "Spotify feilet." }
                isBusySpotify = false
            }
        },
        onDisconnectSpotify = {
            spotifyImport.disconnect()
            spotifyFeedback = "Koblet fra Spotify."
        },
        onImportSpotifyPlaylist = { idOrUrl, name ->
            launchSpotifyPlaylistImport(
                scope = scope,
                fallbackName = name,
                playlistIdOrUrl = idOrUrl,
                spotifyImport = spotifyImport,
                catalog = catalog,
                playlistStore = playlistStore,
                auraCore = auraCore,
                onBusy = { isBusySpotify = it },
                onFeedback = { spotifyFeedback = it },
                onCreated = { id -> state = state.copy(selectedPlaylistId = id) },
            )
        },
        onImportSpotifyLiked = {
            launchSpotifyLikedImport(
                scope = scope,
                spotifyImport = spotifyImport,
                catalog = catalog,
                playlistStore = playlistStore,
                onBusy = { isBusySpotify = it },
                onFeedback = { spotifyFeedback = it },
                onCreated = { id -> state = state.copy(selectedPlaylistId = id) },
            )
        },
        onSelectOutput = { deviceId ->
            handleSelectOutput(
                deviceId = deviceId,
                mergedOutputs = mergedOutputs,
                selectedSonosId = selectedSonosId,
                isRemoteCasting = isRemoteCasting,
                effectiveState = effectiveState,
                effectivePosMs = effectivePosMs,
                engine = engine,
                auraPlay = auraPlay,
                onSetSonosId = { selectedSonosId = it },
                onUpdateDevices = { state = state.copy(outputDevices = it, showOutputPicker = false) },
            )
        },
        onPairCore = { baseUrl, code ->
            scope.launch {
                isBusyCore = true
                auraCore.claimCode(baseUrl, code).onSuccess { info ->
                    auraCore.loadLibrary().onSuccess(::applyAuraCoreLibrary)
                    syncBundleWithAuraCore()
                    coreFeedback = "Paret med ${info.serverName}."
                }.onFailure { err -> coreFeedback = err.message ?: "Paring feilet." }
                isBusyCore = false
            }
        },
        onSyncCore = {
            scope.launch {
                if (!syncSnapshot.enabled) {
                    coreFeedback = "AuraSync er slått av."
                    return@launch
                }
                isBusyCore = true
                coreFeedback = performManualAuraSync(
                    auraCore = auraCore,
                    auraPlay = auraPlay,
                    auraCoreInfo = auraCoreInfo,
                    pairedCount = pairedAuraPlay.size,
                    likesCount = (state.syncedLikedTracks + state.allTracks.filter { it.isLiked }).distinctBy { it.id }.size,
                    playlistsCount = playlistStore.playlists.value.size,
                    followedCount = userProfileStore.followedArtists.value.size,
                    onApplyLibrary = ::applyAuraCoreLibrary,
                    onSyncBundle = ::syncBundleWithAuraCore,
                )
                isBusyCore = false
            }
        },
        onUnpairCore = {
            scope.launch {
                auraCore.unpair()
                coreFeedback = no.aura.amp.desktop.i18n.t("Not paired")
            }
        },
        onCreateSystemBackup = {
            scope.launch {
                isBusyCore = true
                auraCore.createSystemBackup(buildCurrentSnapshot(updatedAt = currentTimeMillis())).onSuccess {
                    coreFeedback = no.aura.amp.desktop.i18n.t("System backup saved.")
                }.onFailure { err -> coreFeedback = err.message ?: "Backup failed." }
                isBusyCore = false
            }
        },
        onRefreshTransferSources = {
            scope.launch {
                localHandoffApps = runCatching { auraPlay.discoverLocalHandoffApps() }.getOrDefault(emptyList())
                auraPlay.scan()
                discoveredCoreServers = auraCore.discoverServers()
            }
        },
        onTransferFromApp = { packageId ->
            scope.launch {
                isBusyCore = true
                auraPlay.importFromLocalApp(packageId).onSuccess { snap ->
                    lastBundleUpdatedAt = 0L
                    applyIncomingSnapshot(snap)
                    coreFeedback = no.aura.amp.desktop.i18n.t("Transfer complete!")
                }.onFailure { err -> coreFeedback = err.message ?: "Transfer failed." }
                isBusyCore = false
            }
        },
        onTransferFromDevice = { peer ->
            scope.launch {
                isBusyCore = true
                auraPlay.connectPaired(peer.deviceId) { auraPlay.syncSnapshotsWithAllPeers() }
                coreFeedback = no.aura.amp.desktop.i18n.t("Transfer complete!")
                isBusyCore = false
            }
        },
        onTransferFromCore = {
            scope.launch {
                isBusyCore = true
                lastBundleUpdatedAt = 0L
                auraCore.loadLibrary().onSuccess(::applyAuraCoreLibrary)
                syncBundleWithAuraCore()
                coreFeedback = no.aura.amp.desktop.i18n.t("Transfer complete!")
                isBusyCore = false
            }
        },
        onSaveDeezerArl = { arl ->
            scope.launch {
                isBusyEclipse = true
                catalog.validateAndSaveArl(arl).onSuccess {
                    broadcastProfileBundle(arlOverride = arl.trim())
                    eclipseFeedback = "Deezer ARL tilkoblet og synkronisert!"
                }.onFailure { err -> eclipseFeedback = err.message ?: "Ugyldig Deezer ARL." }
                isBusyEclipse = false
            }
        },
        onClearDeezerArl = {
            scope.launch {
                catalog.clearArl()
                eclipseFeedback = "Deezer ARL fjernet."
            }
        },
        onStartPlexPin = {
            scope.launch {
                isBusyMediaServer = true
                mediaServers.startPlexPin().onSuccess { pin -> plexPin = pin; mediaServerFeedback = "Plex PIN: ${pin.code}" }
                    .onFailure { err -> mediaServerFeedback = err.message ?: "Plex PIN feilet." }
                isBusyMediaServer = false
            }
        },
        onPollPlexPin = { pinId ->
            scope.launch {
                isBusyMediaServer = true
                mediaServers.pollPlexPin(pinId).onSuccess { st -> plexPin = null; mediaServerFeedback = st.statusMessage }
                    .onFailure { err -> mediaServerFeedback = err.message ?: "Plex PIN ikke godkjent." }
                isBusyMediaServer = false
            }
        },
        onConnectJellyfin = { url, user, pass ->
            scope.launch {
                isBusyMediaServer = true
                mediaServers.connectJellyfin(url, user, pass).onSuccess { mediaServerFeedback = it.statusMessage }
                    .onFailure { err -> mediaServerFeedback = err.message ?: "Jellyfin feilet." }
                isBusyMediaServer = false
            }
        },
        onConnectEmby = { url, user, pass ->
            scope.launch {
                isBusyMediaServer = true
                mediaServers.connectEmby(url, user, pass).onSuccess { mediaServerFeedback = it.statusMessage }
                    .onFailure { err -> mediaServerFeedback = err.message ?: "Emby feilet." }
                isBusyMediaServer = false
            }
        },
        onDisconnectMediaServer = { kind ->
            scope.launch {
                mediaServers.disconnect(kind)
                mediaServerFeedback = "Koblet fra ${kind.label}."
            }
        },
    )

    AuraAmpDesktopTheme {
        CompositionLocalProvider(
            LocalAuraTrackContextActions provides contextMenuActions,
            no.aura.amp.desktop.ui.screens.LocalServerExtraActions provides serverExtraActions,
        ) {
        AuraScaffold(
            state = effectiveState,
            searchQuery = searchQuery,
            isSearchingRemote = isSearchingRemote,
            matchingArtists = matchingArtists,
            matchingAlbums = matchingAlbums,
            matchingTracks = matchingTracks,
            lyricsResult = lyricsResult,
            activeLyricLine = activeLyricLine,
            userPlaylists = userPlaylists,
            likedTracks = likedTracks,
            profiles = profiles,
            activeProfile = activeProfile,
            followedArtists = followedArtists,
            syncSnapshot = syncSnapshot,
            trendingArtists = state.trendingArtists,
            topWidgetCards = topWidgetCards,
            availableWidgetsToAdd = availableWidgetsToAdd,
            equalizerState = equalizerState,
            releaseAlerts = releaseAlerts,
            isRefreshingAlerts = isRefreshingAlerts,
            browseSelectedGenre = browseSelectedGenre,
            browseGenreTracks = browseGenreTracks,
            isLoadingBrowseGenre = isLoadingBrowseGenre,
            browseNewReleases = browseNewReleases,
            spotifyStatus = spotifyStatus,
            spotifyPlaylists = spotifyPlaylists,
            spotifyFeedback = spotifyFeedback,
            isBusySpotify = isBusySpotify,
            discoveredCoreServers = discoveredCoreServers,
            isBusyCore = isBusyCore,
            coreFeedback = coreFeedback,
            eclipseStatus = eclipseStatus,
            eclipseFeedback = eclipseFeedback,
            isBusyEclipse = isBusyEclipse,
            plexStatus = plexStatus,
            jellyfinStatus = jellyfinStatus,
            embyStatus = embyStatus,
            plexPin = plexPin,
            mediaServerFeedback = mediaServerFeedback,
            isBusyMediaServer = isBusyMediaServer,
            discoveredAuraPlay = discoveredAuraPlay,
            auraPlayStatus = auraPlayStatus,
            auraPlayReceiverReady = auraPlayReceiverReady,
            isAuraPlayConnected = isRemoteCasting,
            pendingSas = pendingSas,
            isVlcAvailable = engine.isEngineAvailable,
            onSearchQueryChange = { searchQuery = it },
            onSelectSearchArtist = { artist -> openArtistShowcase(artist.name) },
            onOpenArtistByName = { name -> openArtistShowcase(name) },
            onOpenArtistWithId = { name, id -> openArtistShowcase(name, id) },
            onSelectHeroIndex = { idx -> state = state.copy(activeHeroIndex = idx) },
            onSelectHomeRightPane = { pane -> state = state.copy(homeRightPane = pane) },
            onPinFavoritesSource = { id, title ->
                state = state.copy(pinnedFavoritesId = id, pinnedFavoritesTitle = title)
                transientNotice = "Festet «$title» til toppkortet"
            },
            onMoveQueueItem = ::moveQueueItem,
            onPlayNextInQueue = ::playNextInQueue,
            onRemoveLocalQueueItem = ::removeLocalQueueItem,
            onToggleQuickPlaylistPicker = {
                state = state.copy(
                    showQuickPlaylistPicker = !state.showQuickPlaylistPicker,
                    showOutputPicker = false,
                    showEqualizerPopover = false,
                )
            },
            onToggleEqualizerPopover = {
                state = state.copy(
                    showEqualizerPopover = !state.showEqualizerPopover,
                    showOutputPicker = false,
                    showQuickPlaylistPicker = false,
                )
            },
            onToggleEqEnabled = { enabled ->
                equalizerStore.setEnabled(enabled)
                transientNotice = if (enabled) "Equalizer aktivert" else "Equalizer av"
            },
            onSelectEqPreset = { presetId ->
                equalizerStore.selectPreset(presetId)
            },
            onSetEqPreamp = { db ->
                equalizerStore.setPreamp(db)
            },
            onSetEqBand = { idx, db ->
                equalizerStore.setBand(idx, db)
            },
            onSaveEqPreset = { name ->
                equalizerStore.saveCustomPreset(name)?.let { saved ->
                    transientNotice = "Lagret EQ-preset «${saved.name}»"
                }
            },
            onDeleteEqPreset = { presetId ->
                equalizerStore.deleteCustomPreset(presetId)
                transientNotice = "Slettet EQ-preset"
            },
            onResetEqFlat = {
                equalizerStore.resetFlat()
                transientNotice = "Equalizer nullstilt (Flat)"
            },
            onRefreshAlerts = { refreshReleaseAlerts(followedArtists) },
            onMarkAllAlertsRead = {
                seenAlertIds = seenAlertIds + releaseAlerts.map { it.id }
                releaseAlerts = releaseAlerts.map { it.copy(isUnread = false) }
                transientNotice = "Alle varsler markert som lest"
            },
            onSelectBrowseGenre = { genre ->
                browseSelectedGenre = genre
                if (genre == null) {
                    browseGenreTracks = emptyList()
                    isLoadingBrowseGenre = false
                } else {
                    scope.launch {
                        isLoadingBrowseGenre = true
                        browseGenreTracks = catalog.fetchGenreTracks(genre.id, limit = 24)
                        isLoadingBrowseGenre = false
                    }
                }
            },
            onConnectSpotify = scaffoldCallbacks.onConnectSpotify,
            onDisconnectSpotify = scaffoldCallbacks.onDisconnectSpotify,
            onImportSpotifyPlaylist = scaffoldCallbacks.onImportSpotifyPlaylist,
            onImportSpotifyLiked = scaffoldCallbacks.onImportSpotifyLiked,
            onToggleQueuePanel = { openHomeRightPane(HomeRightPane.QUEUE) },
            onOpenRemotePlaySession = { switchContext("session_remote") },
            onToggleFollowArtistItem = { artist ->
                val nowFollowing = userProfileStore.toggleFollowArtist(artist)
                scope.launch { auraCore.syncFollow(artist, nowFollowing) }
                transientNotice = if (nowFollowing) "Følger nå ${artist.name}" else "Sluttet å følge ${artist.name}"
            },
            onSwitchProfile = { profileId ->
                userProfileStore.switchProfile(profileId)
                auraCore.setActiveProfileId(profileId)
                transientNotice = "Byttet til ${userProfileStore.activeProfile.value.name}"
                if (auraCoreInfo.connected) {
                    scope.launch {
                        auraCore.loadLibrary().onSuccess { applyAuraCoreLibrary(it) }
                        syncBundleWithAuraCore()
                    }
                }
            },
            onCreateProfile = { name, avatarIndex ->
                userProfileStore.createProfile(name, avatarIndex)?.let { created ->
                    scope.launch { auraCore.syncProfile(created) }
                    transientNotice = "Opprettet profilen «${created.name}»"
                }
            },
            onUpdateProfileName = { name ->
                val updated = userProfileStore.updateActiveProfile(name = name)
                scope.launch { auraCore.syncProfile(updated) }
                broadcastProfileBundle()
                transientNotice = "Lagret profilnavn: ${updated.name}"
            },
            onSelectAvatar = { avatarIndex ->
                val updated = userProfileStore.updateActiveProfile(avatarIndex = avatarIndex, clearPhoto = true)
                scope.launch { auraCore.syncProfile(updated) }
                broadcastProfileBundle()
            },
            onUploadCustomPhoto = {
                val picker = onPickProfilePhotoBase64 ?: return@AuraScaffold
                scope.launch {
                    val b64 = picker() ?: return@launch
                    val updated = userProfileStore.updateActiveProfile(customPhotoBase64 = b64)
                    auraCore.syncProfile(updated)
                    broadcastProfileBundle()
                    transientNotice = "Oppdaterte profilbilde (delt via AuraSync)"
                }
            },
            onClearCustomPhoto = {
                val updated = userProfileStore.updateActiveProfile(clearPhoto = true)
                scope.launch { auraCore.syncProfile(updated) }
                broadcastProfileBundle()
            },
            onDeleteProfile = { profileId ->
                userProfileStore.deleteProfile(profileId)
            },
            onSelectQuality = { quality ->
                userProfileStore.updateActiveProfile(preferredQuality = quality)
                broadcastProfileBundle()
                val cur = effectiveState.currentTrack
                if (!isRemoteCasting && effectivePlaying && (cur.origin.equals("deezer", ignoreCase = true) || cur.origin.equals("itunes", ignoreCase = true))) {
                    // Immediately re-resolve current Deezer stream at the newly chosen quality!
                    transientNotice = "Bytter strøm til ${quality.label}…"
                    playTrackInContext(cur.copy(streamUrl = ""), queueOverride = effectiveState.activeQueueTracks, sourceLabelOverride = effectiveState.activeSourceTitle)
                } else {
                    transientNotice = "Ønsket lydkvalitet: ${quality.label}"
                }
            },
            onSelectScreensaverIdle = { minutes ->
                userProfileStore.updateActiveProfile(screensaverIdleMinutes = minutes)
                broadcastProfileBundle()
                transientNotice = if (minutes == 0) t("Screensaver: Manual") else t("Screensaver after %s min", minutes)
            },
            onSelectScreensaverMode = { modeId ->
                userProfileStore.updateActiveProfile(screensaverMode = modeId)
            },
            onSelectScreensaverWallpaper = { wallpaperId ->
                userProfileStore.updateActiveProfile(selectedScreensaverId = wallpaperId)
            },
            onSelectAlbum = ::openAlbumContext,
            onSelectRail = { section ->
                when (section) {
                    RailSection.HOME -> switchContext("home_trending")
                    RailSection.BROWSE -> state = state.copy(activeRail = RailSection.BROWSE, showOutputPicker = false, showEqualizerPopover = false)
                    RailSection.NOTIFICATIONS -> {
                        state = state.copy(activeRail = RailSection.NOTIFICATIONS, showOutputPicker = false, showEqualizerPopover = false)
                        if (releaseAlerts.isEmpty() && followedArtists.isNotEmpty()) refreshReleaseAlerts(followedArtists)
                    }
                    RailSection.SEARCH -> state = state.copy(activeRail = RailSection.SEARCH, showOutputPicker = false, showEqualizerPopover = false)
                    RailSection.FOLLOWING -> state = state.copy(activeRail = RailSection.FOLLOWING, showOutputPicker = false, showEqualizerPopover = false)
                    RailSection.LYRICS -> state = state.copy(activeRail = RailSection.LYRICS, showOutputPicker = false, showEqualizerPopover = false)
                    RailSection.PROFILE -> state = state.copy(activeRail = RailSection.PROFILE, showOutputPicker = false, showEqualizerPopover = false, highlightAboutQualityInfo = false)
                    RailSection.ABOUT -> state = state.copy(activeRail = RailSection.ABOUT, showOutputPicker = false, showEqualizerPopover = false, highlightAboutQualityInfo = false)
                    RailSection.MUSIC_VIDEOS -> state = state.copy(activeRail = RailSection.MUSIC_VIDEOS, showOutputPicker = false, showEqualizerPopover = false)
                    RailSection.LIBRARY -> openArtistShowcase(effectiveState.currentTrack.artist)
                    RailSection.PLAYLISTS -> switchContext("playlist_gold")
                    RailSection.AUDIO -> switchContext("server_auracore")
                }
            },
            onSelectContext = ::switchContext,
            onCloseContext = ::closeContext,
            onClickTopWidget = { card ->
                when (card.widgetType) {
                    TopWidgetType.UP_NEXT -> openHomeRightPane(HomeRightPane.QUEUE)
                    TopWidgetType.AUDIO_OUTPUT -> state = state.copy(showOutputPicker = !state.showOutputPicker, showQuickPlaylistPicker = false, showEqualizerPopover = false)
                    TopWidgetType.ACTIVE_SOURCE -> openHomeRightPane(HomeRightPane.FAVORITES)
                    TopWidgetType.CHARTS -> openHomeRightPane(HomeRightPane.CHARTS)
                    TopWidgetType.MINI_PLAYER -> {
                        val cur = effectiveState.currentTrack
                        if (!isOverlayRailNow && effectiveState.activeContext.kind == ContextKind.ARTIST &&
                            effectiveState.artistName.equals(cur.artist.substringBefore(",").trim(), ignoreCase = true)
                        ) {
                            if (isRemoteCasting) auraPlay.togglePlay() else engine.togglePlayPause()
                        } else openArtistShowcase(cur.artist)
                    }
                    TopWidgetType.REMOTE_PLAY -> switchContext("session_remote")
                    TopWidgetType.LYRICS -> state = state.copy(activeRail = RailSection.LYRICS, showOutputPicker = false)
                    TopWidgetType.DISCOVER_MIX -> {
                        val pool = effectiveState.allTracks.shuffled()
                        if (pool.isNotEmpty()) {
                            playTrackInContext(pool.first(), queueOverride = pool, sourceLabelOverride = "Tilfeldig miks")
                            openHomeRightPane(HomeRightPane.QUEUE)
                        }
                    }
                    TopWidgetType.RECENT_SOURCE -> switchContext(effectiveState.previousContextId.ifBlank { "home_trending" })
                    TopWidgetType.SERVER_STATUS -> switchContext("server_auracore")
                    TopWidgetType.HOME_TRENDING -> openHomeRightPane(HomeRightPane.OVERVIEW)
                    null -> Unit
                }
            },
            onDismissEphemeralCard = {
                val target = state.historyBack.lastOrNull() ?: "home_trending"
                switchContext(target)
            },
            onToggleEditWidgets = { state = state.copy(isEditingWidgets = !state.isEditingWidgets, showOutputPicker = false) },
            onAddTopWidget = { topWidgetStore.addWidget(it) },
            onRemoveTopWidget = { topWidgetStore.removeWidget(it) },
            onMoveTopWidget = { type, delta -> topWidgetStore.moveWidget(type, delta) },
            onResetTopWidgets = { topWidgetStore.resetDefaults() },
            onHistoryBack = {
                val prev = state.historyBack.lastOrNull() ?: return@AuraScaffold
                val prevKind = state.contexts.firstOrNull { it.id == prev }?.kind
                state = state.copy(
                    historyBack = state.historyBack.dropLast(1),
                    historyForward = listOf(state.activeContextId) + state.historyForward,
                    activeContextId = prev,
                    activeRail = when (prevKind) { ContextKind.PLAYLIST -> RailSection.PLAYLISTS; ContextKind.SERVER -> RailSection.AUDIO; else -> RailSection.LIBRARY },
                    showOutputPicker = false,
                )
            },
            onHistoryForward = {
                val next = state.historyForward.firstOrNull() ?: return@AuraScaffold
                val nextKind = state.contexts.firstOrNull { it.id == next }?.kind
                state = state.copy(
                    historyBack = state.historyBack + state.activeContextId,
                    historyForward = state.historyForward.drop(1),
                    activeContextId = next,
                    activeRail = when (nextKind) { ContextKind.PLAYLIST -> RailSection.PLAYLISTS; ContextKind.SERVER -> RailSection.AUDIO; else -> RailSection.LIBRARY },
                    showOutputPicker = false,
                )
            },
            onToggleFollow = {
                val targetArtist = FollowedArtist(state.artistName, state.artistImageUrl)
                val nextFollow = userProfileStore.toggleFollowArtist(targetArtist)
                state = state.copy(isFollowingArtist = nextFollow)
                scope.launch { auraCore.syncFollow(targetArtist, nextFollow) }
            },
            onPlayTrack = { track -> playTrackInContext(track) },
            onPlayTrackFromQueue = { track, queue -> playTrackInContext(track, queueOverride = queue) },
            onSelectPlaylist = { plId ->
                val title = when (plId) {
                    PLAYLIST_LIKED -> "LIKTE LÅTER"
                    PLAYLIST_LIBRARY -> "AURAMUSIC LIBRARY"
                    else -> userPlaylists.firstOrNull { it.id == plId }?.name?.uppercase() ?: "SPILLELISTE"
                }
                state = state.copy(
                    selectedPlaylistId = plId,
                    contexts = state.contexts.map { c ->
                        if (c.kind == ContextKind.PLAYLIST) c.copy(eyebrow = if (plId == PLAYLIST_LIBRARY) "AURAMUSIC" else "SPILLELISTE", title = title)
                        else c
                    },
                )
            },
            onCreatePlaylist = { name, desc ->
                playlistStore.createPlaylist(name, desc)?.let { created ->
                    state = state.copy(
                        selectedPlaylistId = created.id,
                        contexts = state.contexts.map { c ->
                            if (c.kind == ContextKind.PLAYLIST) c.copy(eyebrow = "SPILLELISTE", title = created.name.uppercase())
                            else c
                        },
                    )
                    scope.launch { auraCore.syncPlaylist(created, isDelete = false) }
                    transientNotice = "Opprettet spillelisten «${created.name}»"
                }
            },
            onDeletePlaylist = { plId ->
                val toDelete = userPlaylists.firstOrNull { it.id == plId }
                playlistStore.deletePlaylist(plId)
                if (state.selectedPlaylistId == plId) {
                    state = state.copy(selectedPlaylistId = PLAYLIST_LIBRARY)
                }
                toDelete?.let { pl -> scope.launch { auraCore.syncPlaylist(pl, isDelete = true) } }
            },
            onAddCurrentTrackToPlaylist = { plId ->
                val tr = effectiveState.currentTrack
                playlistStore.addTrack(plId, tr)
                scope.launch { auraCore.syncPlaylistItem(plId, tr, isDelete = false) }
                transientNotice = "La til «${tr.title}» i spillelisten"
            },
            onRemoveTrackFromPlaylist = { plId, trackId ->
                val removed = userPlaylists.firstOrNull { it.id == plId }?.tracks?.firstOrNull { it.id == trackId }
                playlistStore.removeTrack(plId, trackId)
                removed?.let { tr -> scope.launch { auraCore.syncPlaylistItem(plId, tr, isDelete = true) } }
            },
            onToggleScreensaver = {
                state = state.copy(isScreensaverActive = !state.isScreensaverActive, showOutputPicker = false)
            },
            onDismissScreensaver = {
                state = state.copy(isScreensaverActive = false)
            },
            onToggleLike = { trackId -> toggleLikeById(trackId) },
            onTogglePlay = {
                if (isRemoteCasting) {
                    auraPlay.togglePlay()
                } else if (isSonosActive && selectedSonosId != null) {
                    if (engine.status.value == PlaybackStatus.PLAYING) {
                        auraPlay.pauseSonos(selectedSonosId!!)
                        engine.pause()
                    } else {
                        auraPlay.resumeSonos(selectedSonosId!!)
                        engine.play()
                    }
                } else if (engine.currentTrack.value == null || engine.status.value == PlaybackStatus.IDLE) {
                    playTrackInContext(effectiveState.currentTrack)
                } else {
                    engine.togglePlayPause()
                }
            },
            onPrevious = { if (isRemoteCasting) auraPlay.previous() else playAdjacentInQueue(-1) },
            onNext = { if (isRemoteCasting) auraPlay.next() else playAdjacentInQueue(1) },
            onToggleShuffle = { if (isRemoteCasting) auraPlay.setShuffle(!effectiveShuffle) else engine.toggleShuffle() },
            onCycleRepeat = {
                val nextMode = when (effectiveRepeat) {
                    RepeatMode.OFF -> RepeatMode.ALL
                    RepeatMode.ALL -> RepeatMode.ONE
                    RepeatMode.ONE -> RepeatMode.OFF
                }
                if (isRemoteCasting) auraPlay.setRepeatMode(nextMode) else engine.setRepeatMode(nextMode)
            },
            onSeek = { frac ->
                val targetMs = (effectiveDurMs * frac.coerceIn(0f, 1f)).toLong()
                if (isRemoteCasting) {
                    auraPlay.seekTo(targetMs)
                } else {
                    engine.seekTo(targetMs)
                    if (isSonosActive && selectedSonosId != null) {
                        auraPlay.seekSonos(selectedSonosId!!, targetMs)
                    }
                }
            },
            onSeekToMs = { targetMs ->
                if (isRemoteCasting) {
                    auraPlay.seekTo(targetMs)
                } else {
                    engine.seekTo(targetMs)
                    if (isSonosActive && selectedSonosId != null) {
                        auraPlay.seekSonos(selectedSonosId!!, targetMs)
                    }
                }
            },
            onToggleSessionJoin = {
                if (isRemoteCasting) {
                    auraPlay.disconnectRemote(pauseRemote = true)
                } else {
                    val tv = pairedAuraPlay.firstOrNull()
                    if (tv != null) {
                        val queue = activeTrackList(effectiveState)
                        val idx = queue.indexOfFirst { it.id == effectiveState.currentTrackId }.coerceAtLeast(0)
                        val posMs = effectivePosMs
                        engine.pause()
                        auraPlay.connectPaired(tv.deviceId) {
                            auraPlay.handoffQueue(queue, startIndex = idx, positionMs = posMs)
                        }
                    } else {
                        switchContext("server_auracore")
                        auraPlay.scan()
                    }
                }
            },
            onRemoveRemoteQueueItem = if (isRemoteCasting) ({ idx -> auraPlay.removeFromQueue(idx) }) else null,
            onToggleOutputPicker = {
                val opening = !state.showOutputPicker
                if (opening) auraPlay.scan()
                state = state.copy(
                    showOutputPicker = opening,
                    showQuickPlaylistPicker = false,
                    showEqualizerPopover = false,
                )
            },
            onSelectOutput = scaffoldCallbacks.onSelectOutput,
            onToggleTvMode = { state = state.copy(isTvMode = !state.isTvMode) },
            onDiscoverCore = {
                scope.launch {
                    isBusyCore = true
                    coreFeedback = "Søker etter AuraCore på lokalnettet (UDP 47132)…"
                    val found = auraCore.discoverServers()
                    discoveredCoreServers = found
                    coreFeedback = if (found.isEmpty()) {
                        "Ingen AuraCore-server funnet på LAN — skriv inn IP eller Tailscale-adresse."
                    } else {
                        "Fant ${found.size} AuraCore-server(e)."
                    }
                    isBusyCore = false
                }
            },
            onTailnetAction = { enabled ->
                scope.launch {
                    isBusyCore = true
                    try {
                        if (enabled) auraCore.refreshTailnet(manual = true) else auraCore.turnOffTailnet()
                    } finally { isBusyCore = false }
                }
            },
            onActivateAuraGuard = { enabled ->
                scope.launch {
                    isBusyCore = true
                    try {
                        coreFeedback = if (auraCore.setAuraGuardWanted(enabled)) {
                            auraCore.loadLibrary().onSuccess(::applyAuraCoreLibrary)
                            if (enabled) "AuraGuard er slått på." else "AuraGuard er slått av."
                        } else "AuraGuard kunne ikke aktiveres."
                    } finally { isBusyCore = false }
                }
            },
            onPairCore = scaffoldCallbacks.onPairCore,
            onSyncCore = scaffoldCallbacks.onSyncCore,
            onUnpairCore = scaffoldCallbacks.onUnpairCore,
            isAdmin = activeProfile.id == "main" || activeProfile.id == "p_admin",
            onCreateSystemBackup = scaffoldCallbacks.onCreateSystemBackup,
            localHandoffApps = localHandoffApps,
            pairedAuraPlayDevices = pairedAuraPlay,
            onRefreshTransferSources = scaffoldCallbacks.onRefreshTransferSources,
            onTransferFromApp = scaffoldCallbacks.onTransferFromApp,
            onTransferFromDevice = scaffoldCallbacks.onTransferFromDevice,
            onTransferFromCore = scaffoldCallbacks.onTransferFromCore,
            onForgetPairedDevice = { deviceId -> auraPlay.forgetDevice(deviceId) },
            onSelectLanguage = { lang ->
                no.aura.amp.desktop.i18n.AuraAmpI18n.language = lang
                userProfileStore.setAppLanguage(lang.code)
                broadcastProfileBundle()
            },
            onSaveDeezerArl = scaffoldCallbacks.onSaveDeezerArl,
            onClearDeezerArl = scaffoldCallbacks.onClearDeezerArl,
            onStartPlexPin = scaffoldCallbacks.onStartPlexPin,
            onPollPlexPin = scaffoldCallbacks.onPollPlexPin,
            onConnectJellyfin = scaffoldCallbacks.onConnectJellyfin,
            onConnectEmby = scaffoldCallbacks.onConnectEmby,
            onDisconnectMediaServer = scaffoldCallbacks.onDisconnectMediaServer,
            onScanAuraPlay = { auraPlay.scan() },
            onPairAuraPlay = { dev, code ->
                val queue = activeTrackList(effectiveState)
                val idx = queue.indexOfFirst { it.id == effectiveState.currentTrackId }.coerceAtLeast(0)
                val posMs = effectivePosMs
                auraPlay.pairDevice(dev, code) {
                    engine.pause()
                    auraPlay.handoffQueue(queue, startIndex = idx, positionMs = posMs)
                }
            },
            onPairManualAuraPlay = { hostPort, code ->
                val queue = activeTrackList(effectiveState)
                val idx = queue.indexOfFirst { it.id == effectiveState.currentTrackId }.coerceAtLeast(0)
                val posMs = effectivePosMs
                auraPlay.pairManualAddress(hostPort, code) {
                    engine.pause()
                    auraPlay.handoffQueue(queue, startIndex = idx, positionMs = posMs)
                }
            },
            onSendPlaylistsToTv = { auraPlay.sendPlaylists(userPlaylists, likedTracks) },
            onSendArlToTv = { auraPlay.sendDeezerArl(catalog.currentArl()) },
            onConfirmSas = { matches -> auraPlay.confirmSas(matches) },
            auraPlayPairingCode = auraPlayPairingCode,
            auraPlayLocalEndpoint = auraPlayLocalEndpoint,
            onOpenAuraPlayPairing = { auraPlay.openPairingWindow() },
            onCloseAuraPlayPairing = { auraPlay.closePairingWindow() },
            volume = engineVolume,
            isMuted = engineMuted,
            onSetVolume = { v ->
                engine.setVolume(v)
                if (isSonosActive && selectedSonosId != null) {
                    auraPlay.setSonosVolume(selectedSonosId!!, (v * 100f).toInt().coerceIn(0, 100))
                }
            },
            onToggleMute = {
                engine.toggleMute()
            },
            onOpenLocalFiles = ::openLocalFiles,
            onOpenLocalFolder = ::openLocalFolder,
            onOpenAbout = { highlightQuality ->
                state = state.copy(
                    activeRail = RailSection.ABOUT,
                    highlightAboutQualityInfo = highlightQuality,
                    showOutputPicker = false,
                    showEqualizerPopover = false,
                    showQuickPlaylistPicker = false,
                )
            },
            onOpenExternalUrl = onOpenExternalUrl,
            onPlayMusicVideo = { video ->
                engine.pause()
                if (onPlayMusicVideo != null) {
                    onPlayMusicVideo(video)
                } else if (video.streamUrl.isNotBlank()) {
                    onOpenExternalUrl(video.streamUrl)
                } else {
                    transientNotice = "Ingen videostrøm funnet for «${video.title}»"
                }
            },
            screensaverWallpaperContent = screensaverWallpaperContent,
            forceTvRailExpanded = forceTvRailExpanded,
            onRegisterBackHandler = onRegisterBackHandler,
            modifier = modifier,
        )

        if (!onboardingCompleted && !auraCoreInfo.connected) {
            AuraOnboardingHost(
                isTvMode = state.isTvMode,
                discoveredCoreServers = discoveredCoreServers,
                localHandoffApps = localHandoffApps,
                nearbyDevices = discoveredAuraPlay + pairedAuraPlay,
                isBusy = isBusyCore,
                feedback = coreFeedback,
                userProfileStore = userProfileStore,
                onScanSources = {
                    scope.launch {
                        localHandoffApps = runCatching { auraPlay.discoverLocalHandoffApps() }.getOrDefault(emptyList())
                        auraPlay.scan()
                        discoveredCoreServers = auraCore.discoverServers()
                    }
                },
                onPairAuraCore = { baseUrl, code ->
                    scope.launch {
                        isBusyCore = true
                        auraCore.claimCode(baseUrl, code).onSuccess {
                            auraCore.loadLibrary().onSuccess(::applyAuraCoreLibrary)
                            syncBundleWithAuraCore()
                            userProfileStore.setOnboardingCompleted(true)
                        }.onFailure { err -> coreFeedback = err.message ?: "Pairing failed." }
                        isBusyCore = false
                    }
                },
                onTransferFromApp = { packageId ->
                    scope.launch {
                        isBusyCore = true
                        auraPlay.importFromLocalApp(packageId).onSuccess { snap ->
                            lastBundleUpdatedAt = 0L
                            applyIncomingSnapshot(snap)
                            userProfileStore.setOnboardingCompleted(true)
                        }.onFailure { err -> coreFeedback = err.message ?: "Transfer failed." }
                        isBusyCore = false
                    }
                },
                onTransferFromDevice = { dev, pin ->
                    auraPlay.pairDevice(dev, pin) {
                        auraPlay.syncSnapshotsWithAllPeers()
                        userProfileStore.setOnboardingCompleted(true)
                    }
                },
            )
        }

        editingMetadataTrack?.let { targetTrack ->
            LocalMetadataEditorDialog(
                track = targetTrack,
                onSave = { title, artist, album -> applyEditedLocalMetadata(targetTrack, title, artist, album) },
                onDismiss = { editingMetadataTrack = null },
            )
        }
        }
    }
}

@Composable
private fun AuraOnboardingHost(
    isTvMode: Boolean,
    discoveredCoreServers: List<DiscoveredCoreServer>,
    localHandoffApps: List<no.aura.connect.handoff.InstalledAuraApp>,
    nearbyDevices: List<no.aura.amp.desktop.core.AuraPlayDevice>,
    isBusy: Boolean,
    feedback: String?,
    userProfileStore: UserProfileStore,
    onScanSources: () -> Unit,
    onPairAuraCore: (String, String) -> Unit,
    onTransferFromApp: (String) -> Unit,
    onTransferFromDevice: (no.aura.amp.desktop.core.AuraPlayDevice, String) -> Unit,
) {
    no.aura.amp.desktop.ui.components.AuraAmpOnboardingOverlay(
        isTvMode = isTvMode,
        discoveredCoreServers = discoveredCoreServers,
        localHandoffApps = localHandoffApps,
        nearbyDevices = nearbyDevices,
        isBusy = isBusy,
        feedback = feedback,
        onSelectLanguage = { lang ->
            no.aura.amp.desktop.i18n.AuraAmpI18n.language = lang
            userProfileStore.setAppLanguage(lang.code)
        },
        onScanSources = onScanSources,
        onPairAuraCore = onPairAuraCore,
        onTransferFromApp = onTransferFromApp,
        onTransferFromDevice = onTransferFromDevice,
        onStartFresh = { name ->
            userProfileStore.updateActiveProfile(name = name)
            userProfileStore.setOnboardingCompleted(true)
        },
    )
}

private class DesktopScaffoldCallbacks(
    val onConnectSpotify: () -> Unit,
    val onDisconnectSpotify: () -> Unit,
    val onImportSpotifyPlaylist: (String, String) -> Unit,
    val onImportSpotifyLiked: () -> Unit,
    val onSelectOutput: (String) -> Unit,
    val onPairCore: (String, String) -> Unit,
    val onSyncCore: () -> Unit,
    val onUnpairCore: () -> Unit,
    val onCreateSystemBackup: () -> Unit,
    val onRefreshTransferSources: () -> Unit,
    val onTransferFromApp: (String) -> Unit,
    val onTransferFromDevice: (no.aura.amp.desktop.core.AuraPlayDevice) -> Unit,
    val onTransferFromCore: () -> Unit,
    val onSaveDeezerArl: (String) -> Unit,
    val onClearDeezerArl: () -> Unit,
    val onStartPlexPin: () -> Unit,
    val onPollPlexPin: (Long) -> Unit,
    val onConnectJellyfin: (String, String, String) -> Unit,
    val onConnectEmby: (String, String, String) -> Unit,
    val onDisconnectMediaServer: (MediaServerKind) -> Unit,
)

private data class ParsedSyncStats(
    val totalMs: Long,
    val weekMs: Long,
    val weekStartDay: Long,
    val tracksPlayed: Int,
)

private data class ParsedSyncSnapshot(
    val profileName: String?,
    val avatarIndex: Int?,
    val customPhotoBase64: String?,
    val preferredQuality: no.aura.amp.desktop.core.PreferredAudioQuality?,
    val idleMinutes: Int?,
    val languageCode: String?,
    val stats: ParsedSyncStats?,
    val likedTracks: List<TrackItem>,
    val playlists: List<UserPlaylist>,
    val followedArtists: List<FollowedArtist>,
    val deezerArl: String,
)

private fun trackToSyncJson(t: TrackItem): JsonObject = buildJsonObject {
    put("id", JsonPrimitive(t.id))
    put("title", JsonPrimitive(t.title))
    put("artist", JsonPrimitive(t.artist))
    put("album", JsonPrimitive(t.album))
    put("coverUrl", JsonPrimitive(t.coverUrl))
    put("durationMs", JsonPrimitive(t.durationSec * 1000L))
    put("origin", JsonPrimitive(t.origin))
}

private fun trackFromSyncJson(obj: JsonObject, num: Int, liked: Boolean = false): TrackItem? {
    val tid = obj["id"]?.jsonPrimitive?.contentOrNull.orEmpty()
    if (tid.isBlank()) return null
    val title = obj["title"]?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { "Ukjent spor" }
    val artist = obj["artist"]?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { "Ukjent artist" }
    val album = obj["album"]?.jsonPrimitive?.contentOrNull.orEmpty()
    val cover = obj["coverUrl"]?.jsonPrimitive?.contentOrNull.orEmpty()
    val durationSec = ((obj["durationMs"]?.jsonPrimitive?.longOrNull ?: 0L) / 1000L).toInt().coerceAtLeast(0)
    val origin = obj["origin"]?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { "catalog" }
    return TrackItem(
        id = tid,
        number = num,
        title = title,
        artist = artist,
        album = album,
        durationSec = durationSec,
        qualityLabel = "AuraSync",
        artwork = paletteForKey("$artist|$album"),
        coverUrl = cover,
        origin = origin,
        isLiked = liked,
    )
}

private fun buildDesktopSyncSnapshot(
    updatedAt: Long,
    isTvMode: Boolean,
    activeProfile: no.aura.amp.desktop.core.UserProfile,
    profiles: List<no.aura.amp.desktop.core.UserProfile>,
    activeArl: String?,
    likes: List<TrackItem>,
    follows: List<FollowedArtist>,
    playlists: List<UserPlaylist>,
    languageCode: String,
): AuraSnapshot {
    val activeId = AuraSyncModule.canonicalProfileId(activeProfile.id)
    val coreProfiles = profiles.map { p ->
        val pid = AuraSyncModule.canonicalProfileId(p.id)
        val isAct = pid == activeId
        AuraProfile(
            id = pid,
            name = p.name,
            role = if (p.isKids) ProfileRole.GUEST else if (pid == "p_admin") ProfileRole.ADMIN else ProfileRole.MEMBER,
            avatarKey = "avatar_${p.avatarIndex}",
            customAvatarBase64 = p.customPhotoBase64,
            updatedAt = updatedAt,
            credentials = if (isAct && activeArl != null) {
                ProfileCredentials(deezerArl = activeArl, updatedAt = updatedAt)
            } else {
                ProfileCredentials()
            },
        )
    }
    val profilePocketJson = buildJsonObject {
        put("updatedAt", JsonPrimitive(updatedAt))
        put("likedTracks", buildJsonArray { likes.take(500).forEach { add(trackToSyncJson(it)) } })
        put("playlists", buildJsonArray {
            playlists.forEach { pl ->
                add(buildJsonObject {
                    put("id", JsonPrimitive(pl.id))
                    put("name", JsonPrimitive(pl.name))
                    put("subtitle", JsonPrimitive(pl.description))
                    put("coverUrl", JsonPrimitive(pl.tracks.firstOrNull()?.coverUrl.orEmpty()))
                    put("tracks", buildJsonArray { pl.tracks.forEach { add(trackToSyncJson(it)) } })
                })
            }
        })
        put("followedArtists", buildJsonArray {
            follows.take(300).forEach { f ->
                add(buildJsonObject {
                    put("id", JsonPrimitive(f.artistId))
                    put("name", JsonPrimitive(f.name))
                    put("cover", JsonPrimitive(f.imageUrl))
                })
            }
        })
    }
    val ampLibraryJson = buildJsonObject {
        put("updatedAt", JsonPrimitive(updatedAt))
        put("byProfile", buildJsonObject { put(activeId, profilePocketJson) })
    }
    val baseSnap = AuraSnapshot(
        snapshotId = "amp_$updatedAt",
        createdAt = updatedAt,
        sourceApp = if (isTvMode) "no.aura.amp.tv" else "no.aura.amp",
        sourceDeviceId = if (isTvMode) "auraamp-tv" else "auraamp-desktop",
        core = CoreBundle(
            activeProfileId = activeId,
            profiles = coreProfiles,
            globalPreferences = GlobalPreferences(
                language = languageCode,
                screensaverIdleSeconds = activeProfile.screensaverIdleMinutes * 60,
                updatedAt = updatedAt,
            ),
        ),
    ).withModule(
        AuraAmpBundle.MODULE_KEY,
        AuraAmpBundle(
            preferredAudioQuality = activeProfile.preferredQuality.name,
            likedTrackIds = likes.take(500).map { it.id },
            followedArtistIds = follows.take(300).map { it.artistId.ifBlank { "name:${it.name}" } },
            totalPlaybackMs = activeProfile.totalPlaybackMs,
            weekPlaybackMs = activeProfile.weekPlaybackMs,
            weekStartEpochDay = activeProfile.weekStartEpochDay,
            tracksPlayed = activeProfile.tracksPlayed,
            updatedAt = updatedAt,
        ),
    )
    return baseSnap.copy(modules = baseSnap.modules + ("amp_library" to ampLibraryJson))
}

private fun parseIncomingSyncSnapshot(snapshot: AuraSnapshot, localProfileId: String): ParsedSyncSnapshot {
    val ampMod = snapshot.decodeModule<AuraAmpBundle>(AuraAmpBundle.MODULE_KEY)
    val activeProf = snapshot.core.profiles.firstOrNull { AuraSyncModule.canonicalProfileId(it.id) == localProfileId }
        ?: snapshot.core.profiles.firstOrNull()
    val quality = ampMod?.preferredAudioQuality?.let { q ->
        no.aura.amp.desktop.core.PreferredAudioQuality.entries.firstOrNull { it.name.equals(q, ignoreCase = true) }
    }
    val ampLibObj = snapshot.modules["amp_library"] as? JsonObject
    val profilePocket = ((ampLibObj?.get("byProfile") as? JsonObject)?.get(localProfileId) as? JsonObject) ?: ampLibObj
    val mergedLikes = mutableListOf<TrackItem>()
    val mergedPlaylists = mutableListOf<UserPlaylist>()
    val mergedFollows = mutableListOf<FollowedArtist>()
    if (profilePocket != null) {
        (profilePocket["likedTracks"] as? JsonArray)?.forEachIndexed { idx, el ->
            (el as? JsonObject)?.let { trackFromSyncJson(it, idx + 1, liked = true) }?.let(mergedLikes::add)
        }
        (profilePocket["playlists"] as? JsonArray)?.forEach { el ->
            val plObj = el as? JsonObject ?: return@forEach
            val plId = plObj["id"]?.jsonPrimitive?.contentOrNull.orEmpty()
            if (plId.isNotBlank()) {
                val name = plObj["name"]?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { "Playlist" }
                val desc = plObj["subtitle"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val tracks = (plObj["tracks"] as? JsonArray)?.mapIndexedNotNull { idx, tEl ->
                    (tEl as? JsonObject)?.let { trackFromSyncJson(it, idx + 1) }
                }.orEmpty()
                mergedPlaylists.add(UserPlaylist(id = plId, name = name, description = desc, tracks = tracks))
            }
        }
        (profilePocket["followedArtists"] as? JsonArray)?.forEach { el ->
            val fObj = el as? JsonObject ?: return@forEach
            val name = fObj["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
            if (name.isNotBlank()) {
                mergedFollows.add(
                    FollowedArtist(
                        name = name,
                        imageUrl = fObj["cover"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        artistId = fObj["id"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    )
                )
            }
        }
    }
    val legacyPls = (snapshot.modules["amp_playlists"] as? JsonObject)?.get("playlists") as? JsonArray
    legacyPls?.forEach { el ->
        val plObj = el as? JsonObject ?: return@forEach
        val plId = plObj["id"]?.jsonPrimitive?.contentOrNull.orEmpty()
        if (plId.isNotBlank() && mergedPlaylists.none { it.id == plId }) {
            val name = plObj["name"]?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { "Playlist" }
            val tracks = (plObj["tracks"] as? JsonArray)?.mapIndexedNotNull { idx, tEl ->
                (tEl as? JsonObject)?.let { trackFromSyncJson(it, idx + 1) }
            }.orEmpty()
            mergedPlaylists.add(UserPlaylist(id = plId, name = name, description = "", tracks = tracks))
        }
    }
    return ParsedSyncSnapshot(
        profileName = activeProf?.name?.takeIf { it.isNotBlank() },
        avatarIndex = activeProf?.avatarKey?.filter { it.isDigit() }?.toIntOrNull(),
        customPhotoBase64 = activeProf?.customAvatarBase64,
        preferredQuality = quality,
        idleMinutes = (snapshot.core.globalPreferences.screensaverIdleSeconds / 60).takeIf { it > 0 },
        languageCode = snapshot.core.globalPreferences.language.trim().takeIf { it.isNotBlank() },
        stats = ampMod?.let { ParsedSyncStats(it.totalPlaybackMs, it.weekPlaybackMs, it.weekStartEpochDay, it.tracksPlayed) },
        likedTracks = mergedLikes,
        playlists = mergedPlaylists,
        followedArtists = mergedFollows,
        deezerArl = activeProf?.credentials?.deezerArl?.trim().orEmpty(),
    )
}

private fun launchSpotifyPlaylistImport(
    scope: kotlinx.coroutines.CoroutineScope,
    playlistIdOrUrl: String,
    fallbackName: String,
    spotifyImport: SpotifyImportGateway,
    catalog: CatalogGateway,
    playlistStore: PlaylistStore,
    auraCore: AuraCoreRepository,
    onBusy: (Boolean) -> Unit,
    onFeedback: (String) -> Unit,
    onCreated: (String) -> Unit,
) {
    scope.launch {
        onBusy(true)
        spotifyImport.importPlaylist(playlistIdOrUrl, fallbackName, catalog).onSuccess { res ->
            if (res.tracks.isNotEmpty()) {
                playlistStore.createPlaylist(res.playlistName, "Spotify (${res.matchedCount}/${res.totalInSpotify})")?.let { cr ->
                    res.tracks.forEach { playlistStore.addTrack(cr.id, it) }
                    onCreated(cr.id)
                    auraCore.syncPlaylist(cr, isDelete = false)
                }
                onFeedback("Importerte «${res.playlistName}» (${res.matchedCount})")
            } else onFeedback("Fant ingen spor i «${res.playlistName}».")
        }.onFailure { err -> onFeedback(err.message ?: "Spotify-import feilet.") }
        onBusy(false)
    }
}

private fun launchSpotifyLikedImport(
    scope: kotlinx.coroutines.CoroutineScope,
    spotifyImport: SpotifyImportGateway,
    catalog: CatalogGateway,
    playlistStore: PlaylistStore,
    onBusy: (Boolean) -> Unit,
    onFeedback: (String) -> Unit,
    onCreated: (String) -> Unit,
) {
    scope.launch {
        onBusy(true)
        spotifyImport.importLikedSongs(catalog).onSuccess { res ->
            if (res.tracks.isNotEmpty()) {
                playlistStore.createPlaylist(res.playlistName, "Spotify (${res.matchedCount}/${res.totalInSpotify})")?.let { cr ->
                    res.tracks.forEach { playlistStore.addTrack(cr.id, it) }
                    onCreated(cr.id)
                }
                onFeedback("Importerte ${res.matchedCount} likte låter")
            } else onFeedback("Fant ingen likte låter.")
        }.onFailure { err -> onFeedback(err.message ?: "Spotify-import feilet.") }
        onBusy(false)
    }
}

private fun handleSelectOutput(
    deviceId: String,
    mergedOutputs: List<OutputDevice>,
    selectedSonosId: String?,
    isRemoteCasting: Boolean,
    effectiveState: AuraDesktopState,
    effectivePosMs: Long,
    engine: AudioEngine,
    auraPlay: AuraPlayGateway,
    onSetSonosId: (String?) -> Unit,
    onUpdateDevices: (List<OutputDevice>) -> Unit,
) {
    val chosen = mergedOutputs.firstOrNull { it.id == deviceId }
    if (chosen != null && chosen.isRemoteAuraPlay) {
        if (selectedSonosId != null) {
            auraPlay.stopSonos(selectedSonosId)
            onSetSonosId(null)
        }
        val queue = effectiveState.activeQueueTracks.ifEmpty { effectiveState.allTracks }
        val idx = queue.indexOfFirst { it.id == effectiveState.currentTrackId }.coerceAtLeast(0)
        engine.pause()
        auraPlay.connectPaired(chosen.deviceId) {
            auraPlay.handoffQueue(queue, startIndex = idx, positionMs = effectivePosMs)
        }
        onUpdateDevices(effectiveState.outputDevices)
    } else if (chosen != null && chosen.isSonos) {
        if (isRemoteCasting) auraPlay.disconnectRemote(pauseRemote = true)
        onSetSonosId(chosen.id)
        engine.setMute(true)
        val tr = effectiveState.currentTrack
        val curTrack = (effectiveState.activeQueueTracks.ifEmpty { effectiveState.allTracks })
            .firstOrNull { it.id == effectiveState.currentTrackId } ?: tr
        val streamToPlay = if (curTrack.streamUrl.startsWith("http") && !curTrack.streamUrl.startsWith("http://127.0.0.1:")) {
            curTrack.streamUrl
        } else {
            "stream.mp3"
        }
        auraPlay.playTrackOnSonos(chosen.id, curTrack, streamToPlay)
        onUpdateDevices(effectiveState.outputDevices.map { it.copy(active = false) })
    } else {
        if (selectedSonosId != null) {
            auraPlay.stopSonos(selectedSonosId)
            onSetSonosId(null)
            engine.setMute(false)
        }
        if (isRemoteCasting) auraPlay.disconnectRemote(pauseRemote = true)
        onUpdateDevices(effectiveState.outputDevices.map { it.copy(active = it.id == deviceId) })
    }
}

private suspend fun performManualAuraSync(
    auraCore: AuraCoreRepository,
    auraPlay: AuraPlayGateway,
    auraCoreInfo: no.aura.amp.desktop.core.AuraCoreConnectionInfo,
    pairedCount: Int,
    likesCount: Int,
    playlistsCount: Int,
    followedCount: Int,
    onApplyLibrary: (AuraCoreLibraryData) -> Unit,
    onSyncBundle: () -> Unit,
): String {
    val notes = mutableListOf<String>()
    var lastErr: Throwable? = null
    if (auraCoreInfo.connected) {
        auraCore.loadLibrary().onSuccess(onApplyLibrary).onFailure { lastErr = it }
        onSyncBundle()
        if (lastErr == null) notes += auraCoreInfo.serverName.ifBlank { "AuraServer" }
    }
    if (pairedCount > 0) {
        auraPlay.syncSnapshotsWithAllPeersResult().onSuccess { count ->
            if (count > 0) notes += "$count lokal(e) enhet(er)"
        }.onFailure { lastErr = it }
    }
    return if (notes.isNotEmpty()) {
        val msg = "Synkronisert med ${notes.joinToString(" + ")}"
        auraCore.recordSyncOutcome(likesCount, playlistsCount, followedCount, msg)
        msg
    } else {
        val errMsg = lastErr?.message ?: "Ingen AuraServer eller lokal enhet er paret."
        auraCore.recordSyncOutcome(likesCount, playlistsCount, followedCount, errMsg, errMsg)
        errMsg
    }
}
