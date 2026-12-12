package com.aura.amp.ui.screens

import com.aura.amp.i18n.tr

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed as gridItemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.ViewList
import androidx.compose.material.icons.filled.Search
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
import com.aura.amp.data.PlaylistManager
import com.aura.amp.player.AudioPlayerManager
import com.aura.amp.ui.model.Track
import com.aura.amp.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.aura.amp.repository.MusicRepository
import com.aura.amp.repository.DeezerApi
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

import android.widget.Toast
import com.aura.amp.repository.AmcManager
import com.aura.amp.repository.AmcMusicSearchItem
import com.aura.amp.data.UserPreferences

/** A heterogeneous search result: the filter tab decides which Deezer endpoint is queried, so each tab returns a
 *  genuinely different kind of result (not the same tracks filtered client-side). */
sealed class SearchItem {
    data class TrackItem(val track: Track) : SearchItem()
    data class ArtistItem(val id: String, val name: String, val picture: String, val fans: Long = 0L) : SearchItem()
    data class AlbumItem(val id: String, val title: String, val artist: String, val cover: String) : SearchItem()
    data class PlaylistItem(val id: String, val title: String, val cover: String, val count: Int) : SearchItem()
    data class AmcDownloadableItem(val item: AmcMusicSearchItem) : SearchItem()
}

private enum class DiscoveryCategory(val title: String) {
    TRENDING("Trending Now"),
    TOP_50_NORWAY("Top 50 Norway"),
    NEW_MUSIC("New Music"),
    AURA_RECOMMENDED("Aura Recommended"),
    MOOD_HAPPY("Happy ☀️"),
    MOOD_CHILL("Chill 🌊"),
    MOOD_FOCUS("Focus 🎧"),
    MOOD_ENERGETIC("Energetic ⚡"),
    MOOD_SAD("Sad 🌧️"),
    MOOD_ROMANTIC("Romantic ❤️"),
    MOOD_RELAXED("Relaxed ☁️"),
    MOOD_SLEEP("Sleep 🌙"),
    MOOD_MOTIVATED("Motivated 🎯"),
    MOOD_PARTY("Party ✨"),
}

private enum class DiscoveryLayout { GRID, LIST }

