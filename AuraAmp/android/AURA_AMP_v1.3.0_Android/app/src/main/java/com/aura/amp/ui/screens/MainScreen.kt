package com.aura.amp.ui.screens

import com.aura.amp.i18n.tr

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.zIndex
import coil.compose.AsyncImage
import androidx.activity.compose.BackHandler
import com.aura.amp.data.Detail
import com.aura.amp.AuraConnectManager
import com.aura.amp.data.ArtistNavigator
import com.aura.amp.data.DetailNavigator
import com.aura.amp.data.FollowManager
import com.aura.amp.data.PlaylistManager
import com.aura.amp.data.UserPreferences
import com.aura.amp.data.AuraDailyQuoteClient
import com.aura.amp.player.AudioPlayerManager
import com.aura.amp.player.RepeatMode
import com.aura.amp.ui.components.ContextMenuNavigator
import com.aura.amp.ui.components.NotificationsSheet
import com.aura.amp.ui.components.TrackContextMenuSheet
import com.aura.amp.ui.model.Playlist
import com.aura.amp.ui.model.Track
import com.aura.amp.ui.theme.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun MainScreen() {
    val context = LocalContext.current
    var selectedItem by remember { mutableIntStateOf(0) }
    val items = listOf("Home", "Favorites", "Search", "Alerts", "Settings")
    val icons = listOf(
        Icons.Filled.Home,
        Icons.Filled.Favorite,
        Icons.Filled.Search,
        Icons.Filled.Notifications,
        Icons.Filled.Settings
    )

    // Collect Audio Player Manager States
    val currentTrack by AudioPlayerManager.currentTrack.collectAsState()
    val isPlaying by AudioPlayerManager.isPlaying.collectAsState()
    val progressFraction by AudioPlayerManager.progressFraction.collectAsState()
    val isShuffle by AudioPlayerManager.shuffle.collectAsState()
    val repeatMode by AudioPlayerManager.repeatMode.collectAsState()
    val detailStack by DetailNavigator.stack.collectAsState()
    val topDetail = detailStack.lastOrNull()
    val contextTrack by ContextMenuNavigator.currentTrack.collectAsState()
    val castTarget by AuraConnectManager.connectedTo.collectAsState()
    val castState by AuraConnectManager.remote.collectAsState()
    val showRemote by AuraConnectManager.showRemote.collectAsState()
    // Keep the TV's state fresh for the cast bar while casting.
    // When a TV session comes up, hand over what this phone was playing and pause the phone (like moving to a speaker).
    LaunchedEffect(Unit) {
        AuraConnectManager.onConnected = {
            if (AudioPlayerManager.isPlaying.value) {
                val (queue, index) = AudioPlayerManager.remainingQueue()
                val positionMs = AudioPlayerManager.currentPositionMs()
                val localRepeat = AudioPlayerManager.repeatMode.value
                val localShuffle = AudioPlayerManager.shuffle.value
                AudioPlayerManager.pause()
                // AuraPlay v2: the TV continues the same song from the same second.
                if (queue.isNotEmpty()) {
                    AuraConnectManager.castQueue(queue, index, positionMs)
                    if (localRepeat != RepeatMode.OFF) AuraConnectManager.setRepeatMode(localRepeat)
                    if (localShuffle) AuraConnectManager.setShuffle(true)
                }
            }
        }
    }

    var showFullPlayer by remember { mutableStateOf(false) }
    var showOnboarding by remember { mutableStateOf(!UserPreferences.isOnboardingCompleted(context)) }
    var showWelcome by remember { mutableStateOf(UserPreferences.shouldShowWelcome(context)) }
    var dailyQuote by remember { mutableStateOf(UserPreferences.getDailyQuote(context)) }
    var showNotificationsSheet by remember { mutableStateOf(false) }
    var showProfileScreen by remember { mutableStateOf(false) }
    var showFollowedArtistsScreen by remember { mutableStateOf(false) }
    var showAboutScreen by remember { mutableStateOf(false) }
    var highlightAboutQuality by remember { mutableStateOf(false) }
    var selectedServerName by remember { mutableStateOf<String?>(null) }
    var selectedPlaylist by remember { mutableStateOf<Playlist?>(null) }
    val unreadNotifications by com.aura.amp.data.AuraNotificationManager.unreadCount.collectAsState()

    val widgetOpenPlayerSignal by com.aura.amp.AuraWidgetEngine.openPlayerSignal.collectAsState()
    LaunchedEffect(widgetOpenPlayerSignal, currentTrack) {
        if (widgetOpenPlayerSignal > 0L && currentTrack != null) {
            com.aura.amp.AuraWidgetEngine.consumeOpenPlayer()
            showWelcome = false
            showFullPlayer = true
        }
    }

    // Initialize AudioPlayerManager with Application Context
    LaunchedEffect(Unit) {
        com.aura.amp.i18n.I18n.language = UserPreferences.getAppLanguage(context)
        AudioPlayerManager.init(context)
        AuraConnectManager.init(context)
        PlaylistManager.init(context)
        FollowManager.init(context)
        com.aura.amp.player.AuraEqualizerManager.init(context)
        if (UserPreferences.isAuraCoreConnected(context)) {
            com.aura.amp.repository.AuraSyncManager.startRealtimeSync(context)
        }
        // Check for new releases from followed artists
        com.aura.amp.data.AuraNotificationManager.checkFollowedArtistsNewReleases(context)
    }

    LaunchedEffect(showWelcome) {
        if (showWelcome) {
            UserPreferences.setWelcomeSeen(context)
            if (!UserPreferences.isDailyQuoteFresh(context)) {
                val fetched = withContext(Dispatchers.IO) { AuraDailyQuoteClient.fetch() }
                if (fetched != null) {
                    UserPreferences.saveDailyQuote(context, fetched.text, fetched.author)
                    dailyQuote = UserPreferences.getDailyQuote(context)
                }
            }
        }
    }

    // Periodic Progress Update Loop for Live Spectrum & Waveform Scrobbler
    LaunchedEffect(isPlaying) {
        while (isPlaying) {
            AudioPlayerManager.updateProgress()
            delay(200)
        }
    }

    // Opening an artist/album from inside the player (e.g. "Go to Artist" in the track menu) must close the
    // full-screen player, otherwise the new page opens hidden behind it.
    var lastStackSize by remember { mutableIntStateOf(0) }
    LaunchedEffect(detailStack.size) {
        if (detailStack.size > lastStackSize) showFullPlayer = false
        lastStackSize = detailStack.size
    }

    // System Back: close the full player first, then About, then detail pages, then followed artists overlay.
    BackHandler(enabled = showFullPlayer || showAboutScreen || detailStack.isNotEmpty() || showFollowedArtistsScreen) {
        when {
            showFullPlayer -> showFullPlayer = false
            showAboutScreen -> showAboutScreen = false
            detailStack.isNotEmpty() -> DetailNavigator.pop()
            showFollowedArtistsScreen -> showFollowedArtistsScreen = false
        }
    }

    // Notifications Dialog Sheet
    if (showNotificationsSheet) {
        NotificationsSheet(onDismiss = { showNotificationsSheet = false })
    }

    val showPlayerDock = showFullPlayer && currentTrack != null
    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(showFullPlayer, showAboutScreen, detailStack.size, showFollowedArtistsScreen) {
                var totalDragX = 0f
                detectHorizontalDragGestures(
                    onDragStart = { totalDragX = 0f },
                    onDragEnd = {
                        if (totalDragX > 120f) {
                            // Swipe Right -> Back
                            when {
                                showFullPlayer -> showFullPlayer = false
                                showAboutScreen -> showAboutScreen = false
                                detailStack.isNotEmpty() -> DetailNavigator.pop()
                                showFollowedArtistsScreen -> showFollowedArtistsScreen = false
                            }
                        }
                    },
                    onHorizontalDrag = { _, dragAmount ->
                        totalDragX += dragAmount
                    }
                )
            }
    ) {
        Scaffold(modifier = Modifier.fillMaxSize()) { paddingValues ->
            Box(
                modifier = Modifier
                    .padding(paddingValues)
                    .fillMaxSize()
            ) {
                when {
                    topDetail != null -> when (val d = topDetail!!) {
                        is Detail.Artist -> ArtistDetailScreen(
                            artistName = d.name,
                            artistCoverUrl = d.cover,
                            artistId = d.id,
                            onClose = { DetailNavigator.pop() },
                            onTrackSelect = { showFullPlayer = true }
                        )
                        is Detail.ArtistMore -> ArtistMoreScreen(
                            detail = d,
                            onClose = { DetailNavigator.pop() },
                            onTrackSelect = { showFullPlayer = true }
                        )
                        is Detail.Album -> AlbumDetailScreen(
                            albumTrack = d.album,
                            onClose = { DetailNavigator.pop() },
                            onTrackSelect = { showFullPlayer = true } // the screen already queued the album
                        )
                    }
                    showProfileScreen -> {
                        ProfileScreen(
                            onClose = { showProfileScreen = false },
                            onOpenAbout = {
                                highlightAboutQuality = false
                                showAboutScreen = true
                            }
                        )
                    }
                    selectedServerName == "AuraCore" || selectedServerName == "AuraMusic" || selectedServerName == "AM" -> {
                        AmcServerScreen(
                            onClose = { selectedServerName = null },
                            onTrackSelect = { showFullPlayer = true }
                        )
                    }
                    selectedServerName == "Emby" -> {
                        EmbyScreen(
                            onClose = { selectedServerName = null },
                            onTrackSelect = { showFullPlayer = true },
                        )
                    }
                    selectedServerName == "Jellyfin" -> {
                        JellyfinScreen(
                            onClose = { selectedServerName = null },
                            onTrackSelect = { showFullPlayer = true },
                        )
                    }
                    selectedServerName != null -> {
                        ServerDetailScreen(
                            serverName = selectedServerName!!,
                            onClose = { selectedServerName = null },
                            onTrackSelect = { showFullPlayer = true }
                        )
                    }
                    selectedPlaylist != null -> {
                        PlaylistDetailScreen(
                            playlist = selectedPlaylist!!,
                            onClose = { selectedPlaylist = null },
                            onTrackSelect = { showFullPlayer = true }
                        )
                    }
                    else -> {
                        when (selectedItem) {
                            0 -> if (showWelcome) {
                                WelcomeScreen(onContinue = {
                                    UserPreferences.setWelcomeSeen(context)
                                    showWelcome = false
                                }, userName = UserPreferences.getUserName(context).ifBlank { "Music lover" },
                                    quote = dailyQuote?.text ?: tr("Let the music move you, one day at a time."),
                                    quoteAuthor = dailyQuote?.author ?: "AuraAmp")
                            } else HomeScreen(
                                onTrackSelect = { track ->
                                    if (track.isAlbum) DetailNavigator.openAlbum(track) else showFullPlayer = true
                                },
                                onOpenProfile = { showProfileScreen = true },
                                onOpenServer = { serverName -> selectedServerName = serverName }
                            )
                            1 -> LibraryScreen(
                                onTrackSelect = { showFullPlayer = true },
                                onOpenProfile = { showProfileScreen = true },
                                onPlaylistSelect = { pl -> selectedPlaylist = pl },
                                onOpenServer = { serverName -> selectedServerName = serverName },
                                onSeeAllFollowedArtists = { showFollowedArtistsScreen = true }
                            )
                            2 -> SearchScreen(
                                onTrackSelect = { showFullPlayer = true }
                            )
                            3 -> LibraryScreen(
                                onTrackSelect = { showFullPlayer = true },
                                onOpenProfile = { showProfileScreen = true },
                                onPlaylistSelect = { pl -> selectedPlaylist = pl },
                                onOpenServer = { serverName -> selectedServerName = serverName },
                                onSeeAllFollowedArtists = { showFollowedArtistsScreen = true }
                            )
                            4 -> SettingsScreen(
                                onOpenAbout = { highlightQuality ->
                                    highlightAboutQuality = highlightQuality
                                    showAboutScreen = true
                                }
                            )
                        }
                    }
                }

                // Followed Artists full screen animated smoothly in from the right (sits underneath ArtistDetail)
                AnimatedVisibility(
                    visible = showFollowedArtistsScreen && topDetail == null,
                    enter = slideInHorizontally(animationSpec = tween(320)) { it } + fadeIn(tween(220)),
                    exit = slideOutHorizontally(animationSpec = tween(260)) { it } + fadeOut(tween(180)),
                    modifier = Modifier.fillMaxSize()
                ) {
                    FollowedArtistsScreen(onClose = { showFollowedArtistsScreen = false })
                }

                // About AuraAmp screen animated smoothly in from the right
                AnimatedVisibility(
                    visible = showAboutScreen,
                    enter = slideInHorizontally(animationSpec = tween(320)) { it } + fadeIn(tween(220)),
                    exit = slideOutHorizontally(animationSpec = tween(260)) { it } + fadeOut(tween(180)),
                    modifier = Modifier.fillMaxSize()
                ) {
                    AboutScreen(
                        highlightAudioQuality = highlightAboutQuality,
                        onClose = { showAboutScreen = false }
                    )
                }
            }
        }

        androidx.compose.animation.AnimatedVisibility(
            visible = showFullPlayer && currentTrack != null,
            modifier = Modifier.fillMaxSize().zIndex(1f),
            enter = slideInVertically(animationSpec = tween(650)) { height -> height } + fadeIn(tween(500)),
            exit = slideOutVertically(animationSpec = tween(350)) { height -> height } + fadeOut(tween(250))
        ) {
            PlayerScreen(track = currentTrack!!, onClose = { showFullPlayer = false })
        }

        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .zIndex(2f)
        ) {
            AnimatedContent(
                targetState = showPlayerDock,
                label = "playerDockMorph",
                transitionSpec = {
                    (slideInVertically { it / 2 } + fadeIn(tween(450))) togetherWith
                        (slideOutVertically { it / 2 } + fadeOut(tween(300)))
                }
            ) { playerDock ->
                if (playerDock) {
                    PlayerControlsDock(
                        isPlaying = isPlaying,
                        progressFraction = progressFraction,
                        isShuffle = isShuffle,
                        repeatMode = repeatMode,
                    )
                } else {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        if (currentTrack != null && !showWelcome) {
                            Box(modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp).offset(y = 5.dp)) {
                                FloatingMiniPlayerCard(
                                    track = currentTrack!!,
                                    isPlaying = isPlaying,
                                    progressFraction = progressFraction,
                                    onExpand = { showFullPlayer = true },
                                    onTogglePlay = { AudioPlayerManager.togglePlayPause() }
                                )
                            }
                        }
                        FloatingBottomNavBar(
                            selectedIndex = selectedItem,
                            icons = icons,
                            unreadNotifications = unreadNotifications,
                            onSelectIndex = { index ->
                                if (index == 3) showNotificationsSheet = true else {
                                    selectedItem = index
                                    showProfileScreen = false
                                    showFollowedArtistsScreen = false
                                    showAboutScreen = false
                                    DetailNavigator.clear()
                                    selectedServerName = null
                                    selectedPlaylist = null
                                }
                            }
                        )
                    }
                }
            }
        }

        // The TV remote, in the corner above the bottom menu (and the mini player when one is showing).
        if (!showFullPlayer && !showWelcome && contextTrack == null) {
            com.aura.amp.ui.components.TvRemoteButton(bottomInset = if (currentTrack != null) 176.dp else 104.dp)
        }
        if (showRemote) {
            com.aura.amp.ui.components.AuraConnectRemoteSheet(onDismiss = { AuraConnectManager.closeRemote() })
        }
        // One-tap pairing request from another device on this Wi-Fi (shown anywhere in the app).
        com.aura.amp.ui.components.AuraConnectIncomingPrompt()

        if (showOnboarding) {
            com.aura.amp.ui.components.MobileOnboardingOverlay(
                onFinished = { showOnboarding = false }
            )
        }

        // Global Track Context Menu Bottom Sheet (animated draggable ModalBottomSheet)
        if (contextTrack != null) {
            TrackContextMenuSheet(
                track = contextTrack!!,
                onDismiss = { ContextMenuNavigator.close() },
                onOpenInfo = { },
                onOpenArtist = {
                    val name = contextTrack!!.artist
                    val cover = contextTrack!!.coverUrl
                    ContextMenuNavigator.close()
                    ArtistNavigator.open(name, cover)
                }
            )
        }
    }
}

