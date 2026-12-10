package no.aura.launcher

import no.aura.box.t

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Favorite
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import no.aura.os.v2.tmdb.MediaType
import no.aura.os.v2.tmdb.TmdbImages
import no.aura.os.v2.tmdb.TmdbResult
import no.aura.os.v2.tmdb.TmdbDetails
import no.aura.os.v2.tmdb.TmdbTitle

// ---- Shared, testable rules ---------------------------------------------------

/** How long each Home hero stays before the next one. */
internal const val HomeHeroRotateMs = 20_000L

/** Height of the one big hero at the top of Home, Hot & New, Movies and TV. */
internal val PageHeroHeight = 300.dp

/** Home and Live cards that sit side by side share one size (16:9). */
internal val HomeCardWidth = 240.dp

/**
 * The four Home heroes: film, serie, film, serie. Titles without a backdrop are
 * skipped (the hero is a picture). If one kind runs out the other fills in, so
 * Home still gets four heroes when, say, series fail to load.
 */
internal fun homeHeroItems(movies: List<TmdbTitle>, series: List<TmdbTitle>, count: Int = 4): List<TmdbTitle> {
    val m = movies.filter { it.ref.type == MediaType.MOVIE && it.backdropPath != null }.distinctBy { it.ref.key }
    val s = series.filter { it.ref.type == MediaType.TV && it.backdropPath != null }.distinctBy { it.ref.key }
    val out = mutableListOf<TmdbTitle>()
    var mi = 0
    var si = 0
    while (out.size < count && (mi < m.size || si < s.size)) {
        val wantMovie = out.size % 2 == 0
        out += when {
            wantMovie && mi < m.size -> m[mi++]
            !wantMovie && si < s.size -> s[si++]
            mi < m.size -> m[mi++]
            else -> s[si++]
        }
    }
    return out
}

/** The hero after stepping [step] places, wrapping around. */
internal fun nextHeroIndex(current: Int, count: Int, step: Int = 1): Int =
    if (count <= 0) 0 else Math.floorMod(current + step, count)

/** "Mest sett" on Home: films and series taking turns, without the titles already in the hero. */
internal fun mostViewed(movies: List<TmdbTitle>, series: List<TmdbTitle>, skip: Collection<TmdbTitle>, limit: Int = 20): List<TmdbTitle> {
    val skipKeys = skip.mapTo(HashSet()) { it.ref.key }
    val m = movies.filter { it.ref.key !in skipKeys }
    val s = series.filter { it.ref.key !in skipKeys }
    return (0 until maxOf(m.size, s.size)).flatMap { listOfNotNull(m.getOrNull(it), s.getOrNull(it)) }
        .distinctBy { it.ref.key }.take(limit)
}

/** "Film • Komedie • Drama • 2026" under the hero title. */
internal fun heroMeta(title: TmdbTitle, genres: Map<Int, String>): String =
    listOfNotNull(
        if (title.ref.type == MediaType.MOVIE) "Film" else "Serie",
        title.genreIds.mapNotNull { genres[it] }.take(2).joinToString(" • ").ifBlank { null },
        title.year,
        title.voteAverage?.takeIf { it > 0 }?.let { "★ %.1f".format(java.util.Locale.ROOT, it) },
    ).joinToString(" • ")

internal data class WheelGenre(val id: Int, val name: String)

private val movieGenreOrder = listOf(28, 35, 18, 53, 27, 878, 10749, 16, 99, 80, 10751, 14, 12, 9648, 36, 10402, 10752, 37)
private val tvGenreOrder = listOf(10759, 35, 18, 80, 10765, 99, 16, 9648, 10751, 10764, 10762, 10768, 37)

/** The genre wheel under a hero: the best known genres first, then the rest A–Å, then Anime. */
internal fun genreWheel(genres: Map<Int, String>, type: MediaType, animeEnabled: Boolean = true): List<WheelGenre> {
    // Empty until the genres have loaded: a wheel holding only "Anime" would
    // anchor the row on it and open scrolled to the end.
    if (genres.isEmpty()) return emptyList()
    val order = if (type == MediaType.MOVIE) movieGenreOrder else tvGenreOrder
    val known = order.mapNotNull { id -> genres[id]?.let { WheelGenre(id, it) } }
    val rest = genres.filterKeys { it !in order }.map { (id, name) -> WheelGenre(id, name) }.sortedBy { it.name }
    return known + rest + listOfNotNull(WheelGenre(AnimeGenre, "Anime").takeIf { animeEnabled })
}