@Composable
fun SearchScreen(
    onTrackSelect: (Track) -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var searchQuery by remember { mutableStateOf("") }
    var searchResults by remember { mutableStateOf<List<SearchItem>>(emptyList()) }
    var isSearching by remember { mutableStateOf(false) }

    val filterTabs = listOf("All", "Song", "Artist", "Album", "Playlist")
    var selectedFilterTab by remember { mutableStateOf("All") }
    var discoveryCategory by remember { mutableStateOf<DiscoveryCategory?>(null) }
    BackHandler(enabled = discoveryCategory != null) { discoveryCategory = null }

    var searchJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }

    fun performSearch(query: String, tab: String, immediate: Boolean = false) {
        searchJob?.cancel()
        if (query.isBlank()) {
            searchResults = emptyList()
            isSearching = false
            return
        }
        searchJob = scope.launch {
            if (!immediate) delay(300) // 300ms debounce
            isSearching = true
            try {
                val q = URLEncoder.encode(query, "UTF-8")

                // Deezer is the first source: its public search API needs no ARL or login.
                // It must run on IO: on the main thread Android refuses the request
                // (NetworkOnMainThreadException), deezerGet swallowed that and the search
                // silently showed only the media servers.
                val deezerDef = async(Dispatchers.IO) {
                    fun songs() = DeezerApi.parseTracks(deezerGet("https://api.deezer.com/search?q=$q"))
                        .map { SearchItem.TrackItem(it) }
                    fun artists() = parseArtists(deezerGet("https://api.deezer.com/search/artist?q=$q"))
                    fun albums() = parseAlbums(deezerGet("https://api.deezer.com/search/album?q=$q"))
                    fun playlists() = parsePlaylists(deezerGet("https://api.deezer.com/search/playlist?q=$q"))
                    when (tab) {
                        "Artist" -> artists()
                        "Album" -> albums()
                        "Playlist" -> playlists()
                        "Song" -> songs()
                        else -> {
                            val a = async { artists() }
                            val t = async { songs() }
                            val al = async { albums() }
                            val p = async { playlists() }
                            a.await().take(3) + t.await() + al.await() + a.await().drop(3) + p.await()
                        }
                    }
                }

                val localDef = async {
                    com.aura.amp.data.LocalAudioManager.localTracks.value.filter {
                        it.title.contains(query, ignoreCase = true) ||
                        it.artist.contains(query, ignoreCase = true) ||
                        it.album.contains(query, ignoreCase = true)
                    }.map { SearchItem.TrackItem(it.copy(origin = "local")) }
                }

                val amcDef = async {
                    if (UserPreferences.isAmcConnected(context)) {
                        AmcManager.fetchMusic(context).filter {
                            it.title.contains(query, ignoreCase = true) ||
                            it.artist.contains(query, ignoreCase = true) ||
                            it.album.contains(query, ignoreCase = true)
                        }.map { SearchItem.TrackItem(it) }
                    } else emptyList()
                }

                val plexDef = async {
                    val token = UserPreferences.getPlexAuthToken(context)
                    if (token.isNotBlank()) {
                        com.aura.amp.repository.PlexManager.fetchPlexTracks(token).filter {
                            it.title.contains(query, ignoreCase = true) ||
                            it.artist.contains(query, ignoreCase = true) ||
                            it.album.contains(query, ignoreCase = true)
                        }.map { SearchItem.TrackItem(it.copy(origin = "plex")) }
                    } else emptyList()
                }

                val embyJellyfinDef = async {
                    val list = mutableListOf<Track>()
                    if (UserPreferences.isEmbyConnected(context)) {
                        val url = UserPreferences.getEmbyServerUrl(context)
                        val uid = UserPreferences.getEmbyUserId(context)
                        val tok = UserPreferences.getEmbyAccessToken(context)
                        list.addAll(com.aura.amp.repository.EmbyManager.fetchMusic(url, uid, tok))
                    }
                    if (UserPreferences.isJellyfinConnected(context)) {
                        val url = UserPreferences.getJellyfinServerUrl(context)
                        val uid = UserPreferences.getJellyfinUserId(context)
                        val tok = UserPreferences.getJellyfinAccessToken(context)
                        list.addAll(com.aura.amp.repository.JellyfinManager.fetchMusic(url, uid, tok))
                    }
                    list.filter {
                        it.title.contains(query, ignoreCase = true) ||
                        it.artist.contains(query, ignoreCase = true) ||
                        it.album.contains(query, ignoreCase = true)
                    }.map { SearchItem.TrackItem(it) }
                }

                fun distinct(items: List<SearchItem>) = items.distinctBy { item ->
                    when (item) {
                        is SearchItem.TrackItem -> item.track.origin + ":" + item.track.id
                        is SearchItem.AlbumItem -> "album:" + item.id
                        is SearchItem.ArtistItem -> "artist:" + item.id
                        is SearchItem.PlaylistItem -> "playlist:" + item.id
                        is SearchItem.AmcDownloadableItem -> "amc_mb_" + item.item.id
                    }
                }

                // Show Deezer as soon as it answers; the media servers load whole
                // libraries and can take much longer.
                val deezerItems = deezerDef.await()
                if (!isActive) return@launch
                searchResults = distinct(deezerItems)
                if (deezerItems.isNotEmpty()) isSearching = false

                val ownItems = amcDef.await() + localDef.await() + plexDef.await() + embyJellyfinDef.await()
                if (!isActive) return@launch
                searchResults = distinct(deezerItems + ownItems)
            } finally {
                if (searchJob == coroutineContext[kotlinx.coroutines.Job]) isSearching = false
            }
        }
    }

    // Load and play a Deezer track list (album/artist-top/playlist), piping through the queue.
    fun playFromUrl(url: String, fallbackCover: String) {
        scope.launch {
            val tracks = withContext(Dispatchers.IO) { DeezerApi.parseTracks(deezerGet(url), fallbackCover) }
            if (tracks.isNotEmpty()) {
                AudioPlayerManager.playQueue(tracks, 0, context)
                onTrackSelect(tracks[0])
            }
        }
    }

    val trackList = remember(searchResults) { searchResults.filterIsInstance<SearchItem.TrackItem>().map { it.track } }

    if (discoveryCategory != null) {
        DiscoveryCategoryScreen(
            category = discoveryCategory!!,
            onBack = { discoveryCategory = null },
            onTrackSelect = onTrackSelect,
        )
        return
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .auraBackground()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Row {
            Text(com.aura.amp.i18n.twoTone("Search Music").first, style = TextStyle(fontSize = 32.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary))
            Text(com.aura.amp.i18n.twoTone("Search Music").second, style = TextStyle(fontSize = 32.sp, fontWeight = FontWeight.Bold, color = AuraOrangeAccent))
        }

        TextField(
            value = searchQuery,
            onValueChange = { searchQuery = it; performSearch(it, selectedFilterTab) },
            placeholder = { Text(tr("Search songs, artists, albums..."), color = AuraTextSecondary) },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = tr("Search"), tint = AuraTextSecondary) },
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(24.dp))
                .border(1.dp, AuraBorderGlass, RoundedCornerShape(24.dp)),
            colors = TextFieldDefaults.colors(
                focusedContainerColor = AuraCard,
                unfocusedContainerColor = AuraCard,
                focusedTextColor = Color.White,
                unfocusedTextColor = Color.White,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent
            )
        )

        // Per-type filter chips: changing the tab re-runs the search against the matching Deezer endpoint.
        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(filterTabs) { tab ->
                val isSelected = tab == selectedFilterTab
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(24.dp))
                        .background(if (isSelected) AuraOrangeAccent else AuraPill)
                        .border(1.dp, if (isSelected) AuraOrangeAccent else AuraBorderGlass, RoundedCornerShape(24.dp))
                        .clickable { selectedFilterTab = tab; performSearch(searchQuery, tab) }
                        .padding(horizontal = 18.dp, vertical = 8.dp)
                ) {
                    Text(text = tab, style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Bold, color = (if (isSelected) AuraOnAccent else AuraTextPrimary)))
                }
            }
        }

        if (isSearching) {
            Box(modifier = Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = AuraOrangeAccent)
            }
        } else if (searchQuery.isNotBlank() && searchResults.isEmpty()) {
            Box(modifier = Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                Text(tr("No results found for '%s'", searchQuery), style = TextStyle(color = AuraTextSecondary))
            }
        } else if (searchResults.isNotEmpty()) {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(bottom = 190.dp)
            ) {
                items(searchResults) { item ->
                    when (item) {
                        is SearchItem.TrackItem -> ChartTrackRow(
                            index = 1,
                            track = item.track,
                            onClick = {
                                val i = trackList.indexOf(item.track).coerceAtLeast(0)
                                AudioPlayerManager.playQueue(trackList, i, context)
                                onTrackSelect(item.track)
                            }
                        )
                        is SearchItem.ArtistItem -> ResultRow(
                            item.picture, CircleShape, item.name,
                            if (item.fans > 0) tr("Artist • %s fans", formatArtistFans(item.fans)) else "Artist",
                        ) {
                            ArtistNavigator.open(item.name, item.picture, item.id)
                        }
                        is SearchItem.AlbumItem -> ResultRow(item.cover, RoundedCornerShape(10.dp), item.title, "Album • ${item.artist}") {
                            com.aura.amp.data.DetailNavigator.openAlbum(
                                Track(id = item.id, title = item.title, artist = item.artist, album = item.title,
                                    coverUrl = item.cover, origin = "deezer", isAlbum = true)
                            )
                        }
                        is SearchItem.PlaylistItem -> ResultRow(item.cover, RoundedCornerShape(10.dp), item.title, "Playlist • ${item.count} tracks") {
                            playFromUrl("https://api.deezer.com/playlist/${item.id}/tracks", item.cover)
                        }
                        is SearchItem.AmcDownloadableItem -> {
                            val amcItem = item.item
                            var downloadStarted by remember { mutableStateOf(false) }
                            AmcDownloadRow(
                                item = amcItem,
                                downloadStarted = downloadStarted,
                                onDownloadClick = {
                                    if (!downloadStarted && amcItem.releaseId.isNotBlank()) {
                                        downloadStarted = true
                                        scope.launch {
                                            val res = AmcManager.startDownload(context, amcItem.releaseId)
                                            if (res.isSuccess) {
                                                Toast.makeText(context, tr("Download started on the server: %s", amcItem.title), Toast.LENGTH_SHORT).show()
                                            } else {
                                                downloadStarted = false
                                                val err = res.exceptionOrNull()?.message ?: tr("Download failed")
                                                Toast.makeText(context, err, Toast.LENGTH_SHORT).show()
                                            }
                                        }
                                    }
                                }
                            )
                        }
                    }
                }
            }
        } else {
            // Play how you feel (Mood circular pills with icons)
            Text(tr("Play how you feel"), style = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary))
            val moodsList = listOf(
                DiscoveryCategory.MOOD_HAPPY to "☀️" to Color(0xFFE67E22),
                DiscoveryCategory.MOOD_CHILL to "🌊" to Color(0xFF2980B9),
                DiscoveryCategory.MOOD_FOCUS to "🎧" to Color(0xFF16A085),
                DiscoveryCategory.MOOD_ENERGETIC to "⚡" to Color(0xFFD35400),
                DiscoveryCategory.MOOD_SAD to "🌧️" to Color(0xFF5D6D7E),
                DiscoveryCategory.MOOD_ROMANTIC to "❤️" to Color(0xFFC0392B),
                DiscoveryCategory.MOOD_RELAXED to "☁️" to Color(0xFF27AE60),
                DiscoveryCategory.MOOD_SLEEP to "🌙" to Color(0xFF8E44AD),
                DiscoveryCategory.MOOD_MOTIVATED to "🎯" to Color(0xFFF39C12),
                DiscoveryCategory.MOOD_PARTY to "✨" to Color(0xFFE91E63),
            )
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                contentPadding = PaddingValues(vertical = 4.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                items(moodsList) { item ->
                    val cat = item.first.first
                    val icon = item.first.second
                    val color = item.second
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.clickable { discoveryCategory = cat },
                    ) {
                        Box(
                            modifier = Modifier
                                .size(64.dp)
                                .clip(CircleShape)
                                .background(color),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(icon, fontSize = 28.sp)
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            cat.title.substringBefore(" "),
                            style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = AuraTextPrimary),
                        )
                    }
                }
            }

            Spacer(Modifier.height(8.dp))
            Text(tr("Popular Categories"), style = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary))
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                    CategoryBox("Trending Now", Color(0xFFE91E63), modifier = Modifier.weight(1f)) {
                        discoveryCategory = DiscoveryCategory.TRENDING
                    }
                    CategoryBox("Top 50 Norway", Color(0xFF3F51B5), modifier = Modifier.weight(1f)) {
                        discoveryCategory = DiscoveryCategory.TOP_50_NORWAY
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                    CategoryBox("New Music", Color(0xFF009688), modifier = Modifier.weight(1f)) {
                        discoveryCategory = DiscoveryCategory.NEW_MUSIC
                    }
                    CategoryBox("Aura Recommended", Color(0xFFFF9800), modifier = Modifier.weight(1f)) {
                        discoveryCategory = DiscoveryCategory.AURA_RECOMMENDED
                    }
                }
            }
        }
    }
}

