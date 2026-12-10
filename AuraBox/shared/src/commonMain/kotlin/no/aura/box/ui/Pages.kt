package no.aura.box.ui

import no.aura.box.t
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.Tv
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import no.aura.box.*
import no.aura.box.resources.Res
import no.aura.box.resources.hero_football
import no.aura.os.v2.tmdb.MediaType
import no.aura.os.v2.tmdb.TitleRef
import no.aura.os.v2.tmdb.TmdbResult
import no.aura.os.v2.tmdb.TmdbTitle
import org.jetbrains.compose.resources.painterResource

/** A page body: one vertical list with the page gutter. */
@Composable
internal fun PageColumn(state: androidx.compose.foundation.lazy.LazyListState = androidx.compose.foundation.lazy.rememberLazyListState(), content: LazyListScope.() -> Unit) {
    LazyColumn(Modifier.fillMaxSize(), state = state, verticalArrangement = Arrangement.spacedBy(18.dp),
        contentPadding = PaddingValues(top = 4.dp, bottom = 32.dp), content = content)
}

@Composable
internal fun StatusText(text: String) = Text(text, color = Color.LightGray, fontSize = 15.sp)

// ---- Hjem ------------------------------------------------------------------------

@Composable
internal fun HomePage(
    catalog: Sections?, genres: Map<Int, String>, library: Library, onRetry: () -> Unit, open: (TmdbTitle) -> Unit,
    selectedGenre: Int = 0, categoryScroll: androidx.compose.foundation.lazy.LazyListState,
    selectGenre: (Int) -> Unit, myServices: MyServices, layout: HomeLayout,
    ampDesign: AuraAmpWidgetDesign, openCollection: ((String) -> Boolean)? = null,
    auraAmp: no.aura.box.AuraAmpCompanion? = null, ampPlayback: no.aura.box.AuraAmpWidgetState? = null,
) {
    val allMovies = titles(catalog?.movies)
    val allSeries = titles(catalog?.series)
    val list = androidx.compose.foundation.lazy.rememberLazyListState()
    val platform = LocalPlatform.current
    val extensions = platform.extensions
    val favorites = remember(platform.store) { no.aura.box.HomeFavorites(platform.store) }
    val apps = platform.homeApps
    var editApps by remember { mutableStateOf(false) }
    if (editApps && apps != null) no.aura.box.HomeAppPicker(apps, favorites.ids, "Favorite apps", favorites::save) { editApps = false }
    val desktop = platform.device == Device.DESKTOP
    val discovery = rememberHomeDiscovery(LocalProfileSettingsAccess.current, library.liked, discoveryHistory(platform.store))
    val watchlist by produceState(emptyList<TmdbTitle>(), library.saved, desktop) {
        value = if (desktop) coroutineScope {
            library.saved.mapNotNull(TitleRef::parse).reversed().take(12).chunked(4).flatMap { batch ->
                batch.map { ref -> async { (Catalog.details(ref) as? TmdbResult.Ok)?.value?.posterTitle() } }
                    .mapNotNull { it.await() }
            }
        } else emptyList()
    }
    val rows = no.aura.box.sharedHomeRows(platform, !desktop && auraAmp != null)
    val homeGenres = genreWheel(genres.filterKeys { it < 10759 || it == 10770 }, MediaType.MOVIE, LocalAnimeEnabled.current)
    val activeGenre = homeGenres.firstOrNull { it.id == selectedGenre }
    val types = listOf(MediaType.MOVIE, MediaType.TV)
    var genreRows by remember(activeGenre?.id, I18n.language) { mutableStateOf<List<Pair<String, List<TmdbTitle>>>?>(null) }
    LaunchedEffect(activeGenre?.id, I18n.language) {
        if (activeGenre != null) genreRows = loadGenreRows(activeGenre.id, types)
    }
    val genreTitles = remember(genreRows) { genreRows.orEmpty().flatMap { it.second } }
    val animeKeys = remember(genreTitles) { genreTitles.mapTo(HashSet()) { it.ref.key } }
    fun matchesGenre(title: TmdbTitle, genreId: Int): Boolean = when {
        genreId == AnimeGenre -> title.ref.key in animeKeys
        title.ref.type == MediaType.TV -> tvGenreFor(genreId) in title.genreIds
        else -> genreId in title.genreIds
    }
    val firstMovies = activeGenre?.let { genre -> allMovies.filter { matchesGenre(it, genre.id) } }.orEmpty()
    val firstSeries = activeGenre?.let { genre -> allSeries.filter { matchesGenre(it, genre.id) } }.orEmpty()
    val fetchMore = activeGenre != null && catalog != null &&
        (firstMovies.size < 5 || firstSeries.size < 5)
    var extraTrending by remember(activeGenre?.id, I18n.language, catalog) { mutableStateOf<List<Sections>?>(null) }
    LaunchedEffect(activeGenre?.id, I18n.language, catalog, fetchMore) {
        if (fetchMore) extraTrending = coroutineScope {
            (2..4).map { page -> async { Catalog.load(page) } }.map { it.await() }
        }
    }
    val trendMovies = firstMovies + extraTrending.orEmpty().flatMap { sections ->
        titles(sections.movies).filter { activeGenre != null && matchesGenre(it, activeGenre.id) }
    }
    val trendSeries = firstSeries + extraTrending.orEmpty().flatMap { sections ->
        titles(sections.series).filter { activeGenre != null && matchesGenre(it, activeGenre.id) }
    }
    val serviceMatches = rememberServiceMatches(myServices, if (activeGenre == null) allMovies + allSeries else trendMovies + trendSeries + genreTitles)
    val movies = serviceMatches.filter(allMovies)
    val series = serviceMatches.filter(allSeries)
    val heroes = remember(movies, series) { homeHeroItems(movies, series) }
    val popular = remember(movies, series, heroes) { mostViewed(movies, series, skip = heroes) }
    val matchedMovies = serviceMatches.filter(trendMovies)
    val matchedSeries = serviceMatches.filter(trendSeries)
    val matchedGenre = serviceMatches.filter(genreTitles)
    val trending = mostViewed(matchedMovies, matchedSeries, skip = emptyList())
    val featured = if (activeGenre == null) heroes else remember(matchedMovies, matchedSeries, matchedGenre) {
        homeHeroItems(matchedMovies, matchedSeries).ifEmpty {
            homeHeroItems(matchedGenre.filter { it.ref.type == MediaType.MOVIE }, matchedGenre.filter { it.ref.type == MediaType.TV })
        }
    }
    val arrangedRows = remember(layout, rows) { layout.arranged(rows).filter { layout.isShown(it) } }
    val musicAtTop = !desktop && auraAmp != null && arrangedRows.firstOrNull() == no.aura.box.HomeRow.Music
    PageColumn(list) {
        if (musicAtTop) item("auraamp-top") {
            no.aura.box.AuraAmpHomeWidget(auraAmp!!, ampPlayback)
        }
        if (featured.isNotEmpty() || activeGenre != null) item("hero") {
            HomeHeroCarousel(
                featured, genres, library.liked, { library.toggleLiked(it.ref.key) }, open,
                compact = activeGenre != null, animateHeight = true,
                emptyLabel = activeGenre?.name,
            )
        }
        if (desktop && auraAmp != null && ampPlayback != null) item("auraamp-companion") {
            when (ampDesign) {
                AuraAmpWidgetDesign.Widescreen -> AuraAmpHomeWidget(auraAmp, ampPlayback)
                AuraAmpWidgetDesign.InfoCards -> AuraAmpInfoCards(auraAmp, ampPlayback)
            }
        }
        if (homeGenres.isNotEmpty()) item("genres") {
            HomeCategories(listOf(WheelGenre(0, t("Trending"))) + homeGenres, activeGenre?.id ?: 0,
                state = categoryScroll) { selectGenre(it.id) }
        }
        item("my-services") { MyServicesControls(myServices) }
        if (activeGenre != null) {
            item("genre-trending") {
                if (trending.isNotEmpty()) HomePosters(trending, open, t("Trending"))
                else Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(t("Trending"), fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                    StatusText(if (serviceMatches.loading || catalog == null || fetchMore && extraTrending == null || genreRows == null && activeGenre.id == AnimeGenre)
                        t("Loading …") else t("No titles found."))
                }
            }
            val rows = genreRows
            val relevant = rows.orEmpty().map { (label, items) -> label to serviceMatches.filter(items) }.filter { it.second.isNotEmpty() }
            if (rows == null || serviceMatches.loading) item("genre-loading") { StatusText(t("Loading %s …", activeGenre.name)) }
            else if (relevant.isEmpty()) item("genre-empty") { StatusText(t("No titles found.")) }
            else relevant.forEach { (name, items) ->
                item("genre-$name") { HomePosters(items, open, name) }
            }
            return@PageColumn
        }
        if (watchlist.isNotEmpty()) item("my-list") { HomePosters(watchlist, open, t("My List")) }
        for (row in arrangedRows) {
            if (row == no.aura.box.HomeRow.Music && musicAtTop) continue
            val items = when (row) {
                no.aura.box.HomeRow.Trending -> popular
                no.aura.box.HomeRow.Movies -> movies
                no.aura.box.HomeRow.Series -> series
                no.aura.box.HomeRow.Family -> (movies + series).filter { 10751 in it.genreIds || 10762 in it.genreIds }
                no.aura.box.HomeRow.Animation -> (movies + series).filter { 16 in it.genreIds }
                else -> emptyList()
            }
            when (row) {
                no.aura.box.HomeRow.Apps -> if (apps != null) item(row.name) { no.aura.box.HomeAppsRow(apps, favorites) { editApps = true } }
                no.aura.box.HomeRow.Continue -> if (extensions != null) item(row.name) { extensions.ContinueRow(open = open) }
                no.aura.box.HomeRow.Music -> if (auraAmp != null) item(row.name) { no.aura.box.AuraAmpHomeWidget(auraAmp, ampPlayback) }
                no.aura.box.HomeRow.Trending -> if (items.isNotEmpty()) item(row.name) { HomePosters(items, open, t(row.label)) }
                else -> if (items.isNotEmpty()) item(row.name) { ContentRow(t(row.label), items, portrait = desktop, open = open) }
            }
        }
        discoveryRows(discovery, openCollection = openCollection, open = open)
        val failure = (catalog?.movies as? TmdbResult.Failure) ?: (catalog?.series as? TmdbResult.Failure)
        if (failure != null || heroes.isEmpty() && popular.isEmpty()) item("status") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                StatusText(failure?.error?.message() ?: if (catalog == null) t("Loading titles from TMDB …") else t("No titles found."))
                if (catalog != null) Pill(t("Try again"), onClick = onRetry)
            }
        }
    }
}

