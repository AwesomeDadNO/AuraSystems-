package no.aura.box.ui

import no.aura.box.t
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import no.aura.os.v2.tmdb.MediaType
import no.aura.os.v2.tmdb.TmdbImages
import no.aura.os.v2.tmdb.TmdbTitle

// The design: near-black with a deep green glow, large rounded panels, white primary pills with a black play circle,
// a mint accent and a red heart. AuraBox orange is kept for the logo only.
/** Accent: orange for the active menu icon, the play rings and progress (as in the AuraAmp app). */
internal val Orange = Color(0xFFFF7A1A)
/** Mint: selected chips and liked songs. */
internal val Mint = Color(0xFF8FE3C4)
internal val Brand = Color(0xFFFF822B)
internal val Heart = Color(0xFFFF4D5E)
internal val Night: Color @Composable get() = LocalAuraAppearance.current.background
internal val SurfaceColor: Color @Composable get() = LocalAuraAppearance.current.surface
internal val PanelColor: Color @Composable get() = LocalAuraAppearance.current.panel
internal val PillDark: Color @Composable get() = LocalAuraAppearance.current.pill
internal val Muted = Color(0xFF959CA3)
val LocalStrongDpadFocus = androidx.compose.runtime.staticCompositionLocalOf { false }
internal val PanelShape = RoundedCornerShape(28.dp)

internal fun TmdbTitle.summary(): String =
    listOfNotNull(if (ref.type == MediaType.MOVIE) t("Movie") else t("Series"), year).joinToString(" · ")

/** Hover (mouse) or keyboard focus: both light a card up the way D-pad focus does on the TV. */
@Composable
internal fun rememberHighlight(): Pair<MutableInteractionSource, Boolean> {
    val source = remember { MutableInteractionSource() }
    val hovered by source.collectIsHoveredAsState()
    val focused by source.collectIsFocusedAsState()
    return source to (hovered || focused)
}

/** A round pill. Primary: white with dark text and the icon in a black circle at the end ("Spill nå"). Otherwise dark. */
@Composable
internal fun Pill(
    label: String, icon: ImageVector? = null, primary: Boolean = false,
    modifier: Modifier = Modifier, logo: Painter? = null, playback: Boolean = false, countdownFill: Float? = null, onClick: () -> Unit,
) {
    val (source, lit) = rememberHighlight()
    Row(
        modifier.heightIn(min = 46.dp).clip(CircleShape)
            .then(if (countdownFill != null) Modifier.drawBehind {
                drawRect(Color(0xFF4A2C1C))
                drawRect(Color(0xFFCA531A), size = androidx.compose.ui.geometry.Size(size.width * countdownFill, size.height))
            } else if (playback) Modifier.background(Brush.horizontalGradient(listOf(Color(0xFFFF9742), Color(0xFFFF761C))))
                else Modifier.background(if (primary) Color.White else if (lit) Color(0xFF383C3F) else PillDark))
            .then(if (lit && playback) Modifier.border(3.dp, Night, CircleShape)
                else if (LocalStrongDpadFocus.current && lit) Modifier.border(3.dp, Brand, CircleShape) else Modifier)
            .hoverable(source).clickable(interactionSource = source, indication = androidx.compose.foundation.LocalIndication.current, onClick = onClick)
            .padding(start = if ((!primary || playback) && icon != null) 14.dp else 22.dp, end = if (primary && !playback && icon != null) 5.dp else 22.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (icon != null && (!primary || playback)) Icon(icon, null, Modifier.size(18.dp), tint = if (playback && countdownFill == null) Night else Color.White)
        if (logo != null) Icon(logo, null, Modifier.size(18.dp), tint = Color.Unspecified)
        Text(label, color = if (primary || playback && countdownFill == null) Night else Color.White, fontSize = 15.sp,
            fontWeight = if (playback) FontWeight.Bold else FontWeight.Medium)
        if (icon != null && primary && !playback) Box(Modifier.size(38.dp).clip(CircleShape).background(if (lit) Color(0xFF2C2F31) else Night)
            .border(2.dp, Orange, CircleShape), contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(18.dp), tint = Color.White)
        }
    }
}

/** A rounded panel, the design's main building block. */
@Composable
internal fun Panel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) =
    Column(modifier.fillMaxWidth().clip(PanelShape).background(PanelColor).padding(22.dp), verticalArrangement = Arrangement.spacedBy(14.dp), content = content)

