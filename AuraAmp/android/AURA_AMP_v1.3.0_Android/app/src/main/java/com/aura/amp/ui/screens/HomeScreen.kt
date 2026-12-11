package com.aura.amp.ui.screens

import com.aura.amp.i18n.tr

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.aura.amp.data.UserPreferences
import com.aura.amp.player.AudioPlayerManager
import com.aura.amp.repository.MusicRepository
import com.aura.amp.ui.components.ContextMenuNavigator
import com.aura.amp.ui.components.ProfileSetupDialog
import com.aura.amp.ui.model.Track
import com.aura.amp.ui.theme.*
import com.aura.amp.util.GreetingUtils

@Composable
fun HomeScreen(
    onTrackSelect: (Track) -> Unit = {},
    onOpenProfile: () -> Unit = {},
    onOpenServer: (String) -> Unit = {}
) {
    val context = LocalContext.current
    val scrollState = rememberScrollState()

    // User Profile & Onboarding State
    var userName by remember { mutableStateOf(UserPreferences.getUserName(context).ifBlank { "Aura User" }) }
    var userAvatar by remember { mutableStateOf(UserPreferences.getUserAvatar(context)) }
    var showProfileDialog by remember { mutableStateOf(UserPreferences.isFirstLaunch(context)) }

    // Connected Servers Token Check
    val plexToken = remember { UserPreferences.getPlexAuthToken(context) }
    val deezerArl = remember { UserPreferences.getDeezerArlToken(context) }
    val embyConnected = remember { UserPreferences.isEmbyConnected(context) }
    val jellyfinConnected = remember { UserPreferences.isJellyfinConnected(context) }
    val amcConnected = remember { UserPreferences.isAmcConnected(context) }

    // AuraConnect TV Remote Sheet State

    // Dynamic Time-of-Day Greeting ("Good Morning!", "Good Afternoon!", "Good Evening!", "Good Night!")
    val dynamicGreeting = remember { GreetingUtils.getGreeting() }

    val categories = listOf("All", "Rock", "Pop", "Rap", "Party", "Trance", "Dance", "House", "EDM", "Metal")
    var selectedCategory by remember { mutableStateOf("All") }
    var categoryTracks by remember { mutableStateOf<List<Track>>(emptyList()) }
    var categoryLoading by remember { mutableStateOf(false) }

    // Live API Data States
    var heroRecommendations by remember { mutableStateOf<List<Track>>(emptyList()) }
    var topSongs by remember { mutableStateOf<List<Track>>(emptyList()) }
    var topAlbums by remember { mutableStateOf<List<Track>>(emptyList()) }
    var deezerReleases by remember { mutableStateOf<List<Track>>(emptyList()) }

    var selectedChartTab by remember { mutableIntStateOf(0) } // 0 = Top 10 Songs, 1 = Top 10 Albums

    // Fetch Live API Data on Launch (reactively reflects AuraCore music library updates)
    val amcTracks by com.aura.amp.repository.AmcManager.libraryTracks.collectAsState()
    var serverTracks by remember { mutableStateOf<List<Track>>(emptyList()) }

    LaunchedEffect(Unit) {
        heroRecommendations = MusicRepository.fetchHeroRecommendations()
        topSongs = MusicRepository.fetchiTunesTopSongs()
        topAlbums = MusicRepository.fetchiTunesTopAlbums()
        deezerReleases = MusicRepository.fetchDeezerReleases()

        if (UserPreferences.isAmcConnected(context)) {
            com.aura.amp.repository.AmcManager.fetchMusic(context)
        }

        val srvList = mutableListOf<Track>()
        val plexToken = UserPreferences.getPlexAuthToken(context)
        if (plexToken.isNotBlank()) {
            srvList.addAll(com.aura.amp.repository.PlexManager.fetchPlexTracks(plexToken).map { it.copy(origin = "plex") })
        }
        if (UserPreferences.isEmbyConnected(context)) {
            val url = UserPreferences.getEmbyServerUrl(context)
            val uid = UserPreferences.getEmbyUserId(context)
            val tok = UserPreferences.getEmbyAccessToken(context)
            srvList.addAll(com.aura.amp.repository.EmbyManager.fetchMusic(url, uid, tok).map { it.copy(origin = "emby") })
        }
        if (UserPreferences.isJellyfinConnected(context)) {
            val url = UserPreferences.getJellyfinServerUrl(context)
            val uid = UserPreferences.getJellyfinUserId(context)
            val tok = UserPreferences.getJellyfinAccessToken(context)
            srvList.addAll(com.aura.amp.repository.JellyfinManager.fetchMusic(url, uid, tok).map { it.copy(origin = "jellyfin") })
        }
        serverTracks = srvList
    }

    // Fetch genuine Deezer genre/category tracks when user selects a category pill
    LaunchedEffect(selectedCategory) {
        if (selectedCategory == "All") {
            categoryTracks = emptyList()
            categoryLoading = false
        } else {
            categoryLoading = true
            categoryTracks = MusicRepository.fetchCategoryTracks(selectedCategory)
            categoryLoading = false
        }
    }

    // Category Filtered Data
    val filteredRecommendations = remember(selectedCategory, heroRecommendations, categoryTracks) {
        if (selectedCategory != "All" && categoryTracks.isNotEmpty()) {
            categoryTracks.take(5)
        } else {
            if (heroRecommendations.isNotEmpty()) heroRecommendations else fallbackHeroList()
        }
    }

    val filteredTopSongs = remember(selectedCategory, topSongs, categoryTracks) {
        if (selectedCategory != "All" && categoryTracks.isNotEmpty()) {
            val rest = categoryTracks.drop(5).take(10)
            if (rest.isNotEmpty()) rest else categoryTracks.take(10)
        } else {
            topSongs
        }
    }

    // First-Launch Onboarding / Edit Profile Dialog
    if (showProfileDialog) {
        ProfileSetupDialog(
            onDismiss = { showProfileDialog = false },
            onProfileSaved = { newName, newAvatar ->
                userName = newName
                userAvatar = newAvatar
            }
        )
    }

    // AuraConnect TV Remote Control Sheet

    Column(
        modifier = Modifier
            .fillMaxSize()
            .auraBackground()
            .verticalScroll(scrollState)
            .padding(start = 20.dp, top = 20.dp, end = 20.dp, bottom = 190.dp),
        verticalArrangement = Arrangement.spacedBy(22.dp)
    ) {
        // Top Left Profile Avatar Menu & Top Right AuraConnect TV Remote Icon
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.clickable { onOpenProfile() }
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(AuraCard)
                        .border(1.dp, AuraBorderGlass, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Text(userAvatar, fontSize = 22.sp)
                }

                Column {
                    Text(
                        text = dynamicGreeting,
                        style = TextStyle(fontSize = 11.sp, color = AuraTextSecondary)
                    )
                    Text(
                        text = userName,
                        style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary)
                    )
                }
            }

            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(AuraCard)
                    .border(1.dp, AuraBorderGlass, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                IconButton(onClick = { com.aura.amp.AuraConnectManager.openRemote() }) {
                    Icon(
                        imageVector = Icons.Default.Tv,
                        contentDescription = tr("AuraConnect TV Remote"),
                        tint = AuraOrangeAccent,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }

        // Connected Media Servers Section (Positioned ABOVE Select Categories)
        val connectedServers = remember(plexToken, deezerArl, embyConnected, jellyfinConnected, amcConnected) {
            val list = mutableListOf<String>()
            if (amcConnected) list.add("AuraCore")
            if (plexToken.isNotBlank()) list.add("Plex")
            if (deezerArl.isNotBlank()) list.add("Eclipse")
            if (embyConnected) list.add("Emby")
            if (jellyfinConnected) list.add("Jellyfin")
            list
        }

        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                text = tr("Servers"),
                style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary)
            )

            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                items(connectedServers) { server ->
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(24.dp))
                            .background(AuraCard)
                            .border(1.dp, AuraBorderGlass, RoundedCornerShape(24.dp))
                            .clickable { onOpenServer(server) }
                            .padding(horizontal = 20.dp, vertical = 10.dp)
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(AuraStatusGreen)
                            )
                            Text(
                                text = server,
                                style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary)
                            )
                        }
                    }
                }
            }
        }

        // Category Pills (Text REMAINS WHITE even in active status!)
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                text = tr("Select Categories"),
                style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary)
            )

            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                items(categories) { cat ->
                    val isSelected = cat == selectedCategory
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(24.dp))
                            .background(if (isSelected) AuraOrangeAccent else AuraPill)
                            .border(1.dp, if (isSelected) AuraOrangeAccent else AuraBorderGlass, RoundedCornerShape(24.dp))
                            .clickable { selectedCategory = cat }
                            .padding(horizontal = 20.dp, vertical = 10.dp)
                    ) {
                        Text(
                            text = cat,
                            style = TextStyle(
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (isSelected) AuraOnAccent else AuraTextPrimary
                            )
                        )
                    }
                }
            }
        }

        // Hero Section: "Aura Recommended" (5 Tracks from Deezer API)
        HeroRecommendationsSection(
            recommendations = filteredRecommendations,
            onTrackSelect = { track ->
                AudioPlayerManager.playTrack(track, context)
                onTrackSelect(track)
            }
        )

        // iTunes Top 10 Chart Section (2 Tabs: Top 10 Songs & Top 10 Albums)
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Text(
                        text = tr("Top 10 Songs"),
                        style = TextStyle(
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (selectedChartTab == 0) AuraOrangeAccent else AuraTextSecondary
                        ),
                        modifier = Modifier.clickable { selectedChartTab = 0 }
                    )

                    Text(
                        text = tr("Top 10 Albums"),
                        style = TextStyle(
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (selectedChartTab == 1) AuraOrangeAccent else AuraTextSecondary
                        ),
                        modifier = Modifier.clickable { selectedChartTab = 1 }
                    )
                }

                Text(
                    text = if (selectedCategory == "All") "iTunes NO" else "Deezer • $selectedCategory",
                    style = TextStyle(fontSize = 11.sp, color = AuraTextSecondary)
                )
            }

            if (categoryLoading && selectedCategory != "All") {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(vertical = 4.dp)
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp, color = AuraOrangeAccent)
                    Text("Laster $selectedCategory…", style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary))
                }
            }

            val currentList = if (selectedChartTab == 0) {
                filteredTopSongs
            } else {
                topAlbums
            }

            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                currentList.forEachIndexed { index, track ->
                    ChartTrackRow(
                        index = index + 1,
                        track = track,
                        onClick = {
                            if (!track.isAlbum) AudioPlayerManager.playTrack(track, context)
                            onTrackSelect(track)
                        }
                    )
                }
            }
        }

        // News / New Releases Section: "Latest" (10 Items Rail from Deezer API)
        if (deezerReleases.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = tr("Latest"),
                    style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary)
                )

                LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    items(deezerReleases) { track ->
                        FeaturedPosterCard(
                            track = track,
                            onClick = {
                                if (!track.isAlbum) AudioPlayerManager.playTrack(track, context)
                                onTrackSelect(track)
                            }
                        )
                    }
                }
            }
        }

        // Latest From AuraMusic Rail
        if (amcTracks.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = tr("Latest From AuraMusic"),
                        style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary)
                    )
                    Text(
                        text = tr("See all (%s) →", amcTracks.size),
                        style = TextStyle(fontSize = 12.sp, color = AuraOrangeAccent, fontWeight = FontWeight.Bold),
                        modifier = Modifier.clickable { onOpenServer("AuraMusic") }
                    )
                }

                LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    items(amcTracks.take(10)) { track ->
                        FeaturedPosterCard(
                            track = track,
                            onClick = {
                                AudioPlayerManager.playTrack(track, context)
                                onTrackSelect(track)
                            }
                        )
                    }
                }
            }
        }

        // Latest From Media Servers (Plex / Emby / Jellyfin) Rail
        if (serverTracks.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = tr("Latest From Media Servers (Plex / Emby / Jellyfin)"),
                    style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary)
                )

                LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    items(serverTracks.take(10)) { track ->
                        FeaturedPosterCard(
                            track = track,
                            onClick = {
                                AudioPlayerManager.playTrack(track, context)
                                onTrackSelect(track)
                            }
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(100.dp))
    }
}