// ---- Populært og nytt, Filmer, TV-serier -------------------------------------------

private class Rows(val hero: TmdbTitle?, val rows: List<Pair<String, List<TmdbTitle>>>)

@Composable
internal fun PopularPage(genres: Map<Int, String>, library: Library, open: (TmdbTitle) -> Unit) {
    var data by remember(I18n.language) { mutableStateOf<Rows?>(null) }
    var selectedGenre by remember { mutableIntStateOf(0) }
    var sortMode by remember { mutableIntStateOf(0) }
    val categoryScroll = androidx.compose.foundation.lazy.rememberLazyListState()
    LaunchedEffect(I18n.language) {
        data = coroutineScope {
            val pm = async { titles(Catalog.browse(MediaType.MOVIE, null, false)) }
            val pt = async { titles(Catalog.browse(MediaType.TV, null, false)) }
            val lm = async { titles(Catalog.browse(MediaType.MOVIE, null, true)) }
            val lt = async { titles(Catalog.browse(MediaType.TV, null, true)) }
            val movies = pm.await()
            Rows(movies.firstOrNull { it.backdropPath != null }, listOf(
                t("Popular movies") to movies, t("Popular series") to pt.await(), t("New movies") to lm.await(), t("New series") to lt.await()))
        }
    }
    val animeEnabled = LocalAnimeEnabled.current
    val choices = genreWheel(genres.filterKeys { it < 10759 || it == 10770 }, MediaType.MOVIE, animeEnabled)
    val activeGenre = choices.firstOrNull { it.id == selectedGenre }
    var genreRows by remember(activeGenre?.id, I18n.language) { mutableStateOf<List<Pair<String, List<TmdbTitle>>>?>(null) }
    LaunchedEffect(activeGenre?.id, I18n.language) {
        if (activeGenre != null) genreRows = loadGenreRows(activeGenre.id, listOf(MediaType.MOVIE, MediaType.TV))
    }
    val rows = data
    val baseRows = if (activeGenre == null) rows?.rows else genreRows
    val filteredRows = remember(baseRows, sortMode) {
        baseRows?.filterIndexed { idx, _ ->
            when (sortMode) {
                1 -> if (activeGenre == null) idx == 0 || idx == 1 else idx % 2 == 0
                2 -> if (activeGenre == null) idx == 2 || idx == 3 else idx % 2 == 1
                else -> true
            }
        }
    }
    PageColumn {
        val heroSource = if (activeGenre == null) {
            listOfNotNull(rows?.hero) + rows?.rows.orEmpty().flatMap { it.second }
        } else {
            genreRows.orEmpty().flatMap { it.second }.ifEmpty {
                listOfNotNull(rows?.hero) + rows?.rows.orEmpty().flatMap { it.second }
            }
        }
        val featured = heroSource.filter { it.backdropPath != null }.distinctBy { it.ref.key }.take(4)
        if (featured.isNotEmpty()) item("featured") {
            HomeHeroCarousel(featured, genres, library.liked, { library.toggleLiked(it.ref.key) }, open,
                compact = activeGenre != null, animateHeight = true)
        }
        if (choices.isNotEmpty()) item("genres") {
            HomeCategories(
                listOf(WheelGenre(0, t("All"))) + choices,
                selectedGenre = activeGenre?.id ?: 0,
                state = categoryScroll,
            ) { selectedGenre = it.id }
        }
        item("sort-tabs") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterButton(t("All"), sortMode == 0) { sortMode = 0 }
                FilterButton(t("Trending"), sortMode == 1) { sortMode = 1 }
                FilterButton(t("New today"), sortMode == 2) { sortMode = 2 }
            }
        }
        if (filteredRows == null) item("loading") {
            StatusText(if (activeGenre != null) t("Loading %s …", activeGenre.name) else t("Loading …"))
        } else if (filteredRows.all { it.second.isEmpty() }) {
            item("empty") { StatusText(t("No titles found.")) }
        } else filteredRows.forEach { (label, titles) ->
            if (titles.isNotEmpty()) item("row-$selectedGenre-$sortMode-$label") { HomePosters(titles, open, label) }
        }
    }
}