@Composable
internal fun FilterButton(label: String, selected: Boolean, modifier: Modifier = Modifier, selectedColor: Color = Mint, onClick: () -> Unit) {
    val (source, lit) = rememberHighlight()
    Row(modifier.heightIn(min = 38.dp).clip(CircleShape).background(if (selected) selectedColor else if (lit) Color(0xFF383C3F) else PillDark)
        .then(if (LocalStrongDpadFocus.current && lit) Modifier.border(3.dp, Color.White, CircleShape) else Modifier)
        .hoverable(source).clickable(interactionSource = source, indication = androidx.compose.foundation.LocalIndication.current, onClick = onClick)
        .padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically) {
        // Light text on Aura orange (colour spec); dark text on the light selection colours.
        Text(label, color = if (selected && selectedColor != Orange) Night else Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
internal fun SectionTitle(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier, fontSize = 22.sp, fontWeight = FontWeight.Medium)

/** Horizontal content row navigable by scroll gestures, keyboard and D-pad. */
@Composable
internal fun Shelf(
    title: String,
    modifier: Modifier = Modifier,
    state: LazyListState = rememberLazyListState(),
    spacing: Dp = 10.dp,
    content: LazyListScope.() -> Unit,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (title.isNotBlank()) SectionTitle(title)
        LazyRow(state = state, horizontalArrangement = Arrangement.spacedBy(spacing), content = content)
    }
}

@Composable
internal fun HomeCategories(
    genres: List<WheelGenre>, selectedGenre: Int = 0, state: LazyListState = rememberLazyListState(),
    onOpen: (WheelGenre) -> Unit,
) {
    LazyRow(state = state, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        itemsIndexed(genres, key = { _, genre -> genre.id }) { _, genre ->
            FilterButton(genre.name, selected = genre.id == selectedGenre, selectedColor = Color(0xFFF9F8FF)) { onOpen(genre) }
        }
    }
}

@Composable
internal fun HomePosters(items: List<TmdbTitle>, open: (TmdbTitle) -> Unit, label: String = "",
    logo: String? = null, ranked: Boolean = false, onFocus: ((FocusRequester) -> Unit)? = null) {
    val width = LocalMetrics.current.posterWidth
    Shelf(label, spacing = 14.dp) {
        itemsIndexed(items, key = { _, item -> item.ref.key }) { index, item ->
            Column(Modifier.width(width), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                TitleCard(item, width, portrait = true, logo = logo, rank = (index + 1).takeIf { ranked }, onFocus = onFocus) { open(item) }
                Text(item.title, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
                Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    item.year?.let { Text(it, color = Muted, fontSize = 12.sp) }
                    item.voteAverage?.takeIf { it > 0 }?.let {
                        Text("★ ${kotlin.math.round(it * 10) / 10}", color = Color(0xFFFFCC19), fontSize = 12.sp)
                    }
                }
            }
        }
    }
}

/** A poster (2:3) or backdrop (16:9) card. */
@Composable
internal fun TitleCard(item: TmdbTitle, width: Dp, portrait: Boolean,
    logo: String? = null, rank: Int? = null, onFocus: ((FocusRequester) -> Unit)? = null, onClick: () -> Unit) {
    val (source, lit) = rememberHighlight()
    val shape = RoundedCornerShape(20.dp)
    val focus = if (onFocus == null) Modifier else {
        val requester = remember { FocusRequester() }
        Modifier.focusRequester(requester).onFocusChanged { if (it.isFocused) onFocus(requester) }
    }
    Box(Modifier.width(width).height(if (portrait) width * 1.5f else width * 9f / 16f).clip(shape)
        .background(SurfaceColor).then(focus)
        .hoverable(source).clickable(interactionSource = source, indication = androidx.compose.foundation.LocalIndication.current, onClickLabel = t("Open %s", item.title), onClick = onClick)
        .border(if (lit) 2.dp else 0.dp, if (lit) Color.White else Color.Transparent, shape),
        contentAlignment = Alignment.BottomStart) {
        val artwork = if (portrait) TmdbImages.url("w342", item.posterPath)
        else TmdbImages.url(TmdbImages.CARD_BACKDROP, item.backdropPath) ?: TmdbImages.url("w342", item.posterPath)
        AsyncImage(artwork, if (portrait && artwork != null) item.title else null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        logo?.let {
            AsyncImage(it, null, Modifier.align(Alignment.TopEnd).padding(7.dp).size(27.dp)
                .clip(RoundedCornerShape(6.dp)))
        }
        rank?.let {
            Text(it.toString(), Modifier.align(Alignment.BottomStart).padding(8.dp)
                .clip(RoundedCornerShape(8.dp)).background(Night.copy(alpha = .88f)).padding(horizontal = 8.dp),
                fontSize = 38.sp, fontWeight = FontWeight.ExtraBold, color = Color.White)
        }
        if (!portrait || artwork == null) {
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, Night.copy(alpha = .95f)))))
            Text(item.title, Modifier.padding(horizontal = 12.dp, vertical = 9.dp), fontSize = 15.sp,
                fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** A titled row of title cards. */
@Composable
internal fun ContentRow(label: String, items: List<TmdbTitle>, portrait: Boolean = true,
    onFocus: ((FocusRequester) -> Unit)? = null, open: (TmdbTitle) -> Unit) {
    if (items.isEmpty()) return
    val width = if (portrait) LocalMetrics.current.posterWidth else LocalMetrics.current.backdropWidth
    Shelf(label, spacing = 14.dp) {
        itemsIndexed(items, key = { _, item -> item.ref.key }) { _, item -> TitleCard(item, width, portrait, onFocus = onFocus) { open(item) } }
    }
}

/** Sizes that differ between a phone, a tablet and a PC window. */
internal data class Metrics(
    val compact: Boolean,
    val heroHeight: Dp,
    val posterWidth: Dp,
    val backdropWidth: Dp,
    val genreWidth: Dp,
    val gutter: Dp,
)

internal val LocalMetrics = staticCompositionLocalOf { Metrics(false, 340.dp, 130.dp, 250.dp, 184.dp, 28.dp) }

internal fun metricsFor(width: Dp, height: Dp): Metrics {
    val compact = width < 600.dp
    val hero = when {
        compact -> 260.dp
        else -> (width * 0.36f).coerceIn(300.dp, 460.dp).coerceAtMost(height * 0.55f)
    }
    return Metrics(
        compact = compact,
        heroHeight = hero,
        posterWidth = when { compact -> 110.dp; width < 1100.dp -> 128.dp; else -> 146.dp },
        backdropWidth = if (compact) 220.dp else 260.dp,
        genreWidth = if (compact) 150.dp else 184.dp,
        gutter = if (compact) 16.dp else 28.dp,
    )
}
