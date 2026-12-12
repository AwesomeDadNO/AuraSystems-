package com.aura.amp.ui.screens

import com.aura.amp.i18n.tr

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.Tv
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.aura.amp.data.ArtistNavigator
import com.aura.amp.data.DownloadManager
import com.aura.amp.data.FollowManager
import com.aura.amp.data.LocalAudioManager
import com.aura.amp.data.PlaylistManager
import com.aura.amp.data.UserPreferences
import com.aura.amp.player.AudioPlayerManager
import com.aura.amp.ui.components.ContextMenuNavigator
import com.aura.amp.ui.components.CreatePlaylistDialog
import com.aura.amp.ui.components.DownloadedGreen
import com.aura.amp.ui.components.LIKED_COLLECTION_KEY
import com.aura.amp.ui.components.OfflineSwitchCard
import com.aura.amp.ui.components.playlistCollectionKey
import com.aura.amp.ui.model.Playlist
import com.aura.amp.ui.model.Track
import com.aura.amp.ui.theme.*
import kotlinx.coroutines.launch

@Composable
fun LibraryScreen(
    onTrackSelect: (Track) -> Unit = {},
    onOpenProfile: () -> Unit = {},
    onPlaylistSelect: (Playlist) -> Unit = {},
    onOpenServer: (String) -> Unit = {},
    onSeeAllFollowedArtists: () -> Unit = {}
) {
    val context = LocalContext.current
    var showCreatePlaylistDialog by remember { mutableStateOf(false) }
    var showAllLiked by remember { mutableStateOf(false) }
    var showAllDownloaded by remember { mutableStateOf(false) }
    var importNotice by remember { mutableStateOf<String?>(null) }
    var importingLocalFiles by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val localTracks by LocalAudioManager.localTracks.collectAsState()
    val localAudioPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) scope.launch {
            importingLocalFiles = true
            val summary = LocalAudioManager.importFiles(context, uris)
            importingLocalFiles = false
            importNotice = when {
                summary.imported > 0 && summary.skipped > 0 -> tr("%s imported, %s skipped", summary.imported, summary.skipped)
                summary.imported > 0 -> "${summary.imported} local ${if (summary.imported == 1) "file" else "files"} imported"
                else -> tr("No supported audio files were imported")
            }
        }
    }

    val userAvatar = remember { UserPreferences.getUserAvatar(context) }

    // AMC State (reactively reflects AuraCore music library updates)
    val isAmcConnected = remember { UserPreferences.isAmcConnected(context) }
    val amcServerName = remember { UserPreferences.getAmcServerName(context) }
    val amcTracks by com.aura.amp.repository.AmcManager.libraryTracks.collectAsState()
    var isLoadingAmc by remember { mutableStateOf(false) }

    LaunchedEffect(isAmcConnected) {
        if (isAmcConnected) {
            isLoadingAmc = true
            com.aura.amp.repository.AmcManager.fetchMusic(context)
            isLoadingAmc = false
        }
    }

    // Collect Data from Managers
    val likedTracks by PlaylistManager.likedTracks.collectAsState()
    val userPlaylists by PlaylistManager.userPlaylists.collectAsState()
    val followedArtists by FollowManager.followedArtists.collectAsState()
    val activeTrack by AudioPlayerManager.currentTrack.collectAsState()
    val isPlaying by AudioPlayerManager.isPlaying.collectAsState()
    val downloadedIds by DownloadManager.downloaded.collectAsState()
    val knownTracks by DownloadManager.tracks.collectAsState()
    val downloadQueue by DownloadManager.queue.collectAsState()
    // Downloaded songs with metadata — playable with no network.
    val downloadedTracks = remember(downloadedIds, knownTracks) {
        downloadedIds.mapNotNull { knownTracks[it] }.sortedBy { it.title.lowercase() }
    }

    LaunchedEffect(Unit) {
        PlaylistManager.init(context)
        FollowManager.init(context)
        LocalAudioManager.init(context)
    }

    if (showCreatePlaylistDialog) {
        CreatePlaylistDialog(
            onDismiss = { showCreatePlaylistDialog = false },
            onPlaylistCreated = { }
        )
    }


    Column(
        modifier = Modifier
            .fillMaxSize()
            .auraBackground()
            .verticalScroll(rememberScrollState())
            .padding(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 190.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Top Bar: Profile Avatar, "Your Library" (White + Orange), Top-Right TV Remote Icon
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(CircleShape)
                    .background(AuraCard)
                    .border(1.dp, AuraBorderGlass, CircleShape)
                    .clickable { onOpenProfile() },
                contentAlignment = Alignment.Center
            ) {
                Text(userAvatar, fontSize = 20.sp)
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(com.aura.amp.i18n.twoTone("Your Library").first, style = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary))
                Text(com.aura.amp.i18n.twoTone("Your Library").second, style = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.Bold, color = AuraOrangeAccent))
            }

            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(CircleShape)
                    .background(AuraCard)
                    .border(1.dp, AuraBorderGlass, CircleShape)
                    .clickable { com.aura.amp.AuraConnectManager.openRemote() },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Tv,
                    contentDescription = tr("AuraConnect TV Remote"),
                    tint = AuraOrangeAccent,
                    modifier = Modifier.size(20.dp)
                )
            }
        }

        // 1. Your Playlists Section (Grid with 2 per row)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(com.aura.amp.i18n.twoTone("Your Playlists").first, style = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary))
                Text(com.aura.amp.i18n.twoTone("Your Playlists").second, style = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.Bold, color = AuraOrangeAccent))
            }
            IconButton(onClick = { showCreatePlaylistDialog = true }) {
                Icon(Icons.Default.Add, contentDescription = tr("New Playlist"), tint = AuraOrangeAccent)
            }
        }

        if (userPlaylists.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                userPlaylists.chunked(2).forEach { rowItems ->
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        rowItems.forEach { pl ->
                            Box(Modifier.weight(1f)) { UserPlaylistGridItem(playlist = pl, onClick = { onPlaylistSelect(pl) }) }
                        }
                        if (rowItems.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
        }

        // 2. Followed Artists: preview up to 9 in a 3-column grid, "See all" slides in full FollowedArtistsScreen from the right.
        if (followedArtists.isNotEmpty()) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(com.aura.amp.i18n.twoTone("Followed Artists").first, style = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary))
                    Text(com.aura.amp.i18n.twoTone("Followed Artists").second, style = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.Bold, color = AuraOrangeAccent))
                }
                Text(
                    text = tr("See all (%s)", followedArtists.size) + " →",
                    style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Bold, color = AuraOrangeAccent),
                    modifier = Modifier.clickable { onSeeAllFollowedArtists() }
                )
            }
            val shownArtists = followedArtists.take(9)
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                shownArtists.chunked(3).forEach { rowArtists ->
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.fillMaxWidth()) {
                        rowArtists.forEach { artist ->
                            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { FollowedArtistCircle(artist) }
                        }
                        repeat(3 - rowArtists.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }

        // 3. Liked Songs: the 5 latest, with a button to see them all.
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(com.aura.amp.i18n.twoTone("Liked Songs").first, style = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary))
                Text(com.aura.amp.i18n.twoTone("Liked Songs").second, style = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.Bold, color = AuraOrangeAccent))
            }
            if (likedTracks.size > 5) {
                Text(
                    text = if (showAllLiked) tr("Show less") else tr("See all (%s)", likedTracks.size),
                    style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Bold, color = AuraOrangeAccent),
                    modifier = Modifier.clickable { showAllLiked = !showAllLiked }
                )
            }
        }

        if (likedTracks.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(140.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(AuraCard),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("♡", fontSize = 36.sp, color = AuraTextSecondary)
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(tr("No liked songs yet"), style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary))
                }
            }
        } else {
            OfflineSwitchCard(collectionKey = LIKED_COLLECTION_KEY, name = "Liked Songs", tracks = likedTracks)
            val shownLiked = if (showAllLiked) likedTracks else likedTracks.take(5)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                shownLiked.forEach { track ->
                    LikedTrackRow(
                        track = track,
                        isPlaying = activeTrack?.id == track.id && isPlaying,
                        onClick = {
                            AudioPlayerManager.playQueue(likedTracks, likedTracks.indexOf(track))
                            onTrackSelect(track)
                        }
                    )
                }
            }
        }

        // Local Files: imported copies are managed by AuraAmp and remain playable offline.
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(com.aura.amp.i18n.twoTone("Local Files").first, style = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary))
                    Text(com.aura.amp.i18n.twoTone("Local Files").second, style = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.Bold, color = AuraOrangeAccent))
                }
                TextButton(onClick = { localAudioPicker.launch(arrayOf("audio/*")) }, enabled = !importingLocalFiles) {
                    if (importingLocalFiles) CircularProgressIndicator(modifier = Modifier.size(17.dp), strokeWidth = 2.dp, color = AuraOrangeAccent)
                    else Icon(Icons.Default.Add, contentDescription = null, tint = AuraOrangeAccent)
                    Spacer(Modifier.width(4.dp))
                    Text(if (importingLocalFiles) "Importing" else tr("Add files"), color = AuraOrangeAccent)
                }
            }
            importNotice?.let { Text(it, style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary)) }
            if (localTracks.isEmpty()) {
                Text(tr("Import MP3, WAV or M4A files from your device."), style = TextStyle(fontSize = 13.sp, color = AuraTextSecondary))
            } else {
                localTracks.forEachIndexed { index, track ->
                    LocalAudioRow(
                        track = track,
                        isPlaying = activeTrack?.id == track.id && isPlaying,
                        onClick = {
                            AudioPlayerManager.playQueue(localTracks, index, context)
                            onTrackSelect(track)
                        },
                        onRemove = { com.aura.amp.ui.components.deleteLocalTrack(context, track) },
                    )
                }
            }
        }

        // AuraMusic Companion (AMC) Section
        if (isAmcConnected) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(com.aura.amp.i18n.twoTone("AuraCore Music Engine").first, style = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary))
                        Text(com.aura.amp.i18n.twoTone("AuraCore Music Engine").second, style = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.Bold, color = AuraOrangeAccent))
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = { localAudioPicker.launch(arrayOf("audio/*")) }, enabled = !importingLocalFiles) {
                            Icon(Icons.Default.Add, contentDescription = null, tint = AuraOrangeAccent, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(2.dp))
                            Text(tr("Add files"), color = AuraOrangeAccent, fontSize = 12.sp)
                        }
                        Text(
                            text = if (amcTracks.size > 20) tr("Open server (%s) →", amcTracks.size) else amcServerName.ifBlank { "AuraCore" },
                            style = TextStyle(fontSize = 13.sp, color = AuraOrangeAccent, fontWeight = FontWeight.Bold),
                            modifier = Modifier.clickable { onOpenServer("AuraCore") }
                        )
                    }
                }

                if (isLoadingAmc) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = AuraOrangeAccent)
                        Text(tr("Loading music from AMC …"), fontSize = 12.sp, color = AuraTextSecondary)
                    }
                } else if (amcTracks.isEmpty()) {
                    Text(tr("No songs in the AMC library yet. Choose a music folder on the admin page."), style = TextStyle(fontSize = 13.sp, color = AuraTextSecondary))
                } else {
                    val shownAmcTracks = amcTracks.take(20)
                    shownAmcTracks.forEachIndexed { index, track ->
                        LikedTrackRow(
                            track = track,
                            isPlaying = activeTrack?.id == track.id && isPlaying,
                            onClick = {
                                AudioPlayerManager.playQueue(amcTracks, index, context)
                                onTrackSelect(track)
                            }
                        )
                    }
                    if (amcTracks.size > 20) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(AuraCard)
                                .clickable { onOpenServer("AuraMusic") }
                                .padding(12.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(tr("Show all %s songs on the server →", amcTracks.size), fontWeight = FontWeight.Bold, color = AuraOrangeAccent, fontSize = 13.sp)
                        }
                    }
                }
            }
        }

        // 4. Downloaded: everything stored on the phone, playable offline.
        if (downloadedTracks.isNotEmpty() || downloadQueue.isNotEmpty()) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(com.aura.amp.i18n.twoTone("Downloaded songs").first, style = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary))
                    Text(com.aura.amp.i18n.twoTone("Downloaded songs").second, style = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.Bold, color = AuraOrangeAccent))
                }
                if (downloadedTracks.size > 5) {
                    Text(
                        text = if (showAllDownloaded) tr("Show less") else tr("See all (%s)", downloadedTracks.size),
                        style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Bold, color = AuraOrangeAccent),
                        modifier = Modifier.clickable { showAllDownloaded = !showAllDownloaded }
                    )
                }
            }
            if (downloadQueue.isNotEmpty()) {
                Text(
                    "Downloading ${downloadQueue.size} ${if (downloadQueue.size == 1) "song" else "songs"} in the background…",
                    style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary)
                )
            }
            val shownDownloaded = if (showAllDownloaded) downloadedTracks else downloadedTracks.take(5)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                shownDownloaded.forEach { track ->
                    LikedTrackRow(
                        track = track,
                        isPlaying = activeTrack?.id == track.id && isPlaying,
                        onClick = {
                            AudioPlayerManager.playQueue(downloadedTracks, downloadedTracks.indexOf(track))
                            onTrackSelect(track)
                        }
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(90.dp))
    }
}