@Composable
internal fun ComingSoonPage(genres: Map<Int, String>, library: Library, open: (TmdbTitle) -> Unit) {
    var calendar by remember { mutableStateOf(false) }
    var filter by remember { mutableStateOf<MediaType?>(null) }
    var data by remember { mutableStateOf<Sections?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    LaunchedEffect(I18n.language, retry) { data = Catalog.upcoming() }
    val result = data
    val day = today()
    val movies = titles(result?.movies).filter { it.date?.let { date -> date > day } == true }
    val shows = titles(result?.series).filter { it.date?.let { date -> date > day } == true }
    fun featured(items: List<TmdbTitle>) = items.filter { it.backdropPath != null || it.posterPath != null }
    val movieHeroes = featured(movies)
    val showHeroes = featured(shows)
    val hero = when (filter) {
        MediaType.MOVIE -> movieHeroes.take(4)
        MediaType.TV -> showHeroes.take(4)
        null -> (0..1).flatMap { i -> listOfNotNull(movieHeroes.getOrNull(i), showHeroes.getOrNull(i)) }
    }
    val visible = when (filter) {
        MediaType.MOVIE -> movies
        MediaType.TV -> shows
        null -> (movies + shows).sortedBy { it.date }
    }
    val extensions = LocalPlatform.current.extensions
    val saved = library.saved + extensions?.importedWatchlist.orEmpty() +
        extensions?.localSharedWatchlist(no.aura.box.LocalAuraRemoteProfile.current).orEmpty()
    PageColumn {
        if (!calendar && hero.isNotEmpty()) item("coming-soon-hero") {
            HomeHeroCarousel(hero, genres, library.liked, { library.toggleLiked(it.ref.key) }, open, showReleaseDate = true)
        }
        item("release-filter") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterButton(t("All"), !calendar && filter == null) { calendar = false; filter = null }
                FilterButton(t("Movies"), !calendar && filter == MediaType.MOVIE) { calendar = false; filter = MediaType.MOVIE }
                FilterButton(t("TV Shows"), !calendar && filter == MediaType.TV) { calendar = false; filter = MediaType.TV }
                FilterButton(t("Release calendar"), calendar) { calendar = true }
            }
        }
        if (calendar) {
            item("release-calendar") { WatchlistReleaseCalendar(saved, open = open) }
            return@PageColumn
        }
        if (result == null) item("loading") { StatusText(t("Loading …")) }
        else if (visible.isEmpty()) {
            val failures = when (filter) {
                MediaType.MOVIE -> listOfNotNull(result.movies as? TmdbResult.Failure)
                MediaType.TV -> listOfNotNull(result.series as? TmdbResult.Failure)
                null -> listOfNotNull(result.movies as? TmdbResult.Failure, result.series as? TmdbResult.Failure)
            }
            item("empty") {
                if (failures.isEmpty()) StatusText(t("No upcoming releases"))
                else Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatusText(failures.first().error.message())
                    Pill(t("Retry")) { data = null; retry++ }
                }
            }
        } else {
            if (filter != MediaType.TV && movies.isNotEmpty()) item("upcoming-movies") {
                HomePosters(movies.sortedBy { it.date }, open, t("Movies"))
            }
            if (filter != MediaType.MOVIE && shows.isNotEmpty()) item("upcoming-shows") {
                HomePosters(shows.sortedBy { it.date }, open, t("TV Shows"))
            }
        }
    }
}

@Composable
internal fun MediaPage(type: MediaType, genres: Map<Int, String>, library: Library, open: (TmdbTitle) -> Unit) {
    var data by remember(type, I18n.language) { mutableStateOf<Rows?>(null) }
    var typeGenres by remember(type, I18n.language) { mutableStateOf<Map<Int, String>>(emptyMap()) }
    var selectedGenre by remember(type) { mutableIntStateOf(0) }
    var sortMode by remember(type) { mutableIntStateOf(0) }
    val categoryScroll = androidx.compose.foundation.lazy.rememberLazyListState()
    LaunchedEffect(type, I18n.language) { typeGenres = Catalog.genres(type) }
    LaunchedEffect(type, I18n.language) {
        val shelves = if (type == MediaType.MOVIE) listOf(t("Comedy") to 35, t("Documentaries") to 99, t("Western") to 37, t("Gangster") to 80)
        else listOf(t("Comedy") to 35, t("Documentaries") to 99, t("Crime") to 80, t("Drama") to 18)
        data = coroutineScope {
            val recommended = async { titles(Catalog.browse(type, null, false)) }
            val latest = async { titles(Catalog.browse(type, null, true)) }
            val genreRows = shelves.map { (name, id) -> name to async { titles(Catalog.browse(type, id, false)) } }
            val primary = recommended.await()
            Rows(primary.firstOrNull { it.backdropPath != null },
                listOf(t("Recommended for you") to primary.drop(1), t("New today") to latest.await()) + genreRows.map { (n, d) -> n to d.await() })
        }
    }
    val wheel = genreWheel(typeGenres, type, LocalAnimeEnabled.current)
    val activeGenre = wheel.firstOrNull { it.id == selectedGenre }
    var activeGenreRows by remember(type, activeGenre?.id, I18n.language) { mutableStateOf<List<Pair<String, List<TmdbTitle>>>?>(null) }
    LaunchedEffect(type, activeGenre?.id, I18n.language) {
        if (activeGenre != null) activeGenreRows = loadGenreRows(activeGenre.id, listOf(type))
    }
    val rows = data
    val baseRows = if (activeGenre == null) rows?.rows else activeGenreRows
    val filteredRows = remember(baseRows, sortMode, activeGenre?.id) {
        baseRows?.filterIndexed { idx, _ ->
            when (sortMode) {
                1 -> if (activeGenre == null) idx != 1 else idx == 0
                2 -> idx == 1
                else -> true
            }
        }
    }
    PageColumn {
        val heroSource = if (activeGenre == null) {
            listOfNotNull(rows?.hero) + rows?.rows.orEmpty().flatMap { it.second }
        } else {
            activeGenreRows.orEmpty().flatMap { it.second }.ifEmpty {
                listOfNotNull(rows?.hero) + rows?.rows.orEmpty().flatMap { it.second }
            }
        }
        val featured = heroSource.filter { it.backdropPath != null }.distinctBy { it.ref.key }.take(4)
        if (featured.isNotEmpty()) item("featured") {
            HomeHeroCarousel(featured, genres, library.liked, { library.toggleLiked(it.ref.key) }, open,
                compact = activeGenre != null, animateHeight = true)
        }
        if (wheel.isNotEmpty()) item("categories") {
            HomeCategories(
                listOf(WheelGenre(0, t("Trending"))) + wheel,
                selectedGenre = activeGenre?.id ?: 0,
                state = categoryScroll,
            ) { selectedGenre = it.id }
        }
        item("sort-tabs") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterButton(t("All"), sortMode == 0) { sortMode = 0 }
                FilterButton(t("Trending"), sortMode == 1) { sortMode = 1 }
                FilterButton(t("New today"), sortMode == 2) { sortMode = 2 }
            }
        }
        if (filteredRows == null) item("loading") {
            StatusText(when {
                !Catalog.configured -> no.aura.os.v2.tmdb.TmdbError.NOT_CONFIGURED.message()
                activeGenre != null -> t("Loading %s …", activeGenre.name)
                else -> t("Loading …")
            })
        } else if (filteredRows.all { it.second.isEmpty() }) {
            item("empty") { StatusText(t("No titles found.")) }
        } else filteredRows.forEach { (name, titles) ->
            if (titles.isNotEmpty()) item("media-$selectedGenre-$sortMode-$name") { HomePosters(titles, open, name) }
        }
    }
}

@Composable
private fun LibraryLayout(data: Rows?, label: String, genres: Map<Int, String>, wheel: List<WheelGenre>, open: (TmdbTitle) -> Unit, openGenre: (WheelGenre) -> Unit) {
    val list = androidx.compose.foundation.lazy.rememberLazyListState()
    LaunchedEffect(data != null, wheel.isNotEmpty()) { list.scrollToItem(0) }
    PageColumn(list) {
        item("hero") { PageHero(data?.hero, label, genres, open) }
        item("genres") { GenreWheel(wheel, onOpen = openGenre) }
        if (data == null) item("loading") { StatusText(if (Catalog.configured) t("Loading …") else no.aura.os.v2.tmdb.TmdbError.NOT_CONFIGURED.message()) }
        else data.rows.forEach { (name, items) -> if (items.isNotEmpty()) item(name) { ContentRow(name, items, portrait = true, open = open) } }
    }
}

// ---- Min liste og Likte ------------------------------------------------------------