/** TMDB uses other genre ids for series; the Hot & New wheel (film genres) maps them here. */
internal fun tvGenreFor(movieGenre: Int): Int = when (movieGenre) {
    28, 12 -> 10759
    878, 14 -> 10765
    10752 -> 10768
    else -> movieGenre
}

/** How a genre's name is set on its black card: a typeface that fits the genre. */
internal data class GenreLettering(
    val typeface: String, // an Android system font family
    val bold: Boolean = true,
    val italic: Boolean = false,
    val upper: Boolean = true,
    val spacing: Float = 1f, // letter spacing in sp
    val size: Float = 19f,
)

internal fun genreLettering(id: Int): GenreLettering = when (id) {
    28, 10759 -> GenreLettering("sans-serif-condensed", italic = true, spacing = 2f, size = 22f)          // Action
    12 -> GenreLettering("sans-serif-condensed", italic = true, spacing = 1f)                              // Adventure
    35 -> GenreLettering("casual", upper = false, size = 22f)                                               // Comedy
    18 -> GenreLettering("serif", bold = false, italic = true, upper = false, spacing = 0f, size = 23f)    // Drama
    53 -> GenreLettering("sans-serif-condensed", bold = false, spacing = 6f, size = 17f)                   // Thriller
    27 -> GenreLettering("serif", spacing = 3f, size = 21f)                                                // Horror
    878, 10765 -> GenreLettering("monospace", italic = true, spacing = 1f)                                 // Sci-fi
    10749 -> GenreLettering("cursive", upper = false, spacing = 0f, size = 25f)                            // Romance
    16, 10762 -> GenreLettering("casual", spacing = 1f, size = 20f)                                        // Animation, Kids
    99 -> GenreLettering("sans-serif-light", bold = false, spacing = 4f, size = 16f)                       // Documentary
    80 -> GenreLettering("serif-monospace", spacing = 1f)                                                  // Crime
    10751 -> GenreLettering("casual", upper = false, size = 21f)                                           // Family
    14 -> GenreLettering("serif", italic = true, upper = false, spacing = 0f, size = 23f)                  // Fantasy
    9648 -> GenreLettering("sans-serif-smallcaps", spacing = 3f, upper = false, size = 21f)                // Mystery
    36 -> GenreLettering("serif", bold = false, spacing = 5f, size = 17f)                                  // History
    10402 -> GenreLettering("cursive", upper = false, spacing = 0f, size = 25f)                            // Music
    10752, 10768 -> GenreLettering("sans-serif-condensed", spacing = 3f, size = 21f)                       // War
    37 -> GenreLettering("serif", spacing = 4f, size = 20f)                                                // Western
    10764 -> GenreLettering("sans-serif", italic = true, spacing = 1f)                                     // Reality
    AnimeGenre -> GenreLettering("sans-serif-black", italic = true, spacing = 2f, size = 21f)              // Anime
    else -> GenreLettering("sans-serif-medium", spacing = 1f)
}

private fun GenreLettering.fontFamily() = androidx.compose.ui.text.font.FontFamily(
    android.graphics.Typeface.create(typeface, when {
        bold && italic -> android.graphics.Typeface.BOLD_ITALIC
        bold -> android.graphics.Typeface.BOLD
        italic -> android.graphics.Typeface.ITALIC
        else -> android.graphics.Typeface.NORMAL
    }),
)

// ---- Components ----------------------------------------------------------------

/**
 * The one big, framed hero at the top of a page. The picture and text crossfade
 * when the title changes, while the buttons stay put, so focus is never lost
 * and the page never moves.
 */