/** A generic artist/album/playlist result row. */
@Composable
private fun ResultRow(imageUrl: String, imageShape: androidx.compose.ui.graphics.Shape, title: String, subtitle: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(AuraCard)
            .border(1.dp, AuraBorderGlass, RoundedCornerShape(16.dp))
            .clickable { onClick() }
            .padding(10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (imageUrl.isNotBlank()) {
            AsyncImage(
                model = imageUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(46.dp).clip(imageShape)
            )
        } else {
            Box(modifier = Modifier.size(46.dp).clip(imageShape).background(AuraOrangeAccent))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary), maxLines = 1)
            Text(subtitle, style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary), maxLines = 1)
        }
    }
}

@Composable
fun CategoryBox(title: String, color: Color, modifier: Modifier = Modifier, onClick: () -> Unit = {}) {
    Card(
        modifier = modifier.height(90.dp).clickable(onClick = onClick),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = color)
    ) {
        Box(modifier = Modifier.padding(12.dp)) {
            Text(title, style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary))
        }
    }
}

@Composable
private fun DiscoveryCategoryScreen(
    category: DiscoveryCategory,
    onBack: () -> Unit,
    onTrackSelect: (Track) -> Unit,
) {
    val context = LocalContext.current
    val likedTracks by PlaylistManager.likedTracks.collectAsState()
    val seedArtists = remember(likedTracks) { likedTracks.map { it.artist }.filter { it.isNotBlank() }.distinct().take(3) }
    var selectedTop50Tab by remember(category) { mutableIntStateOf(0) }
    var layout by remember(category) { mutableStateOf(DiscoveryLayout.GRID) }
    var tracks by remember(category, selectedTop50Tab) { mutableStateOf<List<Track>>(emptyList()) }
    var loading by remember(category, selectedTop50Tab) { mutableStateOf(true) }

    LaunchedEffect(category, selectedTop50Tab, seedArtists) {
        loading = true
        tracks = withContext(Dispatchers.IO) {
            when (category) {
                DiscoveryCategory.TRENDING -> MusicRepository.fetchTrendingTracks()
                DiscoveryCategory.TOP_50_NORWAY -> MusicRepository.fetchTop50Norway(albumsAndEps = selectedTop50Tab == 1)
                DiscoveryCategory.NEW_MUSIC -> MusicRepository.fetchLatestDeezerReleases()
                DiscoveryCategory.AURA_RECOMMENDED -> MusicRepository.fetchAuraRecommendations(seedArtists)
                DiscoveryCategory.MOOD_HAPPY -> MusicRepository.fetchCategoryTracks("happy feel good")
                DiscoveryCategory.MOOD_CHILL -> MusicRepository.fetchCategoryTracks("chill acoustic lofi")
                DiscoveryCategory.MOOD_FOCUS -> MusicRepository.fetchCategoryTracks("deep focus ambient")
                DiscoveryCategory.MOOD_ENERGETIC -> MusicRepository.fetchCategoryTracks("workout running energy")
                DiscoveryCategory.MOOD_SAD -> MusicRepository.fetchCategoryTracks("sad melancholy")
                DiscoveryCategory.MOOD_ROMANTIC -> MusicRepository.fetchCategoryTracks("romantic love ballads")
                DiscoveryCategory.MOOD_RELAXED -> MusicRepository.fetchCategoryTracks("relax slow calm")
                DiscoveryCategory.MOOD_SLEEP -> MusicRepository.fetchCategoryTracks("sleep ambient bedtime")
                DiscoveryCategory.MOOD_MOTIVATED -> MusicRepository.fetchCategoryTracks("motivation victory")
                DiscoveryCategory.MOOD_PARTY -> MusicRepository.fetchCategoryTracks("party dance club")
            }.take(50)
        }
        loading = false
    }

    fun select(track: Track, index: Int) {
        if (track.isAlbum) {
            onTrackSelect(track)
        } else {
            AudioPlayerManager.playQueue(tracks, index.coerceIn(0, tracks.lastIndex), context)
            onTrackSelect(track)
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().auraBackground().padding(start = 16.dp, top = 14.dp, end = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = tr("Back to search"), tint = AuraTextPrimary)
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(category.title, style = TextStyle(fontSize = 24.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary))
                if (!loading) Text(tr("%s from Deezer", tracks.size), style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary))
            }
        }

        if (category == DiscoveryCategory.TOP_50_NORWAY) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                listOf("Singles", "Albums & EPs").forEachIndexed { index, label ->
                    val selected = selectedTop50Tab == index
                    TextButton(
                        onClick = { selectedTop50Tab = index },
                        colors = ButtonDefaults.textButtonColors(contentColor = if (selected) AuraOrangeAccent else AuraTextSecondary),
                    ) {
                        Text(label, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium)
                    }
                }
            }
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            IconButton(onClick = { layout = DiscoveryLayout.GRID }) {
                Icon(Icons.Default.GridView, contentDescription = tr("Grid view"), tint = if (layout == DiscoveryLayout.GRID) AuraOrangeAccent else AuraTextSecondary)
            }
            IconButton(onClick = { layout = DiscoveryLayout.LIST }) {
                Icon(Icons.Default.ViewList, contentDescription = tr("List view"), tint = if (layout == DiscoveryLayout.LIST) AuraOrangeAccent else AuraTextSecondary)
            }
        }

        when {
            loading -> Box(modifier = Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = AuraOrangeAccent)
            }
            tracks.isEmpty() -> Box(modifier = Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                Text(tr("Deezer could not load this list. Try again shortly."), color = AuraTextSecondary)
            }
            layout == DiscoveryLayout.GRID -> LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                contentPadding = PaddingValues(bottom = 180.dp),
            ) {
                gridItemsIndexed(tracks, key = { _, track -> track.id }) { index, track ->
                    DiscoveryGridItem(track = track, onClick = { select(track, index) })
                }
            }
            else -> LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(bottom = 180.dp),
            ) {
                itemsIndexed(tracks, key = { _, track -> track.id }) { index, track ->
                    DiscoveryListItem(track = track, onClick = { select(track, index) })
                    if (index < tracks.lastIndex) Divider(color = AuraBorderGlass, thickness = 1.dp)
                }
            }
        }
    }
}

