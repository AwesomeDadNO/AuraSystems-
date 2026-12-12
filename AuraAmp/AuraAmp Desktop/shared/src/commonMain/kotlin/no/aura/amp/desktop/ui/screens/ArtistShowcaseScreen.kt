package no.aura.amp.desktop.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import no.aura.amp.desktop.i18n.t
import no.aura.amp.desktop.model.AlbumItem
import no.aura.amp.desktop.model.ArtworkPalette
import no.aura.amp.desktop.model.DemoCatalog
import no.aura.amp.desktop.model.TrackItem
import no.aura.amp.desktop.model.formatDuration
import no.aura.amp.desktop.theme.AuraColors
import no.aura.amp.desktop.ui.components.AuraArtworkImage
import no.aura.amp.desktop.ui.components.EqualizerBars
import no.aura.amp.desktop.ui.components.auraTrackContextTrigger

/**
 * Mode A – Artist / Overview Showcase (faithful to reference image 1).
 *
 * - Left half: Full-bleed artist portrait seamlessly alpha-masked into the dark forest-green -> #0D0D0F
 *   backdrop with large overlaid typography (Artist name, FLAC 24-bit • 192 kHz spec, FØLGER ✓).
 * - Right half: Compact "NY UTGIVELSE" module, frameless "POPULÆRE LÅTER" table (active track & equalizer
 *   in #FF7A00), and horizontal "ALBUM" cover row below.
 */
@Composable
fun ArtistShowcaseScreen(
    artistName: String,
    audioSpec: String,
    isFollowing: Boolean,
    newRelease: TrackItem?,
    popularTracks: List<TrackItem>,
    albums: List<AlbumItem>,
    currentTrackId: String,
    isPlaying: Boolean,
    onToggleFollow: () -> Unit,
    onPlayTrack: (TrackItem) -> Unit,
    onToggleLike: (String) -> Unit,
    onSelectAlbum: (AlbumItem) -> Unit,
    contentFocusRequester: FocusRequester,
    topCardsFocusRequester: FocusRequester,
    dockPlayFocusRequester: FocusRequester,
    railFocusRequester: FocusRequester,
    artistImageUrl: String = "",
    artistArtwork: ArtworkPalette = DemoCatalog.artWeekndPortrait,
    modifier: Modifier = Modifier,
) {
    val firstAlbumFocus = remember { FocusRequester() }

    Row(
        modifier = modifier
            .fillMaxSize()
            .padding(end = 28.dp),
    ) {
        // ---- Left half: Frameless Hero Typography floating directly over the full-bleed backdrop portrait ----
        Box(
            modifier = Modifier
                .weight(0.47f)
                .fillMaxHeight(),
        ) {
            Column(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(start = 26.dp, top = 46.dp, end = 24.dp),
            ) {
                Text(
                    text = audioSpec.uppercase(),
                    color = AuraColors.TextPrimary.copy(alpha = 0.78f),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 1.2.sp,
                )

                Spacer(Modifier.height(22.dp))

                // Split multi-word artist name for dramatic editorial stacking ("The\nWeeknd")
                val stackedName = remember(artistName) {
                    val parts = artistName.trim().split(" ", limit = 2)
                    if (parts.size == 2) "${parts[0]}\n${parts[1]}" else artistName
                }
                Text(
                    text = stackedName,
                    color = AuraColors.TextPrimary,
                    fontSize = 62.sp,
                    fontWeight = FontWeight.ExtraBold,
                    lineHeight = 60.sp,
                    letterSpacing = (-1.8).sp,
                )

                Spacer(Modifier.height(24.dp))

                FollowBadge(
                    isFollowing = isFollowing,
                    onClick = onToggleFollow,
                )
            }
        }

        // ---- Right half: New Release + Frameless Popular Songs + Albums ----
        Column(
            modifier = Modifier
                .weight(0.53f)
                .fillMaxHeight()
                .padding(start = 18.dp, top = 28.dp),
        ) {
            // 1. NEW RELEASE
            if (newRelease != null) {
                Text(
                    text = t("NEW RELEASE"),
                    color = AuraColors.TextSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 1.1.sp,
                )
                Spacer(Modifier.height(12.dp))
                NewReleaseModule(
                    track = newRelease,
                    isPlaying = newRelease.id == currentTrackId && isPlaying,
                    onClick = { onPlayTrack(newRelease) },
                    modifier = Modifier.focusProperties {
                        up = topCardsFocusRequester
                        down = contentFocusRequester
                        left = railFocusRequester
                    },
                )
                Spacer(Modifier.height(28.dp))
            }

            // 2. POPULAR SONGS (frameless table — no outer card box)
            Text(
                text = t("POPULAR SONGS"),
                color = AuraColors.TextSecondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 1.1.sp,
            )
            Spacer(Modifier.height(10.dp))

            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                popularTracks.forEachIndexed { index, track ->
                    val isCurrent = track.id == currentTrackId
                    PopularTrackRow(
                        track = track,
                        isCurrent = isCurrent,
                        isPlaying = isCurrent && isPlaying,
                        onPlay = { onPlayTrack(track) },
                        onToggleLike = { onToggleLike(track.id) },
                        modifier = Modifier
                            .then(if (index == 0) Modifier.focusRequester(contentFocusRequester) else Modifier)
                            .focusProperties {
                                if (index == 0) up = topCardsFocusRequester
                                if (index == popularTracks.lastIndex) down = firstAlbumFocus
                                left = railFocusRequester
                            },
                    )
                }
            }

            Spacer(Modifier.height(24.dp))

            // 3. ALBUMS (horizontal cover strip)
            Text(
                text = t("Albums").uppercase(),
                color = AuraColors.TextSecondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 1.1.sp,
            )
            Spacer(Modifier.height(12.dp))

            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                contentPadding = PaddingValues(end = 12.dp),
            ) {
                itemsIndexed(albums, key = { _, alb -> alb.id }) { index, album ->
                    AlbumCoverTile(
                        album = album,
                        onClick = { onSelectAlbum(album) },
                        modifier = Modifier
                            .then(if (index == 0) Modifier.focusRequester(firstAlbumFocus) else Modifier)
                            .focusProperties {
                                down = dockPlayFocusRequester
                                if (index == 0) left = railFocusRequester
                            },
                    )
                }
            }
        }
    }
}