@Composable
private fun PlayerControlsDock(
    isPlaying: Boolean,
    progressFraction: Float,
    isShuffle: Boolean,
    repeatMode: RepeatMode,
) {
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 10.dp)
            .clip(RoundedCornerShape(10.dp)).border(1.dp, AuraBorderGlass, RoundedCornerShape(10.dp)),
        color = AuraNavPill
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 10.dp),
            horizontalArrangement = Arrangement.SpaceAround,
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = { AudioPlayerManager.toggleShuffle() }) {
                Icon(Icons.Default.Shuffle, "Shuffle", tint = if (isShuffle) AuraNavActiveBtn else Color.White)
            }
            IconButton(onClick = { AudioPlayerManager.previous() }) {
                Icon(Icons.Default.SkipPrevious, "Previous", tint = AuraTextPrimary)
            }
            PlaybackProgressButton(
                isPlaying = isPlaying,
                progressFraction = progressFraction,
                size = 44.dp,
                onClick = { AudioPlayerManager.togglePlayPause() },
            )
            IconButton(onClick = { AudioPlayerManager.next() }) {
                Icon(Icons.Default.SkipNext, "Next", tint = AuraTextPrimary)
            }
            IconButton(onClick = { AudioPlayerManager.cycleRepeat() }) {
                Icon(
                    imageVector = if (repeatMode == RepeatMode.ONE) Icons.Default.RepeatOne else Icons.Default.Repeat,
                    contentDescription = when (repeatMode) {
                        RepeatMode.OFF -> tr("Repeat off")
                        RepeatMode.ALL -> tr("Repeat playlist")
                        RepeatMode.ONE -> tr("Repeat 1")
                    },
                    tint = if (repeatMode == RepeatMode.OFF) Color.White else AuraNavActiveBtn
                )
            }
        }
    }
}