@Composable
internal fun SavedPage(title: String, keys: Set<String>, empty: String, genres: Map<Int, String>, library: Library,
    open: (TmdbTitle) -> Unit, watchlist: Boolean = false, sync: (() -> Unit)? = null) {
    val extensions = LocalPlatform.current.extensions
    var items by remember(keys) { mutableStateOf<List<TmdbTitle>?>(null) }
    LaunchedEffect(keys) {
        items = coroutineScope {
            keys.mapNotNull(TitleRef::parse).map { ref -> async { (Catalog.details(ref) as? TmdbResult.Ok)?.value?.asTitle() } }
                .mapNotNull { it.await() }
        }
    }
    PageColumn {
        if (sync != null) item("sync") { Pill(t("Sync now"), onClick = sync) }
        val loaded = items
        val featured = loaded.orEmpty().filter { it.backdropPath != null }.take(4)
        if (!watchlist && featured.isNotEmpty()) item("featured") {
            HomeHeroCarousel(featured, genres, library.liked, { library.toggleLiked(it.ref.key) }, open)
        }
        when {
            keys.isEmpty() -> item("empty") { SectionTitle(title); StatusText(empty) }
            loaded == null -> item("loading") { SectionTitle(title); StatusText(t("Loading …")) }
            loaded.isEmpty() -> item("empty") { SectionTitle(title); StatusText(t("No titles found.")) }
            watchlist -> {
                val (movies, series) = loaded.partition { it.ref.type == MediaType.MOVIE }
                item("mixed") { HomePosters(no.aura.box.mixedWatchlist(movies, series), open, title) }
                movies.chunked(25).forEachIndexed { index, batch ->
                    item("movies-$index") { HomePosters(batch, open, if (index == 0) t("Movies") else "") }
                }
                series.chunked(25).forEachIndexed { index, batch ->
                    item("series-$index") { HomePosters(batch, open, if (index == 0) t("TV Shows") else "") }
                }
            }
            else -> loaded.chunked(12).forEachIndexed { index, batch ->
                item(index) { HomePosters(batch, open, if (index == 0) title else "") }
            }
        }
        if (watchlist && extensions != null) item("continue-watching") {
            extensions.ContinueRow(portrait = true, open = open)
        }
    }
}

// ---- Søk -------------------------------------------------------------------------

@Composable
internal fun SearchPage(query: String, onQuery: (String) -> Unit, open: (TmdbTitle) -> Unit, myServices: MyServices) {
    val term = query.trim()
    var results by remember(term) { mutableStateOf<Sections?>(null) }
    LaunchedEffect(term) {
        if (term.length >= 2) { delay(350); results = Catalog.search(term) }
    }
    val allMovies = titles(results?.movies)
    val allSeries = titles(results?.series)
    val matches = rememberServiceMatches(myServices, allMovies + allSeries)
    PageColumn {
        item("my-services") { MyServicesControls(myServices) }
        val movies = matches.filter(allMovies)
        val series = matches.filter(allSeries)
        if (movies.isNotEmpty()) item("movies") { ContentRow(t("Movies"), movies, portrait = true, open = open) }
        if (series.isNotEmpty()) item("series") { ContentRow(t("Series"), series, portrait = true, open = open) }
        if (movies.isEmpty() && series.isEmpty() && term.length >= 2) item("status") {
            val failure = (results?.movies as? TmdbResult.Failure) ?: (results?.series as? TmdbResult.Failure)
            StatusText(failure?.error?.message() ?: if (results == null || matches.loading) t("Searching …") else t("No results."))
        }
    }
}

// ---- Sport -----------------------------------------------------------------------

@Composable
internal fun SportsPage(sports: Sports, openSettings: () -> Unit) {
    var selectedLeague by remember { mutableStateOf<Long?>(null) }
    var matchDetails by remember { mutableStateOf<Long?>(null) }
    var now by remember { mutableLongStateOf(kotlin.time.Clock.System.now().epochSeconds) }
    LaunchedEffect(sports.configured, sports.providerRevision, sports.euro.configured) {
        while (sports.configured) {
            sports.refresh()
            now = kotlin.time.Clock.System.now().epochSeconds
            delay(60_000)
        }
    }
    val matches = sports.matches.orEmpty()
    val visible = matches.filter(sports::included)
    val leagues = (preferredSportApiLeagues + FootballFavourite(EuroLeagueId, "UEFA EURO", null) +
        sports.providerLeagues.orEmpty() + visible.map { FootballFavourite(it.leagueId, it.league, null) })
        .distinctBy { it.id }.filter { it.id in sports.selectedSportApiLeagues }
    val league = selectedLeague?.takeIf { id -> leagues.any { it.id == id } }
    val featured = featuredFootballMatches(visible, sports.favoriteTeams.mapTo(HashSet()) { it.id }, now)
    val shown = visible.filter { league == null || it.leagueId == league }
    PageColumn {
        if (featured.isNotEmpty()) item("featured") {
            SportFeatured(sports, featured, { matchDetails = it.id })
        }
        if (leagues.isNotEmpty()) item("leagues") {
            androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item("all") { FilterButton(t("All leagues"), league == null, selectedColor = Color(0xFFF9F8FF)) { selectedLeague = null } }
                items(leagues, key = { it.id }) { option ->
                    FilterButton(option.name, option.id == league, selectedColor = Color(0xFFF9F8FF)) { selectedLeague = option.id }
                }
            }
        }
        if (!sports.configured) item("setup") {
            StatusText(t("Add a SportAPI key in Settings to show football fixtures."))
            Pill(t("Open settings"), onClick = openSettings)
        } else if (shown.isEmpty()) item("status") {
            StatusText(when {
                sports.failed -> t("Could not load football fixtures. Check the API key in Settings.")
                sports.matches == null -> t("Loading matches …")
                else -> "Ingen kamper her akkurat nå."
            })
        }
        val groups = listOf(
            t("Live") to shown.filter { it.live }.sortedBy { it.startsAtEpochSeconds },
            t("Upcoming") to shown.filter { it.upcoming && it.startsAtEpochSeconds >= now }.sortedBy { it.startsAtEpochSeconds },
            t("Results") to shown.filter { it.finished }.sortedByDescending { it.startsAtEpochSeconds },
        )
        groups.forEachIndexed { index, (title, games) ->
            if (games.isNotEmpty()) item("games-$index") {
                Shelf(title) {
                    items(games, key = { it.id }) { match ->
                        MatchCard(match, Modifier.width(280.dp), sports) { matchDetails = match.id }
                    }
                }
            }
        }
    }
    matches.firstOrNull { it.id == matchDetails }?.let { match ->
        FootballDetails(sports, match) { matchDetails = null }
    }
}

