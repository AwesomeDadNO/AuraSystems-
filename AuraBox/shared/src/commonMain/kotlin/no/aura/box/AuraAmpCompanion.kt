package no.aura.box

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.QueueMusic
import androidx.compose.material.icons.outlined.SkipNext
import androidx.compose.material.icons.outlined.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import no.aura.box.ui.AuraAmpGlyph
import no.aura.box.ui.Brand
import no.aura.box.ui.LocalAuraAppearance
import no.aura.box.ui.Pill
import no.aura.box.ui.videoFocusRing

interface AuraAmpCompanion {
    suspend fun installed(): Boolean
    suspend fun widget(): AuraAmpWidgetState?
    suspend fun control(action: AuraAmpAction): Boolean = false
    fun open(): Boolean
}

enum class AuraAmpAction(val command: String) {
    Play("play"), Pause("pause"), Previous("previous"), Next("next"),
}

@Immutable
data class AuraAmpWidgetState(
    val title: String,
    val artist: String,
    val playing: Boolean,
    val artwork: String? = null,
    val canControl: Boolean = false,
    val upcoming: List<AuraAmpUpcomingTrack> = emptyList(),
    val playlist: String? = null,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val playlistTrackCount: Int = 0,
)

@Immutable
data class AuraAmpUpcomingTrack(
    val title: String,
    val artist: String,
    val artwork: String?,
    val durationMs: Long = 0L,
)

fun auraAmpArtwork(raw: String?): String? = raw?.takeIf {
    it.length in 8..2048 &&
        (it.startsWith("https://", ignoreCase = true) || it.startsWith("http://", ignoreCase = true)) &&
        it.none { char -> char.isWhitespace() || char.isISOControl() }
}

@Immutable
data class AuraAmpAvailability(val installed: Boolean = false, val playback: AuraAmpWidgetState? = null)

@Composable
fun rememberAuraAmp(
    companion: AuraAmpCompanion?,
    showPlayback: Boolean = false,
    retainLastPlayback: Boolean = true,
): AuraAmpAvailability =
    produceState(AuraAmpAvailability(), companion, showPlayback, retainLastPlayback) {
        value = AuraAmpAvailability()
        if (companion == null) return@produceState
        var lastRead = TimeSource.Monotonic.markNow()
        while (true) {
            val installed = readCompanion { companion.installed() } ?: value.installed
            val playback = if (installed && showPlayback) readCompanion { companion.widget() } else null
            if (playback != null) lastRead = TimeSource.Monotonic.markNow()
            val previous = value.playback.takeIf {
                retainLastPlayback && installed && showPlayback && lastRead.elapsedNow().inWholeSeconds < 6
            }
            value = AuraAmpAvailability(installed, playback ?: previous)
            delay(if (installed && showPlayback) 1_000L else 8_000L)
        }
    }.value

internal suspend fun <T> readCompanion(read: suspend () -> T): T? = try {
    read()
} catch (cancel: CancellationException) {
    throw cancel
} catch (_: Exception) {
    null
}

private fun formatAmpClock(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    return "${mins}:${secs.toString().padStart(2, '0')}"
}

/**
 * 4-card 16:9 AuraAmp Home shelf at the top of AuraBox:
 *  1. Now Playing (16:9): Play/Pause/Next/Prev controls, elapsed / total time, faded album art + Aura backdrop fade, Artist & Title.
 *  2. Up Next #1 (16:9): First upcoming track in queue — exact same faded album art + Aura fade + Artist & Title (without controls).
 *  3. Up Next #2 (16:9): Second upcoming track in queue — exact same layout.
 *  4. Active Playlist (16:9): Faded vinyl LP record in the LEFT half + Aura fade + playlist title & song count.
 */
@Composable
fun AuraAmpHomeWidget(companion: AuraAmpCompanion, playback: AuraAmpWidgetState?, modifier: Modifier = Modifier) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val gap = 12.dp
        val fitFour = ((maxWidth - gap * 3) / 4f).coerceIn(220.dp, 340.dp)
        val cardWidth = if (maxWidth >= 920.dp) fitFour else minOf(maxWidth * 0.78f, 300.dp)
        val cardMod = Modifier.width(cardWidth).aspectRatio(16f / 9f)
        val up1 = playback?.upcoming?.getOrNull(0)
        val up2 = playback?.upcoming?.getOrNull(1)
        val playlistName = playback?.playlist?.takeIf(String::isNotBlank) ?: t("Queue")
        val playlistCount = playback?.playlistTrackCount?.takeIf { it > 0 }
            ?: ((playback?.upcoming?.size ?: 0) + if (playback != null) 1 else 0)

        LazyRow(horizontalArrangement = Arrangement.spacedBy(gap)) {
            item("amp-card-now") {
                AuraAmpNowPlayingCard(companion, playback, modifier.then(cardMod))
            }
            item("amp-card-next-1") {
                AuraAmpTrackCard(
                    companion = companion,
                    eyebrow = "${t("Up next")} · 1",
                    track = up1,
                    fallbackTitle = t("Queue"),
                    modifier = cardMod,
                )
            }
            item("amp-card-next-2") {
                AuraAmpTrackCard(
                    companion = companion,
                    eyebrow = "${t("Up next")} · 2",
                    track = up2,
                    fallbackTitle = t("Queue"),
                    modifier = cardMod,
                )
            }
            item("amp-card-playlist") {
                AuraAmpPlaylistCard(
                    companion = companion,
                    name = playlistName,
                    songCount = playlistCount,
                    modifier = cardMod,
                )
            }
        }
    }
}