@Composable
private fun FollowBadge(
    isFollowing: Boolean,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()

    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(if (hovered) Color(0x18FFFFFF) else Color.Transparent)
            .hoverable(interactionSource)
            .clickable(interactionSource = interactionSource, indication = null, onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = if (isFollowing) t("Following").uppercase() else t("Follow").uppercase(),
            color = if (isFollowing) AuraColors.TextPrimary.copy(alpha = 0.85f) else AuraColors.Accent,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 1.1.sp,
        )
        if (isFollowing) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = null,
                tint = AuraColors.Accent,
                modifier = Modifier.size(15.dp),
            )
        }
    }
}

@Composable
private fun NewReleaseModule(
    track: TrackItem,
    isPlaying: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val isHovered by interactionSource.collectIsHoveredAsState()
    val shape = RoundedCornerShape(8.dp)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (isFocused) AuraColors.AccentTint else if (isHovered) AuraColors.RowHighlight else Color.Transparent)
            .then(if (isFocused) Modifier.border(1.5.dp, AuraColors.Accent, shape) else Modifier)
            .hoverable(interactionSource)
            .focusable(interactionSource = interactionSource)
            .onKeyEvent { event ->
                if (event.type == KeyEventType.KeyDown &&
                    (event.key == Key.Enter || event.key == Key.DirectionCenter)
                ) {
                    onClick()
                    true
                } else {
                    false
                }
            }
            .clickable(interactionSource = interactionSource, indication = null, onClick = onClick)
            .padding(vertical = 4.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AuraArtworkImage(
            imageUrl = track.coverUrl,
            palette = track.artwork,
            contentDescription = track.title,
            modifier = Modifier
                .size(76.dp)
                .clip(RoundedCornerShape(8.dp)),
        )
        Spacer(Modifier.width(16.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = track.title,
                    color = if (isPlaying) AuraColors.Accent else AuraColors.TextPrimary,
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (isPlaying) {
                    EqualizerBars(isPlaying = true, color = AuraColors.Accent, height = 14.dp)
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = "${track.artist}  •  ${track.qualityLabel}",
                color = AuraColors.TextSecondary,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun PopularTrackRow(
    track: TrackItem,
    isCurrent: Boolean,
    isPlaying: Boolean,
    onPlay: () -> Unit,
    onToggleLike: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val isHovered by interactionSource.collectIsHoveredAsState()
    var contextMenuOpen by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(6.dp)

    val rowBg = when {
        isFocused -> AuraColors.AccentTint
        isCurrent -> AuraColors.RowHighlight
        isHovered -> Color(0x0AFFFFFF)
        else -> Color.Transparent
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(44.dp)
            .clip(shape)
            .background(rowBg)
            .then(if (isFocused) Modifier.border(1.5.dp, AuraColors.Accent, shape) else Modifier)
            .auraTrackContextTrigger { contextMenuOpen = true }
            .hoverable(interactionSource)
            .focusable(interactionSource = interactionSource)
            .onKeyEvent { event ->
                if (event.type == KeyEventType.KeyDown &&
                    (event.key == Key.Enter || event.key == Key.DirectionCenter)
                ) {
                    onPlay()
                    true
                } else {
                    false
                }
            }
            .clickable(interactionSource = interactionSource, indication = null, onClick = onPlay)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Track title + animated #FF7A00 equalizer if currently playing
        Row(
            modifier = Modifier.weight(0.48f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = track.title,
                color = if (isCurrent) AuraColors.Accent else AuraColors.TextPrimary,
                fontSize = 14.5.sp,
                fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (isCurrent) {
                EqualizerBars(isPlaying = isPlaying, color = AuraColors.Accent, height = 13.dp)
            }
        }

        // Playcount / bitrate metadata
        Text(
            text = track.playCountLabel.ifBlank { track.qualityLabel },
            color = AuraColors.TextSecondary,
            fontSize = 13.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(0.32f),
        )

        // Duration
        Text(
            text = formatDuration(track.durationSec),
            color = AuraColors.TextSecondary,
            fontSize = 13.sp,
            modifier = Modifier.width(50.dp),
        )

        // Like heart in #FF7A00
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(RoundedCornerShape(6.dp))
                .clickable(onClick = onToggleLike),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (track.isLiked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                contentDescription = no.aura.amp.desktop.i18n.t("Favorite"),
                tint = if (track.isLiked) AuraColors.Accent else AuraColors.TextSecondary.copy(alpha = 0.55f),
                modifier = Modifier.size(16.dp),
            )
        }
        Spacer(Modifier.width(2.dp))
        no.aura.amp.desktop.ui.components.TrackContextMenuButton(
            track = track,
            expandedExternal = contextMenuOpen,
            onDismissExternal = { contextMenuOpen = false },
        )
    }
}

@Composable
private fun AlbumCoverTile(
    album: AlbumItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val isHovered by interactionSource.collectIsHoveredAsState()
    val shape = RoundedCornerShape(10.dp)

    Column(
        modifier = modifier
            .width(126.dp)
            .clip(shape)
            .background(if (isFocused) AuraColors.AccentTint else if (isHovered) AuraColors.RowHighlight else Color.Transparent)
            .then(if (isFocused) Modifier.border(1.5.dp, AuraColors.Accent, shape) else Modifier)
            .hoverable(interactionSource)
            .focusable(interactionSource = interactionSource)
            .onKeyEvent { event ->
                if (event.type == KeyEventType.KeyDown &&
                    (event.key == Key.Enter || event.key == Key.DirectionCenter)
                ) {
                    onClick()
                    true
                } else {
                    false
                }
            }
            .clickable(interactionSource = interactionSource, indication = null, onClick = onClick)
            .padding(4.dp),
    ) {
        AuraArtworkImage(
            imageUrl = album.coverUrl,
            palette = album.artwork,
            contentDescription = album.title,
            modifier = Modifier
                .size(118.dp)
                .clip(RoundedCornerShape(8.dp)),
        )
        Spacer(Modifier.height(7.dp))
        Text(
            text = album.title,
            color = AuraColors.TextPrimary,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = "${album.year} • ${album.format}",
            color = AuraColors.TextSecondary,
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
