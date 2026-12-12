package no.aura.amp.desktop.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Explore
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import no.aura.amp.desktop.core.BrowseGenre
import no.aura.amp.desktop.core.BrowseMood
import no.aura.amp.desktop.core.defaultBrowseGenres
import no.aura.amp.desktop.core.defaultBrowseMoods
import no.aura.amp.desktop.i18n.t
import no.aura.amp.desktop.model.AlbumItem
import no.aura.amp.desktop.model.TrackItem
import no.aura.amp.desktop.model.formatDuration
import no.aura.amp.desktop.theme.AuraColors
import no.aura.amp.desktop.ui.components.AuraArtworkImage
import no.aura.amp.desktop.ui.components.EqualizerBars
import no.aura.amp.desktop.ui.components.auraTrackContextTrigger
import no.aura.amp.desktop.ui.components.auraTvFocusable

/**
 * Spotify-style Browse / Utforsk screen:
 *  - Sjangere & Stemninger editorial cards (clicking loads live Deezer genre charts)
 *  - Nye utgivelser & Nyheter shelf
 *  - Populært & Trender nå track list
 *  - Topplister Norge (iTunes / Deezer)
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BrowseScreen(
    selectedGenre: BrowseGenre?,
    genreTracks: List<TrackItem>,
    isLoadingGenre: Boolean,
    newReleases: List<AlbumItem>,
    trendingTracks: List<TrackItem>,
    chartsAlbums: List<AlbumItem>,
    currentTrackId: String,
    isPlaying: Boolean,
    onSelectGenre: (BrowseGenre?) -> Unit,
    onPlayTrack: (TrackItem, List<TrackItem>) -> Unit,
    onToggleLike: (String) -> Unit,
    onOpenAlbum: (AlbumItem) -> Unit,
    onOpenArtist: (String) -> Unit,
    isTvMode: Boolean = false,
    contentFocusRequester: FocusRequester? = null,
    railFocusRequester: FocusRequester? = null,
    topCardsFocusRequester: FocusRequester? = null,
    modifier: Modifier = Modifier,
) {
    val genres = defaultBrowseGenres()

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = 28.dp, end = 34.dp, top = 12.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        // Header
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Rounded.Explore, contentDescription = null, tint = AuraColors.Accent, modifier = Modifier.size(16.dp))
                Text(
                    text = t("BROWSE · GENRES · NEW RELEASES · TOP CHARTS"),
                    color = AuraColors.Accent,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.4.sp,
                )
            }
            Text(
                text = t("Browse Music"),
                color = AuraColors.TextPrimary,
                fontSize = 38.sp,
                fontWeight = FontWeight.Black,
                letterSpacing = (-1.1).sp,
            )
        }

        // Section 1: Play how you feel (Circular Mood Artwork with Icons)
        val moods = defaultBrowseMoods()
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                text = t("PLAY HOW YOU FEEL"),
                color = AuraColors.Accent,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.3.sp,
            )
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                moods.forEach { mood ->
                    val isSelected = selectedGenre?.id == mood.id
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .clip(androidx.compose.foundation.shape.CircleShape)
                            .clickable {
                                onSelectGenre(
                                    if (isSelected) null
                                    else BrowseGenre(mood.id, mood.name, mood.searchTag, mood.accentHex, mood.secondaryHex)
                                )
                            }
                            .padding(4.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(76.dp)
                                .clip(androidx.compose.foundation.shape.CircleShape)
                                .background(
                                    Brush.radialGradient(
                                        listOf(Color(mood.accentHex), Color(mood.secondaryHex))
                                    )
                                )
                                .border(
                                    width = if (isSelected) 2.5.dp else 1.dp,
                                    color = if (isSelected) AuraColors.Accent else Color.White.copy(alpha = 0.2f),
                                    shape = androidx.compose.foundation.shape.CircleShape,
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = mood.iconEmoji,
                                fontSize = 32.sp,
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = t(mood.name),
                            color = if (isSelected) AuraColors.Accent else AuraColors.TextPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }

        // Section 2: Genres & Moods tiles (Spotify-style colorful editorial cards)
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = t("GENRES & MOODS"),
                    color = AuraColors.TextSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.3.sp,
                )
                if (selectedGenre != null) {
                    Text(
                        text = t("Show all genres"),
                        color = AuraColors.Accent,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.clickable { onSelectGenre(null) },
                    )
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                genres.forEachIndexed { idx, genre ->
                    val isSelected = selectedGenre?.id == genre.id
                    Box(
                        modifier = Modifier
                            .width(184.dp)
                            .height(86.dp)
                            .auraTvFocusable(
                                isTvMode = isTvMode,
                                shape = RoundedCornerShape(14.dp),
                                focusRequester = if (idx == 0) contentFocusRequester else null,
                                onClick = { onSelectGenre(if (isSelected) null else genre) },
                            )
                            .background(
                                Brush.linearGradient(
                                    listOf(
                                        Color(genre.accentHex).copy(alpha = 0.88f),
                                        Color(genre.secondaryHex).copy(alpha = 0.94f),
                                    )
                                ),
                                RoundedCornerShape(14.dp),
                            )
                            .border(
                                width = if (isSelected) 2.dp else 1.dp,
                                color = if (isSelected) AuraColors.Accent else Color.White.copy(alpha = 0.14f),
                                shape = RoundedCornerShape(14.dp),
                            )
                            .focusProperties {
                                if (idx == 0 && topCardsFocusRequester != null) up = topCardsFocusRequester
                                if (idx == 0 && railFocusRequester != null) left = railFocusRequester
                            }
                            .padding(14.dp),
                    ) {
                        Column(
                            modifier = Modifier.align(Alignment.BottomStart),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = t(genre.name),
                                color = Color.White,
                                fontSize = 17.sp,
                                fontWeight = FontWeight.ExtraBold,
                            )
                            Text(
                                text = t(genre.subtitle),
                                color = Color.White.copy(alpha = 0.78f),
                                fontSize = 11.sp,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }

        // Dynamic selected Genre track list
        if (selectedGenre != null) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "${t("POPULAR IN")} ${t(selectedGenre.name).uppercase()}",
                    color = AuraColors.Accent,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.3.sp,
                )
                if (isLoadingGenre) {
                    Text("${t("Loading")}…", color = AuraColors.TextSecondary, fontSize = 13.sp)
                } else {
                    genreTracks.take(10).forEachIndexed { idx, track ->
                        BrowseTrackRow(
                            rank = idx + 1,
                            track = track,
                            isCurrent = track.id == currentTrackId,
                            isPlaying = isPlaying,
                            onPlay = { onPlayTrack(track, genreTracks) },
                            onOpenArtist = { onOpenArtist(track.artist) },
                            onToggleLike = { onToggleLike(track.id) },
                        )
                    }
                }
            }
        }

        // Section 2: Albums of the week (New Releases shelf)
        val releasePool = newReleases.ifEmpty { chartsAlbums }
        if (releasePool.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = t("ALBUMS OF THE WEEK"),
                    color = AuraColors.TextSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.3.sp,
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    releasePool.take(12).forEach { album ->
                        Column(
                            modifier = Modifier
                                .width(142.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { onOpenAlbum(album) },
                        ) {
                            AuraArtworkImage(
                                imageUrl = album.coverUrl,
                                palette = album.artwork,
                                contentDescription = album.title,
                                modifier = Modifier.size(142.dp).clip(RoundedCornerShape(10.dp)),
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = album.title,
                                color = AuraColors.TextPrimary,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "${album.artist} • ${album.year}",
                                color = AuraColors.TextSecondary,
                                fontSize = 11.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }

        // Section 3: This week's freshest (1:1 Artwork Cards Horizontal Shelf)
        if (trendingTracks.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = t("THIS WEEK'S FRESHEST"),
                    color = AuraColors.TextSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.3.sp,
                )
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    trendingTracks.take(12).forEach { track ->
                        Column(
                            modifier = Modifier
                                .width(142.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { onPlayTrack(track, trendingTracks) },
                        ) {
                            AuraArtworkImage(
                                imageUrl = track.coverUrl,
                                palette = track.artwork,
                                contentDescription = track.title,
                                modifier = Modifier.size(142.dp).clip(RoundedCornerShape(10.dp)),
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = track.title,
                                color = if (track.id == currentTrackId) AuraColors.Accent else AuraColors.TextPrimary,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = track.artist,
                                color = AuraColors.TextSecondary,
                                fontSize = 11.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.clickable { onOpenArtist(track.artist) },
                            )
                        }
                    }
                }
            }
        }

        // Section 4: Today's hits (1:1 Artwork Cards Horizontal Shelf)
        val hitsPool = if (genreTracks.isNotEmpty()) genreTracks else trendingTracks
        if (hitsPool.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = t("TODAY'S HITS"),
                    color = AuraColors.Accent,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.3.sp,
                )
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    hitsPool.take(12).forEach { track ->
                        Column(
                            modifier = Modifier
                                .width(142.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { onPlayTrack(track, hitsPool) },
                        ) {
                            AuraArtworkImage(
                                imageUrl = track.coverUrl,
                                palette = track.artwork,
                                contentDescription = track.title,
                                modifier = Modifier.size(142.dp).clip(RoundedCornerShape(10.dp)),
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = track.title,
                                color = if (track.id == currentTrackId) AuraColors.Accent else AuraColors.TextPrimary,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = track.artist,
                                color = AuraColors.TextSecondary,
                                fontSize = 11.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.clickable { onOpenArtist(track.artist) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BrowseTrackRow(
    rank: Int,
    track: TrackItem,
    isCurrent: Boolean,
    isPlaying: Boolean,
    onPlay: () -> Unit,
    onOpenArtist: () -> Unit,
    onToggleLike: () -> Unit,
) {
    var contextMenuOpen by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(if (isCurrent) AuraColors.CardSurface.copy(alpha = 0.56f) else Color.Transparent)
            .auraTrackContextTrigger { contextMenuOpen = true }
            .clickable(onClick = onPlay)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "$rank",
            color = if (isCurrent) AuraColors.Accent else AuraColors.TextMuted,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.width(26.dp),
        )
        AuraArtworkImage(
            imageUrl = track.coverUrl,
            palette = track.artwork,
            contentDescription = track.title,
            modifier = Modifier.size(40.dp).clip(RoundedCornerShape(6.dp)),
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = track.title,
                color = if (isCurrent) AuraColors.Accent else AuraColors.TextPrimary,
                fontSize = 14.sp,
                fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "${track.artist}${if (track.album.isNotBlank()) " • ${track.album}" else ""}",
                color = AuraColors.TextSecondary,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.clickable(onClick = onOpenArtist),
            )
        }
        if (isCurrent) {
            EqualizerBars(isPlaying = isPlaying, color = AuraColors.Accent, height = 14.dp, modifier = Modifier.padding(end = 10.dp))
        }
        Text(
            text = formatDuration(track.durationSec),
            color = AuraColors.TextMuted,
            fontSize = 12.sp,
            modifier = Modifier.width(42.dp),
        )
        Icon(
            imageVector = if (track.isLiked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
            contentDescription = no.aura.amp.desktop.i18n.t("Favorite"),
            tint = if (track.isLiked) AuraColors.Accent else AuraColors.TextMuted.copy(alpha = 0.7f),
            modifier = Modifier
                .size(18.dp)
                .clickable(onClick = onToggleLike),
        )
        Spacer(Modifier.width(4.dp))
        no.aura.amp.desktop.ui.components.TrackContextMenuButton(
            track = track,
            expandedExternal = contextMenuOpen,
            onDismissExternal = { contextMenuOpen = false },
        )
    }
}