@Composable
internal fun FootballDetails(sports: Sports, match: FootballMatch, onClose: () -> Unit) {
    var events by remember(match.source, match.id) { mutableStateOf<List<FootballEvent>?>(null) }
    var eventsChecked by remember(match.source, match.id) { mutableStateOf(false) }
    LaunchedEffect(match.source, match.id, match.live, match.finished, sports.providerRevision) {
        if (match.source != FootballSource.SportApi || (!match.live && !match.finished)) return@LaunchedEffect
        do {
            val updated = sports.events(match)
            if (updated != null) events = updated
            eventsChecked = true
            if (match.live) delay(120_000)
        } while (match.live)
    }
    AlertDialog(onDismissRequest = onClose, title = { Text("${match.home} – ${match.away}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${match.league} · ${match.status}")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterButton(t("Match alerts"), sports.matchAlerts(match.id)) { sports.toggleMatchAlerts(match.id) }
                    FilterButton(t("League alerts"), sports.leagueAlerts(match.leagueId)) { sports.toggleLeagueAlerts(match.leagueId) }
                }
                if (match.score != "–") Text(match.score, fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
                when (match.source) {
                    FootballSource.Euro -> StatusText(t("Match events are unavailable for this competition."))
                    FootballSource.SportApi -> {
                        val current = events
                        if (!current.isNullOrEmpty()) {
                            LazyColumn(Modifier.heightIn(max = 330.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(current) { event -> FootballEventRow(match, event) }
                            }
                        } else StatusText(when {
                            !match.live && !match.finished -> t("Match events will appear after kickoff.")
                            !eventsChecked -> t("Loading match events …")
                            current == null -> t("Could not load match events.")
                            else -> t("No match events reported yet.")
                        })
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text(t("Close")) } })
}

@Composable
private fun FootballEventRow(match: FootballMatch, event: FootballEvent) {
    val team = when (event.teamSide) {
        "home" -> match.home
        "away" -> match.away
        else -> ""
    }
    val label = when (event.kind) {
        "goal" -> t("Goal")
        "own_goal" -> t("Own goal")
        "penalty" -> t("Penalty")
        "assist" -> t("Assist")
        "yellow_card" -> t("Yellow card")
        "red_card" -> t("Red card")
        "substitution" -> t("Substitution")
        else -> event.kind.replace('_', ' ').replaceFirstChar { it.uppercase() }
    }
    val info = event.info?.takeUnless { it.equals(event.kind.replace('_', ' '), ignoreCase = true) }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(event.minute, Modifier.width(48.dp), color = Orange, fontWeight = FontWeight.SemiBold)
        Column {
            Text(listOf(label, event.player).filter(String::isNotBlank).joinToString(" · "), fontWeight = FontWeight.Medium)
            val caption = listOfNotNull(team.takeIf(String::isNotBlank), info).joinToString(" · ")
            if (caption.isNotBlank()) Text(caption, color = Muted, fontSize = 13.sp)
        }
    }
}

@Composable
private fun SportFeatured(sports: Sports, matches: List<FootballMatch>, onOpen: (FootballMatch) -> Unit) {
    var selected by remember(matches.first().id) { mutableLongStateOf(matches.first().id) }
    val index = matches.indexOfFirst { it.id == selected }.coerceAtLeast(0)
    val current = matches[index]
    val (interaction, focused) = rememberHighlight()
    val shape = RoundedCornerShape(22.dp)
    BoxWithConstraints(Modifier.fillMaxWidth().heroNavigation(matches.size) { step ->
        selected = matches[nextHeroIndex(index, matches.size, step)].id
    }) {
        val peek = if (matches.size > 1) maxWidth * .17f else 0.dp
        val height = (maxWidth - peek) * (9f / 16f)
        Box(Modifier.fillMaxWidth().height(height + if (matches.size > 1) 20.dp else 0.dp)) {
            for (offset in minOf(2, matches.lastIndex) downTo 1) {
                val behind = matches[nextHeroIndex(index, matches.size, offset)]
                val inset = if (offset == 1 && matches.size > 2) peek * .48f else 0.dp
                Box(Modifier.align(Alignment.BottomEnd).padding(end = inset, bottom = 18.dp)
                    .width(peek + 60.dp).height(height * if (offset == 1) .85f else .75f)
                    .clip(shape).background(if (offset == 1) SurfaceColor else Night)
                    .clickable(onClickLabel = "${behind.home} – ${behind.away}") { selected = behind.id }) {
                    TeamCrest(behind.homeLogo ?: behind.awayLogo, behind.homeCode,
                        Modifier.align(Alignment.CenterEnd).padding(end = 10.dp).width(peek * .45f).aspectRatio(1f))
                }
            }
            Box(Modifier.align(Alignment.BottomStart).padding(end = peek).fillMaxWidth().height(height).clip(shape)
                .border(2.dp, if (focused) Orange else Color.Transparent, shape)
                .clickable(interactionSource = interaction, indication = LocalIndication.current,
                    onClickLabel = t("Match commentary")) { onOpen(current) }) {
                Image(painterResource(Res.drawable.hero_football), null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
                Box(Modifier.matchParentSize().background(Brush.verticalGradient(listOf(
                    Color(0x99132139), Color(0xA0091421), Color(0x5A061B0A)))))
                androidx.compose.animation.Crossfade(current, modifier = Modifier.fillMaxSize(),
                    label = "Football fixture") { match -> FixtureHero(match, sports) }
            }
            if (matches.size > 1) Row(Modifier.align(Alignment.TopEnd), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                matches.forEachIndexed { dot, match ->
                    Box(Modifier.size(20.dp).clip(CircleShape).clickable(onClickLabel = "${match.home} – ${match.away}") {
                        selected = match.id
                    }, contentAlignment = Alignment.Center) {
                        Box(Modifier.size(if (dot == index) 7.dp else 5.dp)
                            .background(Color.White.copy(alpha = if (dot == index) 1f else .36f), CircleShape))
                    }
                }
            }
        }
    }
}

@Composable
internal fun MatchCard(match: FootballMatch, modifier: Modifier, sports: Sports? = null, onClick: (() -> Unit)? = null) {
    val (source, lit) = rememberHighlight()
    val shape = RoundedCornerShape(15.dp)
    Box(modifier.aspectRatio(16f / 9f).clip(shape)
        .then(if (onClick != null) Modifier.hoverable(source).clickable(interactionSource = source,
            indication = LocalIndication.current, onClickLabel = t("Match commentary"), onClick = onClick) else Modifier)) {
        FixtureHeader(match, compact = true, modifier = Modifier.fillMaxSize(), sports = sports,
            outline = if (lit && onClick != null) Orange else Color(0xFF34383E))
    }
}

private val kitColors = mapOf(
    "arsenal" to 0xFFE83137, "liverpool" to 0xFFD71939, "manchester united" to 0xFFE3353A,
    "manchester city" to 0xFF7CC5EA, "chelsea" to 0xFF3976E4, "tottenham hotspur" to 0xFFE9ECF2,
    "newcastle united" to 0xFFBCC4D1, "aston villa" to 0xFFA14972, "everton" to 0xFF4576D6,
    "real madrid" to 0xFFF2EEE7, "barcelona" to 0xFFB83C68, "bayern munich" to 0xFFD92336,
    "borussia dortmund" to 0xFFFFD71B, "juventus" to 0xFFE5E5E5, "inter milan" to 0xFF4479D4,
    "ac milan" to 0xFFE83940, "paris saint-germain" to 0xFF5677BE,
    "argentina" to 0xFF8DD1EC, "brazil" to 0xFFFFD720, "brasil" to 0xFFFFD720,
    "norway" to 0xFFF04954, "rosenborg" to 0xFFEAEAEA, "bodø/glimt" to 0xFFF7D33D,
)

@Composable
private fun FixtureHero(match: FootballMatch, sports: Sports) {
    val events by produceState<List<FootballEvent>>(emptyList(), sports, match.id, match.live, match.finished) {
        value = emptyList()
        if (match.live || match.finished) do {
            sports.events(match)?.let { value = it }
            if (match.live) delay(120_000)
        } while (match.live)
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val compact = maxWidth < 530.dp
        val gap = if (compact) 5.dp else 12.dp
        Column(Modifier.fillMaxSize().padding(horizontal = if (compact) 8.dp else 22.dp, vertical = gap),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(gap)) {
            FixtureHeader(match, compact, Modifier.weight(.52f).fillMaxWidth(.95f), sports)
            Row(Modifier.weight(.15f).fillMaxWidth().background(Color(0xF51C1F23), RoundedCornerShape(36.dp))
                .padding(horizontal = if (compact) 8.dp else 24.dp), verticalAlignment = Alignment.CenterVertically) {
                val leagueLogo = leagueCrest(match.leagueId)
                if (leagueLogo != null) {
                    TeamCrest(leagueLogo, "", Modifier.size(if (compact) 22.dp else 36.dp))
                    Spacer(Modifier.width(if (compact) 7.dp else 14.dp))
                }
                Box(Modifier.weight(1f)) { FixtureTimeline(match, events, featured = !compact) }
            }
            FixtureScoreboard(match, compact, Modifier.weight(.33f).fillMaxWidth(.81f))
        }
    }
}

@Composable
private fun FixtureHeader(match: FootballMatch, compact: Boolean, modifier: Modifier, sports: Sports?, outline: Color = Color(0xFF363A40)) {
    val homeLogo by produceState(match.homeLogo, match.homeId, match.homeLogo, sports?.providerRevision) {
        value = match.homeLogo
        if (value == null && match.source == FootballSource.SportApi) value = sports?.teamLogo(match.homeId)
    }
    val awayLogo by produceState(match.awayLogo, match.awayId, match.awayLogo, sports?.providerRevision) {
        value = match.awayLogo
        if (value == null && match.source == FootballSource.SportApi) value = sports?.teamLogo(match.awayId)
    }
    val shape = RoundedCornerShape(if (compact) 15.dp else 24.dp)
    BoxWithConstraints(modifier.clip(shape).background(Brush.radialGradient(listOf(Color(0xFF222427), Color(0xFF15171B))))
        .border(1.dp, outline, shape)) {
        val short = maxHeight < 108.dp
        val titleSize = (maxHeight.value * .21f).coerceIn(13f, if (compact) 30f else 55f).sp
        val logoSize = (maxHeight * .30f).coerceIn(16.dp, if (compact) 44.dp else 94.dp)
        val day = when (match.day) {
            no.aura.box.today() -> t("Today")
            "" -> t("Kickoff")
            else -> match.day
        }.uppercase()
        val muted = Color(0xFFBBC0C7)
        Column(Modifier.fillMaxSize().padding(horizontal = if (compact) 8.dp else 20.dp,
            vertical = if (short) 3.dp else 7.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(day, color = Color.White, fontWeight = FontWeight.Black, fontSize = titleSize,
                lineHeight = titleSize, maxLines = 1)
            match.kickoff?.let {
                Text(it, color = muted, fontWeight = FontWeight.Bold, fontSize = if (compact) 11.sp else 21.sp,
                    lineHeight = if (compact) 12.sp else 23.sp, maxLines = 1)
            }
            Text(match.league.uppercase(), color = muted, fontWeight = FontWeight.SemiBold,
                fontSize = if (compact) 9.sp else 16.sp, lineHeight = if (compact) 10.sp else 18.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(Modifier.fillMaxWidth().weight(1f), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(if (compact) 5.dp else 16.dp)) {
                FixtureTeam(match.home, homeLogo, logoSize, compact, home = true, Modifier.weight(1f))
                Text("VS", color = Color.White, fontSize = if (compact) 11.sp else 26.sp, fontWeight = FontWeight.Black)
                FixtureTeam(match.away, awayLogo, logoSize, compact, home = false, Modifier.weight(1f))
            }
            if (match.live) {
                Text("●  ${t("Live now").uppercase()}", Modifier.clip(RoundedCornerShape(6.dp)).background(Color(0xFF2B272A))
                    .padding(horizontal = 7.dp, vertical = if (short) 0.dp else 3.dp), color = Color(0xFFFF5F62),
                    fontSize = if (compact) 9.sp else 17.sp, lineHeight = if (compact) 10.sp else 18.sp,
                    fontWeight = FontWeight.Bold, maxLines = 1)
            }
        }
    }
}

@Composable
private fun FixtureTeam(name: String, logo: String?, badge: Dp, compact: Boolean, home: Boolean, modifier: Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 14.dp)) {
        if (!home) TeamCrest(logo, name.take(3).uppercase(), Modifier.size(badge))
        Text(name.uppercase(), Modifier.weight(1f), color = Color.White, fontWeight = FontWeight.Bold,
            fontSize = if (compact) 10.sp else 18.sp, lineHeight = if (compact) 11.sp else 20.sp, maxLines = 2,
            textAlign = if (home) androidx.compose.ui.text.style.TextAlign.End else androidx.compose.ui.text.style.TextAlign.Start,
            overflow = TextOverflow.Ellipsis)
        if (home) TeamCrest(logo, name.take(3).uppercase(), Modifier.size(badge))
    }
}

private fun leagueCrest(id: Long): String? = when (id) {
    11L -> "https://www.eliteserien.no/_/asset/no.seeds.app.football/img/logo/elite/android-icon-192x192.png"
    else -> (when (id) {
        24L -> 23
        1L -> 15
        2L -> 10
        3L -> 12
        9L -> 9
        18L -> 2
        22L -> 2310
        23L -> 20296
        14022L -> 4
        EuroLeagueId -> 74
        else -> null
    })?.let { "https://a.espncdn.com/i/leaguelogos/soccer/500/$it.png" }
}

@Composable
private fun TeamCrest(url: String?, fallback: String, modifier: Modifier) {
    var failed by remember(url) { mutableStateOf(false) }
    Box(modifier, contentAlignment = Alignment.Center) {
        if (url != null && !failed) {
            AsyncImage(url, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit, onError = { failed = true })
        } else if (fallback.isNotBlank()) {
            Text(fallback, color = Color.LightGray, fontSize = 10.sp, maxLines = 1, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun FixtureScoreboard(match: FootballMatch, compact: Boolean, modifier: Modifier) {
    val scores = match.score.split('–', limit = 2).map(String::trim)
    val shape = RoundedCornerShape(if (compact) 11.dp else 24.dp)
    BoxWithConstraints(modifier.background(Color(0xFF1C1D21), shape).padding(if (compact) 3.dp else 7.dp)) {
        val digitSize = (maxHeight.value * .64f).coerceIn(13f, 102f).sp
        Row(Modifier.fillMaxSize().clip(shape)) {
            listOf(match.homeCode to Color(kitColors[match.home.lowercase()] ?: 0xFF8CCBE8),
                match.awayCode to Color(kitColors[match.away.lowercase()] ?: 0xFFE9CB66))
                .forEachIndexed { index, (code, tint) ->
                    Column(Modifier.weight(1f).fillMaxHeight().background(tint),
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                        Text(code, color = Color.Black, fontWeight = FontWeight.Black,
                            fontSize = (digitSize.value * .34f).coerceAtLeast(9f).sp, maxLines = 1)
                        Text(scores.getOrNull(index)?.takeIf { it.isNotBlank() && scores.size == 2 } ?: "—",
                            color = Color.Black, fontWeight = FontWeight.Black, fontSize = digitSize,
                            lineHeight = digitSize, maxLines = 1)
                    }
                }
        }
        Text("–", Modifier.align(Alignment.Center).background(Color(0xFF34353A), RoundedCornerShape(8.dp))
            .padding(horizontal = if (compact) 8.dp else 18.dp), color = Color.White, fontWeight = FontWeight.Black,
            fontSize = (digitSize.value * .48f).sp)
    }
}

@Composable
private fun FixtureTimeline(match: FootballMatch, events: List<FootballEvent>, featured: Boolean) {
    val elapsed = when {
        match.finished -> 90
        match.halfTime -> 45
        else -> match.minute.orEmpty().takeWhile(Char::isDigit).toIntOrNull()?.coerceIn(0, 90) ?: 0
    }
    val eventMarks = events.mapNotNull { event ->
        val minute = event.minute.takeWhile(Char::isDigit).toIntOrNull() ?: return@mapNotNull null
        val tint = when (event.kind.lowercase()) {
            "goal", "own_goal", "penalty", "penalty_goal" -> Color.White
            "yellow_card" -> Color(0xFFFFD047)
            "red_card", "second_yellow_card" -> Color(0xFFFF5366)
            else -> return@mapNotNull null
        }
        minute.coerceIn(0, 90) to tint
    }
    val middle = if (match.live && !match.halfTime) match.minute?.takeIf(String::isNotBlank)?.trimEnd { it == '′' || it.code == 39 }?.let { "$it′" } else null
    val label = when {
        match.finished -> t("Full time")
        match.halfTime -> t("Half-time")
        else -> middle ?: t("Kickoff")
    }
    Column(Modifier.fillMaxWidth().padding(bottom = if (featured) 10.dp else 4.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("0′", color = Color.LightGray, fontSize = if (featured) 12.sp else 8.sp)
            Text(label, color = Color.White, fontSize = if (featured) 13.sp else 9.sp, maxLines = 1)
            Text("90′", color = Color.LightGray, fontSize = if (featured) 12.sp else 8.sp)
        }
        androidx.compose.foundation.Canvas(Modifier.fillMaxWidth().height(if (featured) 16.dp else 9.dp)) {
            val y = size.height / 2
            val start = 3.dp.toPx()
            val width = (size.width - 2 * start).coerceAtLeast(0f)
            fun offset(minute: Int) = androidx.compose.ui.geometry.Offset(start + width * minute / 90f, y)
            drawLine(Color(0xFF48505B), offset(0), offset(90), strokeWidth = 3.dp.toPx())
            if (elapsed > 0) drawLine(Color(0xFF6DE3A1), offset(0), offset(elapsed), strokeWidth = 3.dp.toPx())
            listOf(0, 45, 90).forEach { drawCircle(Color(0xFF9FAAB6), radius = 2.dp.toPx(), center = offset(it)) }
            eventMarks.forEach { (minute, tint) ->
                val marker = offset(minute)
                if (tint == Color.White) drawCircle(tint, radius = 3.dp.toPx(), center = marker)
                else drawRect(tint, topLeft = marker - androidx.compose.ui.geometry.Offset(2.dp.toPx(), 3.dp.toPx()),
                    size = androidx.compose.ui.geometry.Size(4.dp.toPx(), 6.dp.toPx()))
            }
        }
    }
}

// ---- Alle apper (Android) --------------------------------------------------------

@Composable
internal fun AppsPage(apps: AppCatalog) {
    var selectedCategory by remember { mutableStateOf<String?>(null) }
    var list by remember { mutableStateOf<List<AppEntry>?>(null) }
    LaunchedEffect(apps) { list = apps.list() }
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("Alle apper", fontSize = 30.sp, fontWeight = FontWeight.ExtraBold)
        val loaded = list
        if (loaded == null) StatusText("Henter apper …")
        else {
            val categories = loaded.map { it.category }.distinct().sorted()
            if (apps.supportsDefaultHome) Pill(t("Set as default Home app")) { apps.requestDefaultHome() }
            if (categories.size > 1) Shelf("") {
                item { FilterButton(t("All"), selectedCategory == null) { selectedCategory = null } }
                items(categories) { category ->
                    FilterButton(t(category), selectedCategory == category) { selectedCategory = category }
                }
            }
            LazyVerticalGrid(GridCells.Adaptive(112.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp), contentPadding = PaddingValues(bottom = 32.dp)) {
            items(loaded.filter { selectedCategory == null || it.category == selectedCategory }, key = { it.id }) { app ->
                val (source, lit) = rememberHighlight()
                Column(Modifier.clip(RoundedCornerShape(12.dp)).background(if (lit) SurfaceColor else Color.Transparent)
                    .hoverable(source).clickable(onClickLabel = t("Start %s", app.label)) { apps.launch(app.id) }.padding(10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val icon = app.icon
                    if (icon != null) Image(icon, null, Modifier.size(56.dp)) else Icon(Icons.Outlined.Apps, null, Modifier.size(56.dp))
                    Text(app.label, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        }
    }
}

// ---- Innstillinger ---------------------------------------------------------------

private enum class AuraSettingsSection(val label: String, val integration: AuraIntegrationSection? = null) {
    General("General"), Store("AuraStore"), Plugins("Plugins"), Core("AuraCore", AuraIntegrationSection.Core),
    Connections("Connections", AuraIntegrationSection.Connections),
    Playback("Playback", AuraIntegrationSection.Playback), Users("Users"), About("About"),
}

@Composable
internal fun SettingsPage(platform: AuraPlatform, weather: LocalWeather, animeEnabled: Boolean, auraLibraryEnabled: Boolean,
    onAuraLibraryEnabled: (Boolean) -> Unit, onAnimeEnabled: (Boolean) -> Unit, openPlugins: Boolean = false, onEditMenu: () -> Unit,
    homeLayout: HomeLayout, navDesign: NavigationDesign, onNavDesignChange: (NavigationDesign) -> Unit,
    ampDesign: AuraAmpWidgetDesign, onAmpDesignChange: (AuraAmpWidgetDesign) -> Unit, onWeatherChanged: () -> Unit) {
    val profileSync = LocalAuraProfileSettings.current
    val openUsers = no.aura.box.LocalOpenUsers.current
    val owner = no.aura.box.LocalProfileSettingsAccess.current
    val apps = platform.apps
    val favorites = remember(platform.store) { no.aura.box.HomeFavorites(platform.store) }
    val amp = no.aura.box.rememberAuraAmp(platform.auraAmp)
    val sections = if (owner) AuraSettingsSection.entries.filter {
        when (it) {
            AuraSettingsSection.Users -> openUsers != null
            AuraSettingsSection.Store, AuraSettingsSection.Plugins -> platform.extensions?.hasAuraStore == true
            else -> true
        }
    } else listOf(AuraSettingsSection.General, AuraSettingsSection.Playback, AuraSettingsSection.About)
    var section by remember { mutableStateOf(AuraSettingsSection.Plugins.takeIf { openPlugins && it in sections } ?: AuraSettingsSection.General) }
    Column(Modifier.fillMaxSize().padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween) {
            Text(t("Settings"), color = Color.White, fontSize = 25.sp, fontWeight = FontWeight.Bold)
            Pill(t("Menu editor"), onClick = onEditMenu)
        }
        if (section == AuraSettingsSection.General && platform.device != no.aura.box.Device.DESKTOP) {
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                no.aura.box.HomeSettingsButtons(homeLayout, no.aura.box.sharedHomeRows(platform, amp.installed),
                    platform.homeApps, favorites, platform.store.takeIf { owner })
            }
        }
        Shelf("") {
            items(sections) { choice ->
                FilterButton(t(choice.label), section == choice) { section = choice }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            key(section) {
                PageColumn {
                    item("title") { Text(t(section.label), color = Color.White, fontSize = 27.sp, fontWeight = FontWeight.Bold) }
                    if (section == AuraSettingsSection.Plugins) item("plugins") { platform.extensions?.PluginsPage() }
                    if (section == AuraSettingsSection.Store) item("aurastore") {
                        platform.extensions?.AuraStorePage(listOf(
                            no.aura.box.AuraStoreModule("AuraLibrary", "Personal movie and series library", auraLibraryEnabled,
                                requirement = "Requires AuraCore", toggle = onAuraLibraryEnabled),
                        ))
                    }
                    if (section == AuraSettingsSection.Users && openUsers != null) item("users") {
                        Pill(t("Manage profiles"), onClick = openUsers)
                    }
                    if (section == AuraSettingsSection.Core) {
                        platform.extensions?.let { extension ->
                            item("auracore-connection") { extension.SettingsSections(AuraIntegrationSection.Core) }
                        }
                        if (profileSync != null) {
                            item("auracore-profile-sync") { SettingsCard(t("AuraCore backup and sync")) { profileSync() } }
                            item("local-profile-sync") { SettingsCard("AuraSync") { platform.extensions?.LocalProfileSyncSettings() } }
                        }
                    }
                    if (owner && section == AuraSettingsSection.General && apps?.supportsDefaultHome == true) {
                        item("home-app") {
                            var failed by remember { mutableStateOf(false) }
                            SettingsCard(t("Home app")) {
                                Pill(t("Set as default Home app")) { failed = !apps.requestDefaultHome() }
                                if (failed) Text(t("Could not open Android Home settings."), color = Muted)
                            }
                        }
                    }
                    if (section == AuraSettingsSection.General && platform.device == Device.DESKTOP) {
                        item("menu-design") {
                            SettingsCard(t("Menu design")) {
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    NavigationDesign.entries.forEach { design ->
                                        FilterButton(t(design.label), navDesign == design) { onNavDesignChange(design) }
                                    }
                                }
                            }
                        }
                        if (owner) item("auraamp-widget-design") {
                            SettingsCard(t("AuraAmp widget design")) {
                                ModuleSwitch(t("Show AuraAmp widgets"), homeLayout.isShown(HomeRow.Music)) {
                                    homeLayout.toggle(HomeRow.Music, HomeRow.Music.shown)
                                }
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    AuraAmpWidgetDesign.entries.forEach { design ->
                                        FilterButton(t(design.label), ampDesign == design) { onAmpDesignChange(design) }
                                    }
                                }
                            }
                        }
                    }
                    if (section == AuraSettingsSection.General) item("modules") {
                        SettingsCard(t("Modules")) {
                            ModuleSwitch(t("Anime"), animeEnabled, onAnimeEnabled)
                            ModuleSwitch("AuraLibrary", auraLibraryEnabled, onAuraLibraryEnabled)
                            Text(t("Requires AuraCore"), color = Muted, fontSize = 13.sp)
                        }
                    }
                    if (section == AuraSettingsSection.General) item("language") {
                        SettingsCard(t("Language")) {
                            Text(t("App language. Movie and series titles and descriptions follow it too."), color = Color.LightGray, fontSize = 13.sp)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Language.entries.forEach { l ->
                                    FilterButton(l.native, I18n.language == l) { I18n.language = l; platform.store.put("language", l.code) }
                                }
                            }
                        }
                    }
                    if (section == AuraSettingsSection.General) item("weather") {
                        SettingsCard(t("Weather by the clock")) {
                            var city by remember { mutableStateOf(weather.city) }
                            Text(if (platform.locationSupported) t("Empty city = the device's location (if allowed), otherwise the time zone's city.")
                                else t("Empty city = the city of the device's time zone."), color = Color.LightGray, fontSize = 13.sp)
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                OutlinedTextField(city, { city = it.take(80) }, Modifier.widthIn(max = 360.dp), label = { Text(t("City")) }, singleLine = true)
                                Pill(t("Save")) { weather.city = city; onWeatherChanged() }
                            }
                            if (platform.locationSupported) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Pill(t("Use device location")) {
                                    weather.city = ""
                                    if (platform.requestLocationPermission()) onWeatherChanged()
                                }
                                if (weather.city.isBlank()) Text(t("Location is used automatically when permission is allowed."), color = Color.LightGray, fontSize = 12.sp)
                            }
                            weather.place?.let { Text(t("Showing the weather for: %s", it), fontSize = 13.sp) }
                        }
                    }
                    section.integration?.takeIf { section != AuraSettingsSection.Core }?.let { group ->
                        platform.extensions?.let { ext -> item("integrations") { ext.SettingsSections(group) } }
                        if (group == AuraIntegrationSection.Playback) item("smart-playback") {
                            SettingsCard(t("Smart Playback")) { SmartPlaybackOptions(platform.store) }
                        }
                    }
                    if (section == AuraSettingsSection.About) item("services") {
                        SettingsCard(t("Services")) {
                            Text(if (Catalog.configured) t("TMDB: configured") else t("TMDB: TMDB_READ_TOKEN is missing"), fontSize = 14.sp)
                            Text("Vær: Open-Meteo (ingen nøkkel)", fontSize = 14.sp)
                        }
                    }
                    if (section == AuraSettingsSection.About) item("about") {
                        SettingsCard(t("About this version")) {
                            Text(t("AuraBox for %s. Built from AuraOS for Android TV.", t(platform.device.label)), fontSize = 14.sp)
                            if (platform.notAvailable.isNotEmpty()) {
                                Text("Ikke med i denne versjonen:", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                platform.notAvailable.forEach { Text("• $it", fontSize = 13.sp, color = Color.LightGray) }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun SportApiPreferences(sports: Sports) {
    ModuleSwitch(t("Live sports notifications"), sports.alertsEnabled, sports::setAlerts)
    if (sports.alertsEnabled) ModuleSwitch(t("Alerts for followed teams"), sports.followedAlerts, sports::updateFollowedAlerts)

    var key by remember { mutableStateOf("") }
    var rejected by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var checked by remember(sports.providerRevision) { mutableStateOf(false) }
    LaunchedEffect(sports.usesSportApi, sports.providerRevision) {
        if (sports.usesSportApi) {
            sports.loadProviderLeagues()
            checked = true
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(when {
            !sports.usesSportApi -> t("Add your SportAPI key to load fixtures and match events.")
            sports.providerLeagues != null -> t("SportAPI connected")
            checked -> t("Could not verify the SportAPI key.")
            else -> t("Checking the SportAPI key …")
        }, color = Muted, fontSize = 13.sp)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(key, { key = it.take(256); rejected = false }, Modifier.weight(1f).widthIn(max = 360.dp),
                label = { Text(t("SportAPI key")) }, singleLine = true,
                visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation())
            Pill(t("Save")) {
                if (key.isNotBlank()) {
                    rejected = !sports.saveSportApiKey(key)
                    if (!rejected) key = ""
                }
            }
        }
        if (rejected) Text(t("Invalid key."), color = Orange, fontSize = 13.sp)
        if (sports.usesSportApi) Pill(t("Remove key")) { sports.saveSportApiKey(""); key = ""; rejected = false }
        EuroApiKeySetting(sports.euro)
        SectionTitle(t("Leagues shown on the Sports page"))
        val euro = FootballFavourite(EuroLeagueId, "UEFA EURO", null)
        val leagues = (preferredSportApiLeagues + euro + sports.providerLeagues.orEmpty()).distinctBy { it.id }
        val selected = sports.selectedSportApiLeagues
        val term = query.trim()
        val shown = if (term.isBlank()) leagues.filter { it.id in selected || it in preferredSportApiLeagues || it.id == EuroLeagueId }
            else leagues.filter { it.name.contains(term, ignoreCase = true) }.take(24)
        OutlinedTextField(query, { query = it.take(70) }, Modifier.fillMaxWidth().widthIn(max = 360.dp),
            label = { Text(t("Find a league")) }, singleLine = true)
        if (shown.isEmpty()) Text(t("No matching leagues."), color = Muted, fontSize = 13.sp)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            shown.forEach { league ->
                val active = league.id in selected
                FilterButton((if (active) "✓  " else "+  ") + league.name, active) {
                    sports.toggleSportApiLeague(league.id)
                }
            }
        }
        if (EuroLeagueId in selected && !sports.euro.configured) {
            Text(t("UEFA EURO uses the optional football-data.org key above."), color = Muted, fontSize = 13.sp)
        }
        Pill(t("Restore default leagues")) { sports.resetSportApiLeagues() }
        if (sports.usesSportApi) {
            FavouriteSearch(t("Favourite leagues"), true, sports.favoriteLeagues, sports::searchLeagues, sports::toggleLeague)
            FavouriteSearch(t("Favourite teams"), true, sports.favoriteTeams, sports::searchTeams, sports::toggleTeam)
        }
    }
}

@Composable
private fun ModuleSwitch(title: String, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        Text(title, fontSize = 15.sp, fontWeight = FontWeight.Medium)
        androidx.compose.material3.Switch(checked = enabled, onCheckedChange = onChange)
    }
}

@Composable
private fun FavouriteSearch(title: String, configured: Boolean, selected: List<FootballFavourite>,
    search: suspend (String) -> FootballSearchResult, toggle: (FootballFavourite) -> Unit) {
    var query by remember { mutableStateOf("") }
    var result by remember { mutableStateOf<FootballSearchResult?>(null) }
    var loading by remember { mutableStateOf(false) }
    LaunchedEffect(query) {
        val clean = query.trim()
        if (clean.length < 2) { result = null; loading = false; return@LaunchedEffect }
        loading = true; delay(300); result = search(clean); loading = false
    }
    Text(title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    if (selected.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        selected.forEach { f -> Pill("${f.name}  ×", primary = true) { toggle(f) } }
    }
    OutlinedTextField(query, { query = it.take(60) }, Modifier.widthIn(max = 360.dp), label = { Text("Søk") }, singleLine = true)
    val r = result
    when {
        loading -> Text("Søker …", color = Color.LightGray, fontSize = 13.sp)
        query.trim().length >= 2 && !configured -> Text(t("Add a SportAPI key in Settings to show football fixtures."), color = Orange, fontSize = 13.sp)
        r != null && r.failed -> Text(t("Could not verify the SportAPI key."), color = Orange, fontSize = 13.sp)
        r != null && r.items.isEmpty() -> Text(t("No matching leagues."), color = Color.LightGray, fontSize = 13.sp)
    }
    r?.items.orEmpty().filterNot { x -> selected.any { it.id == x.id } }.take(6).forEach { x ->
        Row(Modifier.widthIn(max = 520.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (x.logo != null) AsyncImage(x.logo, null, Modifier.size(26.dp))
            Text(x.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Pill(t("Add")) { toggle(x) }
        }
    }
}

@Composable
private fun SettingsCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.widthIn(max = 760.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(SurfaceColor).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(title, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        content()
    }
}