/** A circular followed-artist avatar with the name underneath; tapping opens the artist. */
@Composable
private fun FollowedArtistCircle(artist: com.aura.amp.data.FollowedArtist) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.clickable { ArtistNavigator.open(artist.name, artist.cover, artist.id) }
    ) {
        if (artist.cover.isNotBlank()) {
            AsyncImage(
                model = artist.cover,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(64.dp).clip(CircleShape).border(2.dp, AuraOrangeAccent, CircleShape)
            )
        } else {
            Box(
                modifier = Modifier.size(64.dp).clip(CircleShape).background(AuraCard).border(2.dp, AuraOrangeAccent, CircleShape),
                contentAlignment = Alignment.Center
            ) { Text("🎤", fontSize = 24.sp) }
        }
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = artist.name,
            style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun UserPlaylistGridItem(playlist: Playlist, onClick: () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .height(72.dp)
            .clip(RoundedCornerShape(16.dp))
            .clickable { onClick() },
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = AuraCard)
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(AuraOrangeAccent),
                contentAlignment = Alignment.Center
            ) {
                if (playlist.coverUrl.isNotBlank()) {
                    AsyncImage(model = playlist.coverUrl, contentDescription = tr("%s cover", playlist.name),
                        contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                } else Text("🎵", fontSize = 18.sp)
            }
            val offline by DownloadManager.collections.collectAsState()
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = playlist.name,
                    style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (offline.containsKey(playlistCollectionKey(playlist.id))) {
                        Icon(
                            Icons.Default.DownloadDone, contentDescription = tr("Available offline"), tint = DownloadedGreen,
                            modifier = Modifier.padding(end = 3.dp).size(12.dp)
                        )
                    }
                    Text(
                        text = playlist.subtitle,
                        style = TextStyle(fontSize = 10.sp, color = AuraTextSecondary),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
fun LikedTrackRow(track: Track, isPlaying: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(if (isPlaying) AuraSurfaceVariant else AuraCard)
            .border(1.dp, AuraBorderGlass, RoundedCornerShape(16.dp))
            .clickable { onClick() }
            .padding(vertical = 10.dp, horizontal = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f)
        ) {
            if (isPlaying) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                    contentDescription = tr("Playing"),
                    tint = AuraOrangeAccent,
                    modifier = Modifier.size(20.dp)
                )
            } else if (track.coverUrl.isNotBlank()) {
                AsyncImage(
                    model = track.coverUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(42.dp)
                        .clip(RoundedCornerShape(10.dp))
                )
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = track.title,
                    style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(2.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    com.aura.amp.ui.components.DownloadIndicator(track.id, Modifier.padding(end = 4.dp), size = 13.dp)
                    Text(
                        text = track.artist,
                        style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        Spacer(modifier = Modifier.width(8.dp))

        IconButton(onClick = { ContextMenuNavigator.open(track) }) {
            Icon(
                imageVector = Icons.Default.MoreVert,
                contentDescription = tr("Options"),
                tint = AuraTextPrimary
            )
        }
    }
}

@Composable
private fun LocalAudioRow(track: Track, isPlaying: Boolean, onClick: () -> Unit, onRemove: () -> Unit) {
    var editing by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    if (editing) {
        com.aura.amp.ui.components.LocalTrackEditorDialog(
            track = track,
            onDismiss = { editing = false },
            onSaved = { AudioPlayerManager.refreshTrack(it) },
        )
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            containerColor = AuraCard,
            title = { Text(tr("Delete from device?"), color = AuraTextPrimary, fontWeight = FontWeight.Bold) },
            text = {
                Text(tr("\"%s\" is removed from AURA AMP, all playlists and Liked Songs. ", track.title) +
                    "The original file you imported it from is not touched.", color = AuraTextSecondary)
            },
            confirmButton = {
                TextButton(onClick = { confirmDelete = false; onRemove() }) {
                    Text(tr("Delete"), color = Color(0xFFE74C3C), fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(tr("Cancel"), color = AuraTextSecondary) } },
        )
    }
    Row(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
            .background(if (isPlaying) AuraSurfaceVariant else AuraCard)
            .border(1.dp, AuraBorderGlass, RoundedCornerShape(16.dp))
            .clickable(onClick = onClick).padding(start = 8.dp, top = 8.dp, end = 0.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier.size(44.dp).clip(RoundedCornerShape(10.dp)).background(AuraSurfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            if (track.coverUrl.isNotBlank()) {
                coil.compose.AsyncImage(model = track.coverUrl, contentDescription = null,
                    contentScale = androidx.compose.ui.layout.ContentScale.Crop, modifier = Modifier.fillMaxSize())
            } else {
                Icon(Icons.Default.MusicNote, contentDescription = null, tint = AuraTextSecondary)
            }
        }
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary))
            Text(track.artist, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary))
        }
        IconButton(onClick = { editing = true }) {
            Icon(Icons.Default.Edit, contentDescription = tr("Edit song info"), tint = AuraTextSecondary)
        }
        IconButton(onClick = { com.aura.amp.ui.components.ContextMenuNavigator.open(track) }) {
            Icon(Icons.Default.MoreVert, contentDescription = tr("More options"), tint = AuraTextPrimary)
        }
        IconButton(onClick = { confirmDelete = true }) {
            Icon(Icons.Default.DeleteOutline, contentDescription = tr("Delete local file"), tint = AuraTextSecondary)
        }
    }
}
