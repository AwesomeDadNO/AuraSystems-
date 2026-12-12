package no.aura.amp.desktop.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.QueueMusic
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import no.aura.amp.desktop.core.SpotifyAuthStatus
import no.aura.amp.desktop.core.SpotifyPlaylistSummary
import no.aura.amp.desktop.core.UserPlaylist
import no.aura.amp.desktop.i18n.t
import no.aura.amp.desktop.model.TrackItem
import no.aura.amp.desktop.theme.AuraColors
import no.aura.amp.desktop.ui.components.auraTvFocusable

/**
 * Custom Playlists & Library menu view (`RailSection.PLAYLISTS`):
 *  - Left sidebar (frameless translucent #322D2A cards): Liked Songs, AuraMusic Library, + user's own playlists + Create form
 *  - Right canvas: Selected playlist header, "Spill av alle", "+ Legg til aktiv låt", and full-width TrackRowItem table
 */
@Composable
fun PlaylistsScreen(
    selectedPlaylistId: String,
    userPlaylists: List<UserPlaylist>,
    likedTracks: List<TrackItem>,
    libraryTracks: List<TrackItem>,
    currentTrack: TrackItem,
    currentTrackId: String,
    isPlaying: Boolean,
    progress: Float,
    onSelectPlaylist: (String) -> Unit,
    onCreatePlaylist: (name: String, description: String) -> Unit,
    onDeletePlaylist: (String) -> Unit,
    onAddCurrentTrackToPlaylist: (String) -> Unit,
    onRemoveTrackFromPlaylist: (playlistId: String, trackId: String) -> Unit,
    onPlayTrack: (TrackItem, List<TrackItem>) -> Unit,
    onToggleLike: (String) -> Unit,
    onClickArtist: (String) -> Unit,
    onTextInputFocusChanged: (Boolean) -> Unit,
    spotifyStatus: SpotifyAuthStatus = SpotifyAuthStatus(),
    spotifyPlaylists: List<SpotifyPlaylistSummary> = emptyList(),
    spotifyFeedback: String? = null,
    isBusySpotify: Boolean = false,
    onConnectSpotify: () -> Unit = {},
    onDisconnectSpotify: () -> Unit = {},
    onImportSpotifyPlaylist: (idOrUrl: String, fallbackName: String) -> Unit = { _, _ -> },
    onImportSpotifyLiked: () -> Unit = {},
    onOpenLocalFiles: () -> Unit = {},
    onOpenLocalFolder: () -> Unit = {},
    contentFocusRequester: FocusRequester,
    topCardsFocusRequester: FocusRequester,
    dockPlayFocusRequester: FocusRequester,
    railFocusRequester: FocusRequester,
    modifier: Modifier = Modifier,
) {
    var showCreateForm by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }
    var newDesc by remember { mutableStateOf("") }
    var spotifyLinkInput by remember { mutableStateOf("") }
    val firstTrackFocusRequester = remember { FocusRequester() }

    val selectedCustom = userPlaylists.firstOrNull { it.id == selectedPlaylistId }
    val activeTitle = when (selectedPlaylistId) {
        PLAYLIST_LIKED -> t("Liked Songs")
        PLAYLIST_LIBRARY -> "AuraMusic Library"
        else -> selectedCustom?.name ?: "AuraMusic Library"
    }
    val activeEyebrow = when (selectedPlaylistId) {
        PLAYLIST_LIKED -> "${t("Favorites").uppercase()} • AURASYNC"
        PLAYLIST_LIBRARY -> "AURACORE • MEDIA SERVERS • LOCAL"
        else -> t("Custom Playlist").uppercase()
    }
    val activeDesc = when (selectedPlaylistId) {
        PLAYLIST_LIKED -> t("All songs you have marked as favorites in AuraAmp.")
        PLAYLIST_LIBRARY -> t("Your unified lossless library from AuraCore, Plex/Jellyfin/Emby, and local files.")
        else -> selectedCustom?.description?.ifBlank { t("Custom playlist in AuraAmp.") } ?: ""
    }
    val activeTracks = when (selectedPlaylistId) {
        PLAYLIST_LIKED -> likedTracks
        PLAYLIST_LIBRARY -> libraryTracks
        else -> selectedCustom?.tracks ?: libraryTracks
    }

    Row(
        modifier = modifier
            .fillMaxSize()
            .padding(start = 22.dp, end = 34.dp, top = 18.dp),
        horizontalArrangement = Arrangement.spacedBy(28.dp),
    ) {
        // ---- Left column: Playlist Menu ----
        Column(
            modifier = Modifier
                .width(268.dp)
                .fillMaxHeight(),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = t("Playlists").uppercase(),
                    color = AuraColors.TextSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 1.1.sp,
                )
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(99.dp))
                        .background(AuraColors.Accent)
                        .clickable { showCreateForm = !showCreateForm }
                        .padding(horizontal = 11.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, tint = Color.White, modifier = Modifier.size(14.dp))
                    Text(t("New Playlist"), color = Color.White, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                }
            }

            if (showCreateForm) {
                Spacer(Modifier.height(10.dp))
                val formShape = RoundedCornerShape(10.dp)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(formShape)
                        .background(AuraColors.CardSurface.copy(alpha = 0.72f))
                        .border(1.dp, AuraColors.AccentBorder, formShape)
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PlaylistField(
                        value = newName,
                        onValueChange = { newName = it },
                        placeholder = t("Playlist name…"),
                        onFocusChanged = onTextInputFocusChanged,
                    )
                    PlaylistField(
                        value = newDesc,
                        onValueChange = { newDesc = it },
                        placeholder = t("Description (optional)"),
                        onFocusChanged = onTextInputFocusChanged,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = t("Cancel"),
                            color = AuraColors.TextSecondary,
                            fontSize = 12.sp,
                            modifier = Modifier
                                .clickable { showCreateForm = false; newName = ""; newDesc = "" }
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(99.dp))
                                .background(AuraColors.Accent)
                                .clickable {
                                    if (newName.isNotBlank()) {
                                        onCreatePlaylist(newName, newDesc)
                                        newName = ""
                                        newDesc = ""
                                        showCreateForm = false
                                    }
                                }
                                .padding(horizontal = 14.dp, vertical = 6.dp),
                        ) {
                            Text(t("Create"), color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                contentPadding = PaddingValues(bottom = 18.dp),
            ) {
                item(key = PLAYLIST_LIKED) {
                    PlaylistSidebarItem(
                        title = t("Liked Songs"),
                        subtitle = "${likedTracks.size} ${t("tracks")}",
                        icon = Icons.Rounded.Favorite,
                        selected = selectedPlaylistId == PLAYLIST_LIKED,
                        onClick = { onSelectPlaylist(PLAYLIST_LIKED) },
                        modifier = Modifier
                            .focusRequester(contentFocusRequester)
                            .focusProperties {
                                up = topCardsFocusRequester
                                left = railFocusRequester
                                if (activeTracks.isNotEmpty()) right = firstTrackFocusRequester
                            },
                    )
                }
                item(key = PLAYLIST_LIBRARY) {
                    PlaylistSidebarItem(
                        title = "AuraMusic Library",
                        subtitle = "${libraryTracks.size} ${t("tracks")}",
                        icon = Icons.Rounded.LibraryMusic,
                        selected = selectedPlaylistId == PLAYLIST_LIBRARY,
                        onClick = { onSelectPlaylist(PLAYLIST_LIBRARY) },
                        modifier = Modifier.focusProperties {
                            left = railFocusRequester
                            if (activeTracks.isNotEmpty()) right = firstTrackFocusRequester
                        },
                    )
                }

                item(key = "divider_custom") {
                    Text(
                        text = "${t("YOUR PLAYLISTS")} (${userPlaylists.size})",
                        color = AuraColors.TextSecondary,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 1.0.sp,
                        modifier = Modifier.padding(top = 12.dp, bottom = 4.dp, start = 4.dp),
                    )
                }

                items(userPlaylists, key = { it.id }) { pl ->
                    PlaylistSidebarItem(
                        title = pl.name,
                        subtitle = "${pl.tracks.size} ${t("tracks")}",
                        icon = Icons.AutoMirrored.Outlined.QueueMusic,
                        selected = selectedPlaylistId == pl.id,
                        onClick = { onSelectPlaylist(pl.id) },
                        onDelete = { onDeletePlaylist(pl.id) },
                        modifier = Modifier.focusProperties {
                            left = railFocusRequester
                            if (activeTracks.isNotEmpty()) right = firstTrackFocusRequester
                        },
                    )
                }

                // ---- Spotify Playlist Import Card ----
                item(key = "spotify_import_section") {
                    Spacer(Modifier.height(14.dp))
                    val spShape = RoundedCornerShape(12.dp)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(spShape)
                            .background(AuraColors.CardSurface.copy(alpha = 0.56f))
                            .border(1.dp, Color(0x441DB954), spShape)
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "SPOTIFY IMPORT",
                                color = Color(0xFF1ED760),
                                fontSize = 10.sp,
                                fontWeight = FontWeight.ExtraBold,
                                letterSpacing = 1.1.sp,
                            )
                            if (spotifyStatus.connected) {
                                Text(
                                    text = t("Disconnect"),
                                    color = AuraColors.TextMuted,
                                    fontSize = 10.5.sp,
                                    modifier = Modifier.clickable(onClick = onDisconnectSpotify),
                                )
                            }
                        }

                        Text(
                            text = t(spotifyStatus.statusMessage),
                            color = AuraColors.TextSecondary,
                            fontSize = 11.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )

                        if (!spotifyStatus.connected) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(18.dp))
                                    .background(Color(0xFF1DB954))
                                    .clickable(enabled = !isBusySpotify, onClick = onConnectSpotify)
                                    .padding(vertical = 8.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = if (isBusySpotify) "${t("Loading")}…" else t("Connect Spotify (OAuth)"),
                                    color = Color(0xFF0A140D),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        } else {
                            // Import Liked Songs + Paste Link
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(Color(0x221DB954))
                                    .clickable(enabled = !isBusySpotify, onClick = onImportSpotifyLiked)
                                    .padding(horizontal = 10.dp, vertical = 7.dp),
                            ) {
                                Text(
                                    text = t("Import Liked Songs from Spotify"),
                                    color = Color(0xFF5EE88E),
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(32.dp)
                                        .clip(RoundedCornerShape(7.dp))
                                        .background(AuraColors.CardSurfaceSubtle)
                                        .border(1.dp, AuraColors.Hairline, RoundedCornerShape(7.dp))
                                        .padding(horizontal = 8.dp),
                                    contentAlignment = Alignment.CenterStart,
                                ) {
                                    if (spotifyLinkInput.isEmpty()) {
                                        Text(t("Spotify link or ID…"), color = AuraColors.TextMuted, fontSize = 11.sp)
                                    }
                                    BasicTextField(
                                        value = spotifyLinkInput,
                                        onValueChange = { spotifyLinkInput = it },
                                        singleLine = true,
                                        textStyle = TextStyle(color = AuraColors.TextPrimary, fontSize = 11.5.sp),
                                        cursorBrush = SolidColor(AuraColors.Accent),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .onFocusChanged { onTextInputFocusChanged(it.isFocused) },
                                    )
                                }
                                Box(
                                    modifier = Modifier
                                        .height(32.dp)
                                        .clip(RoundedCornerShape(7.dp))
                                        .background(AuraColors.Accent)
                                        .clickable(enabled = !isBusySpotify && spotifyLinkInput.isNotBlank()) {
                                            onImportSpotifyPlaylist(spotifyLinkInput.trim(), "Spotify Import")
                                            spotifyLinkInput = ""
                                        }
                                        .padding(horizontal = 10.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(t("Import"), color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                }
                            }

                            if (spotifyPlaylists.isNotEmpty()) {
                                Text(
                                    text = "${t("SPOTIFY PLAYLISTS")} (${spotifyPlaylists.size})",
                                    color = AuraColors.TextMuted,
                                    fontSize = 9.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 0.8.sp,
                                )
                                spotifyPlaylists.take(8).forEach { sp ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(7.dp))
                                            .background(Color.White.copy(alpha = 0.05f))
                                            .clickable(enabled = !isBusySpotify && sp.importable) {
                                                onImportSpotifyPlaylist(sp.id, sp.name)
                                            }
                                            .padding(horizontal = 8.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = sp.name,
                                                color = if (sp.importable) AuraColors.TextPrimary else AuraColors.TextMuted,
                                                fontSize = 11.5.sp,
                                                fontWeight = FontWeight.Medium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                text = if (sp.importable) "${sp.trackCount} ${t("tracks")}" else sp.note,
                                                color = AuraColors.TextMuted,
                                                fontSize = 10.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        if (sp.importable) {
                                            Text(
                                                text = t("Import"),
                                                color = AuraColors.Accent,
                                                fontSize = 10.5.sp,
                                                fontWeight = FontWeight.Bold,
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        if (!spotifyFeedback.isNullOrBlank()) {
                            Text(
                                text = spotifyFeedback,
                                color = AuraColors.AccentSoft,
                                fontSize = 11.sp,
                            )
                        }
                    }
                }
            }
        }

        // ---- Right column: Selected Playlist Detail & Track Table ----
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight(),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = activeEyebrow,
                        color = AuraColors.TextSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 1.0.sp,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = activeTitle,
                        color = AuraColors.TextPrimary,
                        fontSize = 42.sp,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = (-1.1).sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (activeDesc.isNotBlank()) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = activeDesc,
                            color = AuraColors.TextSecondary,
                            fontSize = 13.5.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                Spacer(Modifier.width(16.dp))

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (selectedPlaylistId == PLAYLIST_LIBRARY) {
                        var showAddMenu by remember { mutableStateOf(false) }
                        Box {
                            Box(
                                modifier = Modifier
                                    .height(36.dp)
                                    .clip(RoundedCornerShape(99.dp))
                                    .background(AuraColors.CardSurface.copy(alpha = 0.85f))
                                    .border(1.dp, AuraColors.Hairline, RoundedCornerShape(99.dp))
                                    .clickable { showAddMenu = true }
                                    .padding(horizontal = 14.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "+ " + t("Add Music"),
                                    color = AuraColors.TextPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                            androidx.compose.material3.DropdownMenu(
                                expanded = showAddMenu,
                                onDismissRequest = { showAddMenu = false },
                            ) {
                                androidx.compose.material3.DropdownMenuItem(
                                    text = { Text(t("Add Files")) },
                                    onClick = {
                                        showAddMenu = false
                                        onOpenLocalFiles()
                                    },
                                )
                                androidx.compose.material3.DropdownMenuItem(
                                    text = { Text(t("Add Folder")) },
                                    onClick = {
                                        showAddMenu = false
                                        onOpenLocalFolder()
                                    },
                                )
                            }
                        }
                    }
                    if (selectedCustom != null) {
                        Box(
                            modifier = Modifier
                                .height(36.dp)
                                .clip(RoundedCornerShape(99.dp))
                                .background(AuraColors.CardSurface.copy(alpha = 0.65f))
                                .border(1.dp, AuraColors.Hairline, RoundedCornerShape(99.dp))
                                .clickable { onAddCurrentTrackToPlaylist(selectedCustom.id) }
                                .padding(horizontal = 14.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "+ ${t("Add")} «${currentTrack.title.take(18)}»",
                                color = AuraColors.TextPrimary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                    Box(
                        modifier = Modifier
                            .height(36.dp)
                            .clip(RoundedCornerShape(99.dp))
                            .background(AuraColors.Accent)
                            .clickable {
                                activeTracks.firstOrNull()?.let { onPlayTrack(it, activeTracks) }
                            }
                            .padding(horizontal = 20.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = t("Play All"),
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }

            Spacer(Modifier.height(22.dp))

            if (activeTracks.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.CenterStart) {
                    Text(
                        text = t("No tracks in this playlist yet."),
                        color = AuraColors.TextSecondary,
                        fontSize = 14.5.sp,
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 18.dp),
                ) {
                    itemsIndexed(activeTracks, key = { _, t -> "${selectedPlaylistId}_${t.id}" }) { index, track ->
                        val isCurrent = track.id == currentTrackId
                        TrackRowItem(
                            indexNumber = index + 1,
                            track = track,
                            isCurrent = isCurrent,
                            isPlaying = isCurrent && isPlaying,
                            progress = if (isCurrent) progress else 0f,
                            onPlay = { onPlayTrack(track, activeTracks) },
                            onToggleLike = { onToggleLike(track.id) },
                            onClickArtist = { onClickArtist(track.artist) },
                            onRemove = selectedCustom?.let { pl -> { onRemoveTrackFromPlaylist(pl.id, track.id) } },
                            modifier = Modifier
                                .then(if (index == 0) Modifier.focusRequester(firstTrackFocusRequester) else Modifier)
                                .focusProperties {
                                    if (index == 0) up = topCardsFocusRequester
                                    if (index == activeTracks.lastIndex) down = dockPlayFocusRequester
                                    left = contentFocusRequester
                                },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PlaylistSidebarItem(
    title: String,
    subtitle: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
    onDelete: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val shape = RoundedCornerShape(9.dp)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .auraTvFocusable(isTvMode = true, shape = shape, focusScale = 1.03f, onClick = onClick)
            .background(
                when {
                    selected -> AuraColors.CardSurface.copy(alpha = 0.72f)
                    hovered -> AuraColors.CardSurface.copy(alpha = 0.48f)
                    else -> AuraColors.CardSurface.copy(alpha = 0.28f)
                },
                shape,
            )
            .border(1.dp, if (selected) AuraColors.AccentBorder else AuraColors.Hairline, shape)
            .hoverable(interaction)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (selected) AuraColors.Accent else AuraColors.TextSecondary,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = if (selected) AuraColors.Accent else AuraColors.TextPrimary,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                color = AuraColors.TextSecondary,
                fontSize = 11.sp,
            )
        }
        if (onDelete != null && hovered) {
            Box(
                modifier = Modifier
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(Color(0x1EFFFFFF))
                    .clickable(onClick = onDelete),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.Close, contentDescription = "Slett spilleliste", tint = AuraColors.TextSecondary, modifier = Modifier.size(13.dp))
            }
        }
    }
}

@Composable
private fun PlaylistField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    onFocusChanged: (Boolean) -> Unit,
) {
    val shape = RoundedCornerShape(7.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(34.dp)
            .clip(shape)
            .background(AuraColors.CardSurfaceSubtle)
            .border(1.dp, AuraColors.Hairline, shape)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (value.isEmpty()) {
            Text(placeholder, color = AuraColors.TextSecondary.copy(alpha = 0.65f), fontSize = 12.5.sp)
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = TextStyle(color = AuraColors.TextPrimary, fontSize = 12.5.sp),
            cursorBrush = SolidColor(AuraColors.Accent),
            modifier = Modifier
                .fillMaxWidth()
                .onFocusChanged { onFocusChanged(it.isFocused) },
        )
    }
}

const val PLAYLIST_LIKED = "sys_liked"
const val PLAYLIST_LIBRARY = "sys_library"