/**
 * Hero Recommendations Carousel Card: "Aura Recommended"
 */
@Composable
fun HeroRecommendationsSection(
    recommendations: List<Track>,
    onTrackSelect: (Track) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = tr("Aura Recommended"),
                    style = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary)
                )
                Text(
                    text = tr("5 Tracks"),
                    style = TextStyle(fontSize = 11.sp, color = AuraOrangeAccent, fontWeight = FontWeight.Bold)
                )
            }

            Spacer(modifier = Modifier.height(14.dp))

            LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                itemsIndexed(recommendations.take(5)) { index, track ->
                    HeroTrackChip(index = index + 1, track = track, onClick = { onTrackSelect(track) })
                }
            }
    }
}

@Composable
fun HeroTrackChip(index: Int, track: Track, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .width(148.dp)
            .clickable { onClick() }
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xFF242727)),
                contentAlignment = Alignment.Center,
            ) {
                if (track.coverUrl.isNotBlank()) {
                    AsyncImage(
                        model = track.coverUrl,
                        contentDescription = tr("%s album cover", track.title),
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Text("#$index", color = AuraTextPrimary, fontWeight = FontWeight.Bold, fontSize = 22.sp)
                }
            }
            Text(
                text = track.title,
                style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = AuraTextPrimary),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = track.artist,
                style = TextStyle(fontSize = 11.sp, color = AuraTextSecondary),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
fun ChartTrackRow(index: Int, track: Track, playlistId: String? = null, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(AuraCard)
            .border(1.dp, AuraBorderGlass, RoundedCornerShape(16.dp))
            .clickable { onClick() }
            .padding(12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f)
        ) {
            Text(
                text = String.format("%02d", index),
                style = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Bold, color = AuraOrangeAccent)
            )

            if (track.coverUrl.isNotBlank()) {
                AsyncImage(
                    model = track.coverUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(10.dp))
                )
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = track.title,
                    style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(2.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (!track.isAlbum) {
                        com.aura.amp.ui.components.DownloadIndicator(track.id, Modifier.padding(end = 4.dp), size = 13.dp)
                    }
                    Text(
                        text = track.artist,
                        style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )

                    val badgeText = when (track.origin) {
                        "local" -> tr("📁 Local")
                        "amc" -> tr("☁️ AMC")
                        "plex" -> tr("▶️ Plex")
                        "emby" -> tr("🟢 Emby")
                        "jellyfin" -> tr("🟣 Jellyfin")
                        else -> null
                    }
                    if (badgeText != null) {
                        Surface(
                            shape = RoundedCornerShape(99.dp),
                            color = Color(0x33FE6800),
                            modifier = Modifier.padding(start = 6.dp)
                        ) {
                            Text(
                                text = badgeText,
                                color = AuraOrangeAccent,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.width(8.dp))

        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            // 3 Vertical Dots Context Menu Trigger Button
            IconButton(onClick = { ContextMenuNavigator.open(track, playlistId) }) {
                Icon(
                    imageVector = Icons.Default.MoreVert,
                    contentDescription = tr("Options"),
                    tint = AuraTextPrimary
                )
            }

            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(AuraOrangeAccent),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.PlayArrow,
                    contentDescription = tr("Play"),
                    tint = AuraOnAccent,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

@Composable
fun FeaturedPosterCard(track: Track, onClick: () -> Unit) {
    Card(
        modifier = Modifier
            .width(160.dp)
            .height(220.dp)
            .clip(RoundedCornerShape(24.dp))
            .border(1.dp, AuraBorderGlass, RoundedCornerShape(24.dp))
            .clickable { onClick() },
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = AuraCard)
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.BottomStart
        ) {
            if (track.coverUrl.isNotBlank()) {
                AsyncImage(
                    model = track.coverUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color(0xFF2B2B2B))
                )
            }

            // Dark Gradient Overlay for text legibility
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color.Transparent, Color(0xE6000000))
                        )
                    )
            )

            Column(modifier = Modifier.padding(14.dp)) {
                Text(
                    text = track.title,
                    style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = track.artist,
                    style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

private fun fallbackHeroList() = emptyList<Track>()
private fun fallbackSongsList() = emptyList<Track>()
private fun fallbackAlbumsList() = emptyList<Track>()
private fun fallbackReleasesList() = emptyList<Track>()