@Composable
private fun DiscoveryGridItem(track: Track, onClick: () -> Unit) {
    Column(modifier = Modifier.fillMaxWidth().clickable(onClick = onClick), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(
            modifier = Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(14.dp)).background(AuraCard),
            contentAlignment = Alignment.Center,
        ) {
            if (track.coverUrl.isNotBlank()) {
                AsyncImage(
                    model = track.coverUrl,
                    contentDescription = tr("%s cover", track.title),
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else Text("♪", color = AuraTextSecondary, fontSize = 36.sp)
        }
        Text(track.title, maxLines = 1, style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = AuraTextPrimary))
        Text(
            if (track.isAlbum) track.artist else "${track.artist} • ${track.album}".trimEnd(' ', '•'),
            maxLines = 1,
            style = TextStyle(fontSize = 11.sp, color = AuraTextSecondary),
        )
    }
}

@Composable
private fun DiscoveryListItem(track: Track, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 9.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(modifier = Modifier.size(54.dp).clip(RoundedCornerShape(8.dp)).background(AuraCard), contentAlignment = Alignment.Center) {
            if (track.coverUrl.isNotBlank()) {
                AsyncImage(model = track.coverUrl, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            } else Text("♪", color = AuraTextSecondary)
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(track.title, maxLines = 1, style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = AuraTextPrimary))
            Text(
                if (track.isAlbum) tr("%s • Album / EP", track.artist) else "${track.artist} • ${track.album}".trimEnd(' ', '•'),
                maxLines = 1,
                style = TextStyle(fontSize = 11.sp, color = AuraTextSecondary),
            )
        }
    }
}