@Composable
internal fun PageHero(
    title: TmdbTitle?,
    label: String,
    genres: Map<Int, String>,
    menu: FocusRequester,
    entry: FocusRequester?,
    onFocused: (FocusRequester) -> Unit,
    onOpen: (TmdbTitle) -> Unit,
    position: Pair<Int, Int>? = null, // (current, count) for the Home carousel dots
    onStep: ((Int) -> Unit)? = null,
    listState: androidx.compose.foundation.lazy.LazyListState? = null,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(20.dp)
    val play = entry ?: remember { FocusRequester() }
    val info = remember { FocusRequester() }
    val scope = rememberCoroutineScope()
    // Google TV scrolls a focused element towards a fixed point on screen, which
    // pushes the top of the hero under the top bar. On the hero the page belongs
    // at the very top instead.
    fun focusedHero(target: FocusRequester) {
        onFocused(target)
        if (listState != null) scope.launch { withFrameNanos { }; listState.animateScrollToItem(0) }
    }
    Box(modifier.fillMaxWidth().height(PageHeroHeight).clip(shape).background(SurfaceColor)) {
        Crossfade(title, animationSpec = tween(450), label = "Page hero") { shown ->
            if (shown != null) Box(Modifier.fillMaxSize()) {
                AsyncImage(TmdbImages.url(TmdbImages.HERO, shown.backdropPath ?: shown.posterPath), shown.title,
                    Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(
                    0f to Night.copy(alpha = .94f), .45f to Night.copy(alpha = .45f), .75f to Color.Transparent)))
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
                    0f to Color.Transparent, .55f to Color.Transparent, 1f to Night.copy(alpha = .85f))))
                Column(Modifier.align(Alignment.BottomStart).padding(start = 28.dp, bottom = 66.dp).widthIn(max = 540.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(label, color = Orange, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Text(shown.title, fontSize = 42.sp, lineHeight = 45.sp, fontWeight = FontWeight.ExtraBold,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(heroMeta(shown, genres), color = Color(0xFFD4DADD), fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    if (shown.overview.isNotBlank()) Text(shown.overview, color = Color(0xFFC2CACE), fontSize = 13.sp,
                        lineHeight = 17.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        if (title == null) Text("Henter …", Modifier.align(Alignment.Center), color = Color.LightGray)
        Row(Modifier.align(Alignment.BottomStart).padding(start = 28.dp, bottom = 18.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Pill("Se nå", Icons.Outlined.PlayArrow, primary = true, modifier = Modifier.focusRequester(play)
                .focusProperties { left = menu; right = info }
                .onFocusChanged { if (it.isFocused) focusedHero(play) }) { title?.let(onOpen) }
            Pill("Mer info", Icons.Outlined.Info, modifier = Modifier.focusRequester(info)
                .onFocusChanged { if (it.isFocused) focusedHero(info) }
                .onPreviewKeyEvent {
                    // Right from the last button shows the next hero on Home.
                    if (onStep != null && it.type == KeyEventType.KeyDown && it.key == Key.DirectionRight) { onStep(1); true } else false
                }) { title?.let(onOpen) }
        }
        if (position != null && position.second > 1) Row(Modifier.align(Alignment.BottomEnd).padding(end = 22.dp, bottom = 28.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            repeat(position.second) { i ->
                val active = i == position.first
                Box(Modifier.size(width = if (active) 18.dp else 6.dp, height = 6.dp)
                    .background(if (active) Orange else Color(0x88FFFFFF), CircleShape))
            }
        }
    }
}

/** Home's hero: four titles (film, serie, film, serie) that change every 20 seconds. */
@Composable
internal fun HomeHeroCarousel(
    items: List<TmdbTitle>,
    genres: Map<Int, String>,
    menu: FocusRequester,
    entry: FocusRequester?,
    onFocused: (FocusRequester) -> Unit,
    listState: androidx.compose.foundation.lazy.LazyListState? = null,
    liked: Set<String>,
    onLike: (TmdbTitle) -> Unit,
    categoryFocus: FocusRequester,
    compact: Boolean = false,
    emptyLabel: String? = null,
    keepFocusInHero: Boolean = false,
    onOpen: (TmdbTitle) -> Unit,
) {
    var index by remember(items) { mutableIntStateOf(0) }
    // Keyed on index too, so stepping by hand starts a fresh 20 seconds.
    LaunchedEffect(items, index) {
        if (items.size > 1) {
            delay(HomeHeroRotateMs)
            index = nextHeroIndex(index, items.size)
        }
    }
    val current = items.getOrNull(index)
    if (current == null && emptyLabel == null) return
    val uri = LocalUriHandler.current
    val scope = rememberCoroutineScope()
    val play = entry ?: remember { FocusRequester() }
    val artworkFocus = remember { FocusRequester() }
    val favorite = remember { FocusRequester() }
    val dots = remember(items.size) { List(items.size) { FocusRequester() } }
    var artworkFocused by remember { mutableStateOf(false) }
    var actionFocused by remember { mutableStateOf(false) }
    var favoriteFocused by remember { mutableStateOf(false) }
    val actionShape = RoundedCornerShape(24.dp)
    val shape = RoundedCornerShape(22.dp)
    val text = Color(0xFFF9F8FF)
    val legacyCarouselKeys = if (keepFocusInHero) Modifier else Modifier.onPreviewKeyEvent { event ->
        when {
            items.size < 2 || event.type != KeyEventType.KeyDown -> false
            event.key == Key.DirectionLeft -> { index = nextHeroIndex(index, items.size, -1); true }
            event.key == Key.DirectionRight -> { index = nextHeroIndex(index, items.size, 1); true }
            else -> false
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth().then(legacyCarouselKeys)) {
        val peek = maxWidth * .085f
        val fullHeight = ((maxWidth - peek * 2) * .39f).coerceIn(160.dp, 365.dp)
        val targetHeight = if (compact) (fullHeight * .62f).coerceAtLeast(160.dp) else fullHeight
        val height = if (listState != null) {
            animateDpAsState(targetHeight, tween(durationMillis = 320), label = "Home hero height").value
        } else targetHeight
        if (current == null) {
            Box(Modifier.fillMaxWidth().height(height + 20.dp)) {
                Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(height).clip(shape).background(SurfaceColor),
                    contentAlignment = Alignment.CenterStart) {
                    Text(emptyLabel.orEmpty(), Modifier.padding(24.dp), color = text, fontSize = 22.sp)
                }
            }
            return@BoxWithConstraints
        }
        val detail = produceState<TmdbDetails?>(null, current.ref) {
            value = null
            value = (Catalog.details(current.ref) as? TmdbResult.Ok)?.value
        }.value
        val trailer = detail?.takeIf { it.ref == current.ref }?.trailerKey
        Box(Modifier.fillMaxWidth().height(height + 20.dp)) {
            if (items.size > 1) {
                for (offset in listOf(-1, 1)) {
                    val neighbor = nextHeroIndex(index, items.size, offset)
                    val behind = items[neighbor]
                    val alignment = if (offset < 0) Alignment.BottomStart else Alignment.BottomEnd
                    Box(Modifier.align(alignment).padding(bottom = 22.dp)
                        .width(peek + 70.dp).height(height * .83f)
                        .clip(shape).background(SurfaceColor).clickable { index = neighbor }) {
                        AsyncImage(TmdbImages.url(TmdbImages.HERO, behind.backdropPath ?: behind.posterPath), behind.title,
                            Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .24f)))
                    }
                }
            }
            Box(Modifier.align(Alignment.BottomCenter).padding(horizontal = peek).fillMaxWidth().height(height)
                .clip(shape).background(SurfaceColor)) {
                Box(Modifier.fillMaxSize().focusRequester(artworkFocus)
                    .focusProperties {
                        down = play
                        if (dots.size > 1) up = dots[index]
                    }.onFocusChanged {
                        artworkFocused = it.isFocused
                        if (it.isFocused) onFocused(artworkFocus)
                    }.onPreviewKeyEvent { event ->
                        when {
                            items.size < 2 || event.type != KeyEventType.KeyDown -> false
                            event.key == Key.DirectionLeft -> { index = nextHeroIndex(index, items.size, -1); true }
                            event.key == Key.DirectionRight -> { index = nextHeroIndex(index, items.size, 1); true }
                            else -> false
                        }
                    }.clickable { onOpen(current) }) {
                    Crossfade(current, animationSpec = tween(380), label = "Featured artwork") { title ->
                        AsyncImage(TmdbImages.url(TmdbImages.HERO, title.backdropPath ?: title.posterPath),
                            title.title, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    }
                }
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
                    0f to Color.Black.copy(alpha = .13f), .55f to Color.Transparent, 1f to Color.Black.copy(alpha = .72f)))
                    .border(2.dp, if (artworkFocused) Orange else Color.Transparent, shape))
                val chips = listOfNotNull(
                    detail?.takeIf { it.ref == current.ref }?.runtimeMinutes?.takeIf { it > 0 }?.let {
                        if (it >= 60) "${it / 60} h ${it % 60} min" else "$it min"
                    },
                    current.genreIds.firstNotNullOfOrNull { genres[it] },
                    if (current.ref.type == MediaType.TV) "Serie" else "Film",
                    current.year,
                    detail?.takeIf { it.ref == current.ref }?.certification?.takeIf { it.isNotBlank() },
                )
                Row(Modifier.align(Alignment.TopStart).padding(18.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    chips.forEach { chip ->
                        Text(chip, Modifier.clip(CircleShape).background(Color.Black.copy(alpha = .27f))
                            .padding(horizontal = 12.dp, vertical = 5.dp), color = text, fontSize = 12.sp, maxLines = 1)
                    }
                }
                Row(Modifier.align(Alignment.BottomStart).padding(start = 18.dp, end = 72.dp, bottom = 18.dp)
                    .focusRequester(play).focusProperties {
                        if (keepFocusInHero) {
                            up = artworkFocus
                            right = favorite
                        } else {
                            left = menu
                            up = categoryFocus
                        }
                    }.onFocusChanged {
                        actionFocused = it.isFocused
                        if (it.isFocused) {
                            onFocused(play)
                            if (!keepFocusInHero && listState != null) scope.launch { listState.animateScrollToItem(0) }
                        }
                    }.clip(actionShape).border(2.dp, if (actionFocused) Orange else Color.Transparent, actionShape)
                    .clickable {
                        if (trailer == null || runCatching {
                            uri.openUri("https://www.youtube.com/watch?v=$trailer")
                        }.isFailure) onOpen(current)
                    }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.size(44.dp).clip(CircleShape).background(Color.White.copy(alpha = .22f)),
                        contentAlignment = Alignment.Center) {
                        Icon(Icons.Outlined.PlayArrow, null, tint = text)
                    }
                    Column {
                        Text(current.title, color = text, fontSize = 15.sp, fontWeight = FontWeight.Medium,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(if (trailer != null) "Spill trailer" else "Mer info", color = text, fontSize = 13.sp)
                    }
                }
                val loved = current.ref.key in liked
                Box(Modifier.align(Alignment.BottomEnd).padding(18.dp).size(37.dp).clip(CircleShape)
                    .border(if (favoriteFocused) 2.dp else 1.dp,
                        if (favoriteFocused) Orange else text.copy(alpha = .75f), CircleShape).background(Color.Black.copy(alpha = .22f))
                    .focusRequester(favorite).focusProperties { up = artworkFocus; left = play }
                    .onFocusChanged {
                        favoriteFocused = it.isFocused
                        if (it.isFocused) onFocused(favorite)
                    }
                    .clickable(onClickLabel = if (loved) "Fjern like" else "Lik") { onLike(current) }, contentAlignment = Alignment.Center) {
                    Icon(if (loved) Icons.Outlined.Favorite else Icons.Outlined.FavoriteBorder, null,
                        Modifier.size(18.dp), tint = text)
                }
            }
            if (items.size > 1) Row(Modifier.align(Alignment.TopEnd),
                horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                items.indices.forEach { dot ->
                    var focused by remember { mutableStateOf(false) }
                    Box(Modifier.size(20.dp).clip(CircleShape)
                        .focusRequester(dots[dot]).focusProperties { down = artworkFocus }
                        .onFocusChanged { focused = it.isFocused }
                        .border(1.dp, if (focused) Orange else Color.Transparent, CircleShape)
                        .clickable(onClickLabel = "Vis tittel ${dot + 1}") { index = dot }, contentAlignment = Alignment.Center) {
                        Box(Modifier.size(if (dot == index) 7.dp else 5.dp)
                            .background(text.copy(alpha = if (dot == index) 1f else .28f), CircleShape))
                    }
                }
            }
        }
    }
}

/** The row of genre tiles under a hero. Opening one shows that genre. */
@Composable
internal fun GenreWheel(
    genres: List<WheelGenre>,
    menu: FocusRequester,
    onFocused: (FocusRequester) -> Unit,
    state: androidx.compose.foundation.lazy.LazyListState = androidx.compose.foundation.lazy.rememberLazyListState(),
    returnTo: Int? = null, // the genre just closed: focus goes back to its tile
    onReturned: () -> Unit = {},
    selectedGenre: Int? = null,
    onOpen: (WheelGenre) -> Unit,
) {
    if (genres.isEmpty()) return
    val shape = RoundedCornerShape(10.dp)
    // Typefaces are looked up once per wheel, not on every recomposition.
    val fonts = remember(genres) { genres.associate { it.id to genreLettering(it.id).let { l -> l to l.fontFamily() } } }
    LazyRow(state = state, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        itemsIndexed(genres, key = { _, g -> g.id }) { index, genre ->
            val target = remember { FocusRequester() }
            var focused by remember { mutableStateOf(false) }
            val selected = selectedGenre == genre.id
            if (genre.id == returnTo) LaunchedEffect(Unit) {
                withFrameNanos { }
                runCatching { target.requestFocus() }
                onReturned()
            }
            val (lettering, family) = fonts.getValue(genre.id)
            // Netflix-style: black 16:9 card, the name set in a typeface that fits the genre.
            Box(Modifier.width(184.dp).aspectRatio(16f / 9f).clip(shape)
                .background(if (selected) Color(0xFF142B27) else Color.Black)
                .border(if (focused || selected) 3.dp else 1.dp, when {
                    focused -> Orange
                    selected -> Color(0xFF8EE4B8)
                    else -> Color(0x30FFFFFF)
                }, shape)
                .focusRequester(target).focusProperties { if (index == 0) left = menu }
                .onFocusChanged { focused = it.isFocused; if (it.isFocused) onFocused(target) }
                .clickable(onClickLabel = "Åpne ${genre.name}") { onOpen(genre) },
                contentAlignment = Alignment.Center) {
                Text(if (lettering.upper) genre.name.uppercase() else genre.name, fontFamily = family,
                    fontSize = lettering.size.sp, letterSpacing = lettering.spacing.sp, maxLines = 2, lineHeight = (lettering.size + 3).sp,
                    color = if (selected) Color(0xFF8EE4B8) else Color.White,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 12.dp))
            }
        }
    }
}

/**
 * One genre opened from the wheel: its titles as poster rows. [types] is both
 * film and serie on Hot & New, one kind on Movies and TV.
 */
@Composable
internal fun GenreBrowse(
    genre: WheelGenre,
    types: List<MediaType>,
    menu: FocusRequester,
    entry: FocusRequester,
    onFocused: (FocusRequester) -> Unit,
    onBack: () -> Unit,
    onOpen: (TmdbTitle) -> Unit,
) {
    var rows by remember(genre, types) { mutableStateOf<List<Pair<String, List<TmdbTitle>>>?>(null) }
    val profiles = LocalProfiles.current
    LaunchedEffect(genre, types, profiles?.active) {
        rows = kotlinx.coroutines.coroutineScope {
            types.map { type ->
                val id = if (type == MediaType.TV && types.size > 1) tvGenreFor(genre.id) else genre.id
                (if (type == MediaType.MOVIE) t("Movies") else t("TV Shows")) to
                    async { titles(Catalog.browse(type, id, latest = false, profiles = profiles)) }
            }.map { (name, items) -> name to items.await() }
        }
    }
    androidx.activity.compose.BackHandler(onBack = onBack)
    val animeHero = rows.orEmpty().flatMap { it.second }.distinctBy { it.ref }.filter { it.backdropPath != null }.take(4)
    androidx.compose.foundation.lazy.LazyColumn(verticalArrangement = Arrangement.spacedBy(14.dp),
        contentPadding = PaddingValues(bottom = 28.dp)) {
        item("header") {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Pill(t("Back"), modifier = Modifier.focusRequester(entry).focusProperties { left = menu }
                    .onFocusChanged { if (it.isFocused) onFocused(entry) }, onClick = onBack)
                Text(genre.name, fontSize = 34.sp, fontWeight = FontWeight.ExtraBold)
            }
        }
        if (genre.id == AnimeGenre && animeHero.isNotEmpty()) item("anime-hero") {
            val categoryFocus = remember { FocusRequester() }
            HomeHeroCarousel(animeHero, emptyMap(), menu, null, onFocused, liked = emptySet(), onLike = {},
                categoryFocus = categoryFocus, onOpen = onOpen)
        }
        val loaded = rows
        if (loaded == null) item("loading") { Text(t("Loading %s …", genre.name), color = Color.LightGray) }
        else if (loaded.all { it.second.isEmpty() }) item("empty") { Text(t("No titles found."), color = Color.LightGray) }
        else loaded.filter { it.second.isNotEmpty() }.forEach { (name, items) ->
            items.chunked(7).forEachIndexed { i, batch ->
                item("$name-$i") {
                    ContentRow(if (i == 0 && types.size > 1) name else "", batch, menu, null,
                        { requester, _ -> onFocused(requester) }, portrait = true, open = onOpen)
                }
            }
        }
    }
    LaunchedEffect(genre) { withFrameNanos { }; runCatching { entry.requestFocus() } }
}