@Composable
fun FloatingMiniPlayerCard(
    track: Track,
    isPlaying: Boolean,
    progressFraction: Float,
    onExpand: () -> Unit,
    onTogglePlay: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .border(1.dp, AuraBorderGlass, RoundedCornerShape(10.dp))
            .clickable { onExpand() },
        shape = RoundedCornerShape(10.dp),
        colors = CardDefaults.cardColors(containerColor = AuraCard.copy(alpha = 0.88f))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .weight(1f)
                    .clickable { onExpand() }
            ) {
                if (track.coverUrl.isNotBlank()) {
                    AsyncImage(
                        model = track.coverUrl,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(46.dp)
                            .clip(RoundedCornerShape(10.dp))
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(46.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(AuraOrangeAccent),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("🎧", fontSize = 20.sp)
                    }
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = track.title,
                        style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary),
                        maxLines = 1
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = track.artist,
                        style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary),
                        maxLines = 1
                    )
                }
            }

            PlaybackProgressButton(
                isPlaying = isPlaying,
                progressFraction = progressFraction,
                size = 46.dp,
                onClick = onTogglePlay
            )
        }
    }
}

/**
 * Floating Main Menu with 10 dp corner radius (Container #242424, Active Button Circle #FE6800)
 */
@Composable
fun FloatingBottomNavBar(
    selectedIndex: Int,
    icons: List<androidx.compose.ui.graphics.vector.ImageVector>,
    unreadNotifications: Int = 0,
    onSelectIndex: (Int) -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 10.dp)
            .clip(RoundedCornerShape(10.dp))
            .border(1.dp, AuraBorderGlass, RoundedCornerShape(10.dp)),
        color = AuraNavPill
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(64.dp)
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            icons.forEachIndexed { index, icon ->
                val isSelected = index == selectedIndex
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .clip(CircleShape)
                        .clickable { onSelectIndex(index) },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = if (isSelected) AuraNavActiveBtn else Color.White.copy(alpha = 0.75f),
                        modifier = Modifier.size(22.dp)
                    )
                    if (index == 3 && unreadNotifications > 0) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(top = 8.dp, end = 8.dp)
                                .size(9.dp)
                                .clip(CircleShape)
                                .background(AuraOrangeAccent)
                        )
                    }
                }
            }
        }
    }
}

