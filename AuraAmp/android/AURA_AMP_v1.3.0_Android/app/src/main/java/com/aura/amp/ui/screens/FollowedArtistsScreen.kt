package com.aura.amp.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.aura.amp.data.ArtistNavigator
import com.aura.amp.data.FollowManager
import com.aura.amp.data.FollowedArtist
import com.aura.amp.i18n.tr
import com.aura.amp.ui.theme.*

/**
 * Full-screen Followed Artists view (animated in from the right when tapping "See all" in Library).
 * Shows all followed artists with instant search, tap to open ArtistDetailScreen, and quick unfollow.
 */
@Composable
fun FollowedArtistsScreen(
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val followedArtists by FollowManager.followedArtists.collectAsState()
    var query by remember { mutableStateOf("") }

    val filtered = remember(followedArtists, query) {
        val q = query.trim()
        if (q.isBlank()) followedArtists
        else followedArtists.filter { it.name.contains(q, ignoreCase = true) }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .auraBackground()
            .padding(start = 20.dp, top = 20.dp, end = 20.dp)
    ) {
        // Top Bar
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .clip(CircleShape)
                        .background(AuraCard)
                        .border(1.dp, AuraBorderGlass, CircleShape)
                        .clickable { onClose() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = tr("Back"),
                        tint = AuraTextPrimary,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Spacer(modifier = Modifier.width(14.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val heading = com.aura.amp.i18n.twoTone("Followed Artists")
                    Text(heading.first, style = TextStyle(fontSize = 21.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary))
                    Text(heading.second, style = TextStyle(fontSize = 21.sp, fontWeight = FontWeight.Bold, color = AuraOrangeAccent))
                }
            }

            Surface(
                shape = RoundedCornerShape(99.dp),
                color = AuraOrangeAccent.copy(alpha = 0.16f)
            ) {
                Text(
                    text = "${followedArtists.size}",
                    color = AuraOrangeAccent,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                )
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        // Search Filter
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("Søk i fulgte artister…", color = AuraTextSecondary, fontSize = 13.sp) },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = AuraTextSecondary) },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    IconButton(onClick = { query = "" }) {
                        Icon(Icons.Default.Close, contentDescription = null, tint = AuraTextSecondary)
                    }
                }
            },
            shape = RoundedCornerShape(16.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = AuraTextPrimary,
                unfocusedTextColor = AuraTextPrimary,
                focusedContainerColor = AuraCard,
                unfocusedContainerColor = AuraCard,
                focusedBorderColor = AuraOrangeAccent,
                unfocusedBorderColor = AuraBorderGlass
            )
        )

        Spacer(modifier = Modifier.height(16.dp))

        if (filtered.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (followedArtists.isEmpty()) "Du følger ingen artister ennå." else "Ingen treff for «$query».",
                    style = TextStyle(fontSize = 14.sp, color = AuraTextSecondary)
                )
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentPadding = PaddingValues(bottom = 190.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                items(filtered.size, key = { idx -> FollowManager.syncId(filtered[idx]) + "_$idx" }) { idx ->
                    val artist = filtered[idx]
                    FollowedArtistGridCell(
                        artist = artist,
                        onOpen = { ArtistNavigator.open(artist.name, artist.cover, artist.id) },
                        onUnfollow = { FollowManager.toggleFollow(context, artist.name, artist.cover, artist.id) }
                    )
                }
            }
        }
    }
}

@Composable
private fun FollowedArtistGridCell(
    artist: FollowedArtist,
    onOpen: () -> Unit,
    onUnfollow: () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onOpen() }
    ) {
        Box(contentAlignment = Alignment.TopEnd) {
            if (artist.cover.isNotBlank()) {
                AsyncImage(
                    model = artist.cover,
                    contentDescription = artist.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(86.dp)
                        .clip(CircleShape)
                        .border(1.5.dp, AuraOrangeAccent.copy(alpha = 0.65f), CircleShape)
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(86.dp)
                        .clip(CircleShape)
                        .background(AuraCard)
                        .border(1.5.dp, AuraOrangeAccent.copy(alpha = 0.65f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = artist.name.take(1).uppercase().ifBlank { "🎤" },
                        fontSize = 26.sp,
                        fontWeight = FontWeight.Bold,
                        color = AuraOrangeAccent
                    )
                }
            }

            Box(
                modifier = Modifier
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(Color(0xCC1A1D26))
                    .border(1.dp, AuraBorderGlass, CircleShape)
                    .clickable { onUnfollow() },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Slutt å følge",
                    tint = AuraTextSecondary,
                    modifier = Modifier.size(12.dp)
                )
            }
        }

        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = artist.name,
            style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = AuraTextPrimary),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )
    }
}