// ---- Deezer networking helpers (IO thread) ----

private fun deezerGet(urlStr: String): String? = try {
    val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
        requestMethod = "GET"; connectTimeout = 6000; readTimeout = 6000
        setRequestProperty("User-Agent", "AURA-AMP/2.0")
    }
    if (conn.responseCode == 200) conn.inputStream.bufferedReader().use { it.readText() } else null
} catch (e: Exception) { null }

private fun parseArtists(jsonStr: String?): List<SearchItem> {
    val out = mutableListOf<SearchItem>()
    if (jsonStr == null) return out
    try {
        val data = JSONObject(jsonStr).optJSONArray("data") ?: return out
        for (i in 0 until minOf(25, data.length())) {
            val a = data.getJSONObject(i)
            out.add(SearchItem.ArtistItem(
                id = a.optString("id"),
                name = a.optString("name"),
                picture = a.optString("picture_medium"),
                fans = a.optLong("nb_fan", 0L),
            ))
        }
    } catch (_: Exception) {}
    return out
}

private fun formatArtistFans(value: Long): String = when {
    value >= 1_000_000 -> "%.1fM".format(value / 1_000_000.0).removeSuffix(".0M")
    value >= 1_000 -> "%.1fK".format(value / 1_000.0).removeSuffix(".0K")
    else -> value.toString()
}