@Composable
private fun AuraBackdropScrim() {
    val appearance = LocalAuraAppearance.current
    Box(
        Modifier.fillMaxSize().background(
            Brush.verticalGradient(
                0f to appearance.top.copy(alpha = 0.56f),
                0.46f to appearance.top.copy(alpha = 0.78f),
                1f to appearance.background.copy(alpha = 0.96f),
            )
        )
    )
}

@Composable
private fun AuraMetadataBackdrop(content: @Composable ColumnScope.() -> Unit) {
    val appearance = LocalAuraAppearance.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(
                Brush.horizontalGradient(
                    0f to appearance.panel.copy(alpha = 0.88f),
                    0.65f to appearance.top.copy(alpha = 0.82f),
                    1f to appearance.background.copy(alpha = 0.86f),
                )
            )
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalArrangement = Arrangement.spacedBy(1.dp),
        content = content,
    )
}

@Composable
private fun AuraAmpNowPlayingCard(companion: AuraAmpCompanion, playback: AuraAmpWidgetState?, modifier: Modifier) {
    val appearance = LocalAuraAppearance.current
    val scope = rememberCoroutineScope()
    var busy by remember(companion) { mutableStateOf(false) }
    var failed by remember(companion, playback?.title) { mutableStateOf(false) }

    var livePosMs by remember(playback?.title, playback?.positionMs) {
        mutableLongStateOf(playback?.positionMs ?: 0L)
    }
    LaunchedEffect(playback?.playing, playback?.positionMs, playback?.durationMs, playback?.title) {
        livePosMs = playback?.positionMs ?: 0L
        if (playback?.playing == true) {
            val dur = playback.durationMs
            while (true) {
                delay(1_000L)
                livePosMs = if (dur > 0L) (livePosMs + 1_000L).coerceAtMost(dur) else (livePosMs + 1_000L)
            }
        }
    }

    fun send(action: AuraAmpAction) {
        if (busy) return
        busy = true
        scope.launch {
            try { failed = readCompanion { companion.control(action) } != true }
            finally { busy = false }
        }
    }

    val shape = RoundedCornerShape(18.dp)
    Surface(
        onClick = { if (playback == null || !playback.canControl) companion.open() },
        modifier = modifier.videoFocusRing(shape),
        shape = shape,
        color = appearance.top,
    ) {
        Box(Modifier.fillMaxSize().clip(shape).border(1.dp, Color.White.copy(alpha = 0.08f), shape)) {
            playback?.artwork?.let {
                AsyncImage(
                    model = it,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize().alpha(0.46f),
                    contentScale = ContentScale.Crop,
                )
            }
            AuraBackdropScrim()

            Column(
                modifier = Modifier.fillMaxSize().padding(12.dp),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                // Top row: AuraAmp icon + transport controls + elapsed/duration time
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(AuraAmpGlyph, contentDescription = "AuraAmp", tint = Brand, modifier = Modifier.size(18.dp))
                        if (playback != null) {
                            val dur = playback.durationMs
                            val timeLabel = if (dur > 0L) {
                                "${formatAmpClock(livePosMs)} / ${formatAmpClock(dur)}"
                            } else {
                                formatAmpClock(livePosMs)
                            }
                            Text(
                                text = timeLabel,
                                color = Color(0xFFD7E4DF),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                            )
                        }
                    }

                    if (playback?.canControl == true) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            IconButton(
                                onClick = { send(AuraAmpAction.Previous) },
                                modifier = Modifier.size(30.dp).videoFocusRing(),
                            ) {
                                Icon(Icons.Outlined.SkipPrevious, t("Previous"), tint = Color.White, modifier = Modifier.size(19.dp))
                            }
                            IconButton(
                                onClick = { send(if (playback.playing) AuraAmpAction.Pause else AuraAmpAction.Play) },
                                modifier = Modifier.size(32.dp).clip(CircleShape).background(Brand.copy(alpha = 0.22f)).videoFocusRing(),
                            ) {
                                Icon(
                                    imageVector = if (playback.playing) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
                                    contentDescription = t(if (playback.playing) "Pause" else "Play"),
                                    tint = Brand,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            IconButton(
                                onClick = { send(AuraAmpAction.Next) },
                                modifier = Modifier.size(30.dp).videoFocusRing(),
                            ) {
                                Icon(Icons.Outlined.SkipNext, t("Next"), tint = Color.White, modifier = Modifier.size(19.dp))
                            }
                        }
                    }
                }

                // Bottom metadata with Aura fade backdrop: Artist + Title
                if (playback == null) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        AuraMetadataBackdrop {
                            Text("AuraAmp", color = Brand, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                            Text(t("Open AuraAmp"), color = Color.White, style = MaterialTheme.typography.titleMedium, maxLines = 1)
                        }
                    }
                } else {
                    AuraMetadataBackdrop {
                        if (playback.artist.isNotBlank()) {
                            Text(
                                text = playback.artist,
                                color = Brand,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Text(
                            text = playback.title,
                            color = Color.White,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (failed) {
                            Text(
                                text = t("AuraAmp did not respond."),
                                color = Color(0xFFFFB490),
                                fontSize = 10.5.sp,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AuraAmpTrackCard(
    companion: AuraAmpCompanion,
    eyebrow: String,
    track: AuraAmpUpcomingTrack?,
    fallbackTitle: String,
    modifier: Modifier,
) {
    val appearance = LocalAuraAppearance.current
    val shape = RoundedCornerShape(18.dp)
    Surface(
        onClick = { companion.open() },
        modifier = modifier.videoFocusRing(shape),
        shape = shape,
        color = appearance.top,
    ) {
        Box(Modifier.fillMaxSize().clip(shape).border(1.dp, Color.White.copy(alpha = 0.08f), shape)) {
            track?.artwork?.let {
                AsyncImage(
                    model = it,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize().alpha(0.46f),
                    contentScale = ContentScale.Crop,
                )
            }
            AuraBackdropScrim()

            Column(
                modifier = Modifier.fillMaxSize().padding(12.dp),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = eyebrow,
                        color = Color(0xFFD7E4DF),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                    if (track != null && track.durationMs > 0L) {
                        Text(
                            text = formatAmpClock(track.durationMs),
                            color = Color(0xFFD7E4DF),
                            fontSize = 11.sp,
                            maxLines = 1,
                        )
                    }
                }

                AuraMetadataBackdrop {
                    if (track != null) {
                        if (track.artist.isNotBlank()) {
                            Text(
                                text = track.artist,
                                color = Brand,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Text(
                            text = track.title,
                            color = Color.White,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    } else {
                        Text(
                            text = "AuraAmp",
                            color = Brand,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                        Text(
                            text = fallbackTitle,
                            color = Color.White.copy(alpha = 0.82f),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AuraAmpPlaylistCard(
    companion: AuraAmpCompanion,
    name: String,
    songCount: Int,
    modifier: Modifier,
) {
    val appearance = LocalAuraAppearance.current
    val shape = RoundedCornerShape(18.dp)
    Surface(
        onClick = { companion.open() },
        modifier = modifier.videoFocusRing(shape),
        shape = shape,
        color = appearance.top,
    ) {
        Box(Modifier.fillMaxSize().clip(shape).border(1.dp, Color.White.copy(alpha = 0.08f), shape)) {
            // Faded vinyl LP record in the LEFT half
            Canvas(Modifier.fillMaxSize()) {
                val center = Offset(size.width * 0.24f, size.height * 0.50f)
                val radius = size.height * 0.68f
                drawCircle(Color(0xFF0A0E0D).copy(alpha = 0.72f), radius, center)
                repeat(12) { groove ->
                    drawCircle(
                        color = Color.White.copy(alpha = 0.09f),
                        radius = radius * (0.42f + groove * 0.044f),
                        center = center,
                        style = Stroke(1.dp.toPx()),
                    )
                }
                drawCircle(Brand.copy(alpha = 0.72f), radius * 0.26f, center)
                drawCircle(Color(0xFF0A0E0D), radius * 0.05f, center)
            }

            // Aura backdrop fade from right over the left vinyl LP
            Box(
                Modifier.fillMaxSize().background(
                    Brush.horizontalGradient(
                        0f to appearance.top.copy(alpha = 0.28f),
                        0.42f to appearance.top.copy(alpha = 0.78f),
                        1f to appearance.background.copy(alpha = 0.96f),
                    )
                )
            )

            Column(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxWidth(0.68f)
                    .fillMaxHeight()
                    .padding(12.dp),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(Icons.Outlined.QueueMusic, contentDescription = null, tint = Brand, modifier = Modifier.size(17.dp))
                    Text(
                        text = t("Playlist"),
                        color = Color(0xFFD7E4DF),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }

                AuraMetadataBackdrop {
                    Text(
                        text = "$songCount ${t("songs")}",
                        color = Brand,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                    Text(
                        text = name,
                        color = Color.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