/** Mini player while casting: what the AuraConnect device is playing, with play/pause; tap opens the remote. */
@Composable
fun CastMiniBar(deviceName: String, state: AuraConnectManager.RemoteState?, onOpen: () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .border(1.dp, AuraOrangeAccent, RoundedCornerShape(22.dp))
            .clickable { onOpen() },
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = AuraCard)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(Modifier.size(46.dp).clip(RoundedCornerShape(14.dp)).background(AuraSurfaceVariant), contentAlignment = Alignment.Center) {
                Icon(Icons.Default.Cast, contentDescription = null, tint = AuraOrangeAccent)
            }
            Column(Modifier.weight(1f)) {
                Text(state?.title?.ifBlank { null } ?: tr("Casting to %s", deviceName),
                    style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary), maxLines = 1)
                Text(listOfNotNull(state?.artist?.ifBlank { null }, "on $deviceName").joinToString(" • "),
                    style = TextStyle(fontSize = 12.sp, color = AuraOrangeAccent), maxLines = 1)
            }
            Box(
                modifier = Modifier.size(44.dp).clip(CircleShape).background(AuraOrangeAccent)
                    .clickable { AuraConnectManager.togglePlay() },
                contentAlignment = Alignment.Center
            ) {
                Icon(if (state?.playing == true) Icons.Default.Pause else Icons.Default.PlayArrow,
                    contentDescription = tr("Play/Pause"), tint = AuraOnAccent, modifier = Modifier.size(24.dp))
            }
        }
    }
}