private fun parseAlbums(jsonStr: String?): List<SearchItem> {
    val out = mutableListOf<SearchItem>()
    if (jsonStr == null) return out
    try {
        val data = JSONObject(jsonStr).optJSONArray("data") ?: return out
        for (i in 0 until minOf(25, data.length())) {
            val a = data.getJSONObject(i)
            out.add(SearchItem.AlbumItem(a.optString("id"), a.optString("title"), a.optJSONObject("artist")?.optString("name") ?: "", a.optString("cover_medium")))
        }
    } catch (_: Exception) {}
    return out
}

private fun parsePlaylists(jsonStr: String?): List<SearchItem> {
    val out = mutableListOf<SearchItem>()
    if (jsonStr == null) return out
    try {
        val data = JSONObject(jsonStr).optJSONArray("data") ?: return out
        for (i in 0 until minOf(25, data.length())) {
            val p = data.getJSONObject(i)
            out.add(SearchItem.PlaylistItem(p.optString("id"), p.optString("title"), p.optString("picture_medium"), p.optInt("nb_tracks")))
        }
    } catch (_: Exception) {}
    return out
}

@Composable
fun AmcDownloadRow(
    item: AmcMusicSearchItem,
    downloadStarted: Boolean,
    onDownloadClick: () -> Unit,
    onPlayLocalTrack: ((String) -> Unit)? = null
) {
    Card(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)),
        colors = CardDefaults.cardColors(containerColor = AuraCard)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (item.coverUrl.isNotBlank()) {
                    AsyncImage(
                        model = item.coverUrl,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.size(48.dp).clip(RoundedCornerShape(8.dp))
                    )
                } else {
                    Box(
                        modifier = Modifier.size(48.dp).clip(RoundedCornerShape(8.dp)).background(AuraSurfaceVariant),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(if (item.isSong) "🎵" else "💿", fontSize = 20.sp)
                    }
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.title,
                        style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${item.artist}${if (item.album.isNotBlank()) " • ${item.album}" else ""}",
                        style = TextStyle(fontSize = 11.sp, color = AuraTextSecondary),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            if (item.inLibraryTrackId != null || item.inLibraryAlbumId != null) {
                val trackId = item.inLibraryTrackId
                Surface(
                    shape = RoundedCornerShape(99.dp),
                    color = Color(0x222ECC71),
                    modifier = Modifier.clickable {
                        if (trackId != null && onPlayLocalTrack != null) {
                            onPlayLocalTrack(trackId)
                        } else if (item.inLibraryAlbumId != null) {
                            com.aura.amp.data.DetailNavigator.openAlbum(
                                Track(id = "amc:${item.inLibraryAlbumId}", title = item.title, artist = item.artist, album = item.title, coverUrl = item.coverUrl, origin = "amc", isAlbum = true)
                            )
                        }
                    }
                ) {
                    Text(
                        text = tr("On the server ✓"),
                        color = AuraStatusGreen,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            } else {
                Button(
                    onClick = onDownloadClick,
                    enabled = !downloadStarted,
                    colors = ButtonDefaults.buttonColors(containerColor = AuraOrangeAccent),
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = if (downloadStarted) tr("Downloading …") else tr("⬇️ Download to AMC"),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = AuraOnAccent
                    )
                }
            }
        }
    }
}
