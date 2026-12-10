package no.aura.box

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import org.jetbrains.compose.resources.Font
import no.aura.box.resources.Res
import no.aura.box.resources.poppins_regular
import no.aura.box.resources.poppins_semibold
import no.aura.box.resources.poppins_bold
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.ImageLoader
import coil3.compose.setSingletonImageLoaderFactory
import coil3.network.ktor3.KtorNetworkFetcherFactory
import coil3.request.crossfade
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import no.aura.box.ui.*
import no.aura.box.resources.aurabox_film_mark
import org.jetbrains.compose.resources.painterResource
import no.aura.os.v2.tmdb.MediaType
import no.aura.os.v2.tmdb.TmdbTitle

val LocalPlatform = staticCompositionLocalOf<AuraPlatform> { error("AuraPlatform not provided") }

internal enum class Destination(val labelEn: String, val shortEn: String, val icon: ImageVector) {
    Home("Home", "Home", Icons.Rounded.Home),
    Popular("New & Popular", "New", Icons.Rounded.LocalFireDepartment),
    ComingSoon("Coming soon", "Coming soon", Icons.Rounded.CalendarToday),
    Shows("TV Shows", "Shows", Icons.Rounded.Tv),
    Movies("Movies", "Movies", Icons.Rounded.Movie),
    Music("AuraAmp", "AuraAmp", AuraAmpGlyph),
    Anime("Anime", "Anime", AnimeHeadIcon),
    Servers("Media servers", "Servers", Icons.Rounded.Dns),
    CoreMedia("AuraLibrary", "AuraLibrary", Icons.Rounded.VideoLibrary),
    Photos("Photos", "Photos", Icons.Rounded.PhotoLibrary),
    List("My List", "List", Icons.Rounded.Bookmark),
    Likes("Liked", "Liked", Icons.Rounded.Favorite),
    Apps("All apps", "Apps", Icons.Rounded.Apps),
    Settings("Settings", "Settings", Icons.Rounded.Settings),
    More("More", "More", Icons.Rounded.Menu);
    val label: String get() = t(labelEn)
    val short: String get() = t(shortEn)
}

/** Pages this device has. t("All apps") only where the platform can list and start apps. */
internal fun visibleDestinations(platform: AuraPlatform, ampInstalled: Boolean = false, animeEnabled: Boolean = true, auraLibraryEnabled: Boolean = true): List<Destination> =
    Destination.entries.filter {
        it != Destination.More && (it != Destination.Apps || platform.apps != null) &&
            (it != Destination.Servers || platform.extensions != null) &&
            (it != Destination.CoreMedia || auraLibraryEnabled && platform.extensions?.hasAuraCoreMedia == true) &&
            (it != Destination.Photos || platform.extensions?.hasAuraCorePhotos == true) &&
            (it != Destination.Music || ampInstalled) && (it != Destination.Anime || animeEnabled)
    }

/** Register the shared image loader before any app screen requests an image. */
@Composable
fun ConfigureAuraImages() {
    setSingletonImageLoaderFactory { context ->
        ImageLoader.Builder(context).components { add(KtorNetworkFetcherFactory(httpClient = { no.aura.compat.Http.images })) }.crossfade(true).build()
    }
}

/** The whole AuraBox app. Each platform's entry point (window, activity, view controller) calls this. */
@Composable
fun AuraBoxApp(
    platform: AuraPlatform, startPage: String? = null, homeRequest: Int = 0,
    onAppearanceChanged: (AuraAppearance) -> Unit = {},
) {
    ConfigureAuraImages()
    CompositionLocalProvider(LocalPlatform provides platform, LocalContentColor provides Color.White) {
        MaterialTheme(colorScheme = darkColorScheme(primary = Orange, background = Night, surface = SurfaceColor),
            typography = Typography().let { defaults ->
                val family = FontFamily(
                    Font(Res.font.poppins_regular, FontWeight.Normal),
                    Font(Res.font.poppins_semibold, FontWeight.SemiBold),
                    Font(Res.font.poppins_bold, FontWeight.Bold),
                )
                defaults.copy(
                    displayLarge = defaults.displayLarge.copy(fontFamily = family),
                    displayMedium = defaults.displayMedium.copy(fontFamily = family),
                    displaySmall = defaults.displaySmall.copy(fontFamily = family),
                    headlineLarge = defaults.headlineLarge.copy(fontFamily = family),
                    headlineMedium = defaults.headlineMedium.copy(fontFamily = family),
                    headlineSmall = defaults.headlineSmall.copy(fontFamily = family),
                    titleLarge = defaults.titleLarge.copy(fontFamily = family),
                    titleMedium = defaults.titleMedium.copy(fontFamily = family),
                    titleSmall = defaults.titleSmall.copy(fontFamily = family),
                    bodyLarge = defaults.bodyLarge.copy(fontFamily = family),
                    bodyMedium = defaults.bodyMedium.copy(fontFamily = family),
                    bodySmall = defaults.bodySmall.copy(fontFamily = family),
                    labelLarge = defaults.labelLarge.copy(fontFamily = family),
                    labelMedium = defaults.labelMedium.copy(fontFamily = family),
                    labelSmall = defaults.labelSmall.copy(fontFamily = family),
                )
            }) {
            CompositionLocalProvider(LocalContentColor provides Color.White) {
                AuraBoxOnboardingGate(platform) {
                    SharedProfileGate(platform, onAppearanceChanged) { scoped, profile, switchProfile ->
                        Shell(scoped, startPage, profile.name, switchProfile, homeRequest)
                    }
                }
            }
        }
    }
}

@Composable
private fun Shell(platform: AuraPlatform, startPage: String?, profileName: String, switchProfile: () -> Unit, homeRequest: Int) {
    val remoteProfile = LocalAuraRemoteProfile.current
    val syncScope = rememberCoroutineScope()
    val syncChanges = remember(platform) { kotlinx.coroutines.channels.Channel<Triple<String, Boolean, Boolean>>(64) }
    val library = remember(platform, LocalAuraProfileRevision.current) { Library(platform.store) { key, list, enabled ->
        syncChanges.trySend(Triple(key, list, enabled))
    } }
    val syncExtensions = platform.extensions
    val autoSync = syncExtensions?.auraAutoSync == true
    val syncServer = syncExtensions?.auraSyncServer?.takeIf { autoSync }
    var syncRunning by remember { mutableStateOf(false) }
    suspend fun refreshAuraSync() {
        if (syncRunning || syncServer == null) return
        syncRunning = true
        try {
            val state = syncExtensions.fetchAuraVideoSync(remoteProfile) ?: return
            val bootstrap = "aurasync.$syncServer.$remoteProfile.importedLocalLibrary"
            if (platform.store.get(bootstrap) != "true") {
                val saved = (library.saved - state.saved).map { syncExtensions.pushAuraVideoChange(it, true, true, remoteProfile) }
                val liked = (library.liked - state.liked).map { syncExtensions.pushAuraVideoChange(it, false, true, remoteProfile) }
                if ((saved + liked).all { it }) platform.store.put(bootstrap, "true")
            }
            library.mergeAuraSync("$syncServer.$remoteProfile", state)
        }
        finally { syncRunning = false }
    }
    LaunchedEffect(syncExtensions, syncChanges) {
        for ((key, list, value) in syncChanges) syncExtensions?.takeIf { it.auraAutoSync }?.pushAuraVideoChange(key, list, value, remoteProfile)
    }
    LaunchedEffect(syncServer) {
        while (syncServer != null) { refreshAuraSync(); delay(10_000) }
    }
    val weather = remember(platform) { LocalWeather(platform) }
    var animeEnabled by remember(platform) { mutableStateOf(platform.store.get("module.anime") != "false") }
    val desktop = platform.device == Device.DESKTOP
    val homeLayout = remember(platform.store) { HomeLayout(platform.store) }
    var navDesign by remember(platform.store) {
        mutableStateOf(NavigationDesign.entries.firstOrNull { it.name == platform.store.get("desktop.navDesign") }
            ?: NavigationDesign.TextAndIcons)
    }
    var ampDesign by remember(platform.store) {
        mutableStateOf(AuraAmpWidgetDesign.entries.firstOrNull { it.name == platform.store.get("desktop.ampDesign") }
            ?: AuraAmpWidgetDesign.Widescreen)
    }
    val amp = platform.auraAmp
    val showAmpWidget = LocalProfileSettingsAccess.current && (!desktop || homeLayout.isShown(HomeRow.Music))
    val ampAvailability = rememberAuraAmp(amp, showPlayback = showAmpWidget, retainLastPlayback = !desktop)
    var auraLibraryEnabled by remember(platform) { mutableStateOf(platform.store.get("module.auraLibrary") != "false") }
    var weatherReload by remember { mutableIntStateOf(0) }
    LaunchedEffect(platform.locationPermissionResult) { if (platform.locationPermissionResult == true) weatherReload++ }
    LaunchedEffect(weather, weatherReload) {
        while (true) { weather.refresh(); delay(30 * 60_000L) }
    }
    var catalog by remember { mutableStateOf<Sections?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    LaunchedEffect(reload, I18n.language) { catalog = Catalog.load() }
    var genres by remember { mutableStateOf<Map<Int, String>>(emptyMap()) }
    LaunchedEffect(I18n.language) { genres = Catalog.genres(MediaType.TV) + Catalog.genres(MediaType.MOVIE) }

    val extensions = platform.extensions
    // Smart home used to be the AuraHome module switch; it is now the official AuraHome plugin. Once per device:
    // where the switch was on and AuraBox was already paired with AuraCore, install the plugin for the main profile.
    LaunchedEffect(extensions) {
        if (extensions == null || platform.store.get(AuraHomeMovedKey) != null) return@LaunchedEffect
        val wasOn = platform.store.get("module.auraHome") != "false" && extensions.smartHome != null
        if (!wasOn || extensions.adoptLegacySmartHome()) platform.store.put(AuraHomeMovedKey, "1")
    }
    val sharedWatchlist = extensions?.localSharedWatchlist(remoteProfile).orEmpty()
    val savedForAlerts = library.saved + sharedWatchlist + extensions?.importedWatchlist.orEmpty() +
        extensions?.seriesInProgress.orEmpty() + library.watchedEpisodes.map { it.substringBefore(":s") }
    var page by remember { mutableStateOf(Destination.entries.firstOrNull { it.name == startPage && it != Destination.Music } ?: Destination.Home) }
    val pluginPages = extensions?.pluginPages.orEmpty()
    val mayManagePlugins = LocalProfileSettingsAccess.current
    var openPluginSettings by remember { mutableStateOf(false) }
    var pluginKey by remember { mutableStateOf<String?>(null) }
    val pluginPage = pluginPages.firstOrNull { it.key == pluginKey }
    LaunchedEffect(pluginPages) { if (pluginPage == null) pluginKey = null }
    var search by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var genre by remember { mutableStateOf<Pair<WheelGenre, List<MediaType>>?>(null) }
    var homeGenre by remember { mutableIntStateOf(0) }
    val myServices = remember(platform.store) { MyServices(platform.store) }
    val homeCategoryScroll = androidx.compose.foundation.lazy.rememberLazyListState()
    val details = remember { mutableStateListOf<TmdbTitle>() }

    val availableDestinations = visibleDestinations(platform, ampAvailability.installed, animeEnabled, auraLibraryEnabled)
    val menuOrder = remember(platform.store) { MenuOrder(platform.store) }
    val destinations = availableDestinations.filter { menuOrder.isVisible(it.name) }
    val excludedFromMenu = setOf(Destination.Movies, Destination.Shows, Destination.Servers, Destination.Settings)
    val menuDestinations = destinations.filterNot { it in excludedFromMenu }
    val menuItems = menuEntries(availableDestinations.filterNot { it in excludedFromMenu }
        .sortedBy { if (it == Destination.Home) 0 else if (it == Destination.Likes) 1 else 2 }, pluginPages)
    val orderedMenu = menuOrder.arrange(menuItems.filter { menuOrder.isVisible(it.id) })
    var editMenu by remember { mutableStateOf(false) }
    val searchFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    if (editMenu) MenuEditor(menuOrder, menuItems,
        menuEntries(listOf(Destination.Popular, Destination.ComingSoon, Destination.Photos), emptyList())) { editMenu = false }
    LaunchedEffect(destinations, page) { if (page !in destinations && page !in setOf(Destination.Home, Destination.More)) page = Destination.Home }
    fun open(title: TmdbTitle) { details.add(title) }
    fun navigate(to: Destination) {
        if (to == Destination.Music) {
            if (ampAvailability.installed) amp?.open()
            return
        }
        openPluginSettings = false
        pluginKey = null
        search = false
        query = ""
        genre = null
        details.clear()
        if (to == Destination.Home) homeGenre = 0
        page = to
    }
    fun openPlugin(target: AuraPluginPage) { navigate(Destination.More); pluginKey = target.key }
    LaunchedEffect(homeRequest) { if (homeRequest > 0) navigate(Destination.Home) }
    fun back(): Boolean = when {
        details.isNotEmpty() -> { details.removeAt(details.lastIndex); true }
        search -> { search = false; query = ""; true }
        genre != null -> { genre = null; true }
        pluginPage != null -> { pluginKey = null; true }
        page != Destination.Home -> { navigate(Destination.Home); true }
        else -> false
    }
    PlatformBackHandler(details.isEmpty() && (search || genre != null || page != Destination.Home)) { back() }

    BoxWithConstraints(Modifier.fillMaxSize().auraBackdrop(LocalAuraAppearance.current).onPreviewKeyEvent {
        // Esc is "back" with a keyboard (desktop, iPad with keyboard).
        if (it.type != KeyEventType.KeyDown || it.key != Key.Escape) false
        else if (extensions?.videoExpanded == true) false
        else back()
    }) {
        val metrics = metricsFor(maxWidth, maxHeight)
        CompositionLocalProvider(LocalMetrics provides metrics, LocalAnimeEnabled provides animeEnabled, LocalHeroLibrary provides library) {
            fun openAlert(alert: ReleaseAlert) {
                alert.video?.let {
                    search = false; query = ""; genre = null; details.clear()
                    open(it)
                }
            }
            val content: @Composable () -> Unit = {
                Column(Modifier.fillMaxSize().padding(horizontal = metrics.gutter)) {
                    TopBar(page, ::navigate, query, { q ->
                        query = q
                        search = q.isNotBlank()
                        if (search) { genre = null; details.clear() }
                    }, t("Search movies or series"), metrics.compact,
                        platform, savedForAlerts, profileName, switchProfile,
                        onAlert = ::openAlert, searchFocus = searchFocus,
                        onMore = if (metrics.compact) ({ navigate(Destination.More) }) else null)
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        val g = genre
                        val shown = details.lastOrNull()
                        when {
                            // A title page opens inside the content area: the menu and top bar stay.
                            shown != null -> key(shown.ref.key) {
                                CompositionLocalProvider(LocalMetrics provides metrics.copy(gutter = 14.dp)) {
                                    TitleDetails(shown, library, onRelated = ::open, onClose = { back() })
                                }
                            }
                            search -> SearchPage(query, { query = it }, ::open, myServices)
                            g != null -> GenreBrowse(g.first, g.second, { genre = null }, ::open)
                            pluginPage != null -> key(pluginPage.key) {
                                extensions?.PluginPage(pluginPage, onSettings = if (mayManagePlugins) ({
                                    navigate(Destination.Settings)
                                    openPluginSettings = true
                                }) else null, onOpenTitle = ::open)
                            }
                            else -> when (page) {
                                Destination.Home -> HomePage(catalog, genres, library, { catalog = null; reload++ }, ::open,
                                    selectedGenre = homeGenre, categoryScroll = homeCategoryScroll,
                                    selectGenre = { homeGenre = it }, myServices = myServices,
                                    layout = homeLayout, ampDesign = ampDesign,
                                    openCollection = { name -> pluginCollectionPage(name, pluginPages)?.let { openPlugin(it); true } ?: false },
                                    auraAmp = amp?.takeIf {
                                        showAmpWidget && ampAvailability.installed && (!desktop || ampAvailability.playback != null)
                                    }, ampPlayback = ampAvailability.playback)
                                Destination.Popular -> PopularPage(genres, library, ::open)
                                Destination.ComingSoon -> ComingSoonPage(genres, library, ::open)
                                Destination.Movies -> MediaPage(MediaType.MOVIE, genres, library, ::open)
                                Destination.Shows -> MediaPage(MediaType.TV, genres, library, ::open)
                                Destination.Music -> Unit
                                Destination.Anime -> GenreBrowse(WheelGenre(AnimeGenre, t("Anime")), listOf(MediaType.MOVIE, MediaType.TV), { navigate(Destination.Home) }, ::open)
                                Destination.CoreMedia -> extensions?.CoreMediaPage()
                                Destination.Photos -> extensions?.PhotosPage(remoteProfile)
                                Destination.Servers -> platform.extensions?.ServersPage(::open) { navigate(Destination.Settings) }
                                Destination.List -> SavedPage(t("My List"), library.saved + sharedWatchlist + platform.extensions?.importedWatchlist.orEmpty(), t("My List is empty. Tap “My List” on a title to add it."), genres, library, ::open, watchlist = true, sync = syncServer?.let { { syncScope.launch { refreshAuraSync() }; Unit } })
                                Destination.Likes -> SavedPage(t("Liked"), library.liked, t("You haven't liked anything yet."), genres, library, ::open, sync = syncServer?.let { { syncScope.launch { refreshAuraSync() }; Unit } })
                                Destination.Apps -> platform.apps?.let { AppsPage(it) }
                                Destination.Settings -> SettingsPage(platform, weather, animeEnabled, auraLibraryEnabled,
                                    onAuraLibraryEnabled = { enabled ->
                                        auraLibraryEnabled = enabled
                                        platform.store.put("module.auraLibrary", enabled.toString())
                                    },
                                    onAnimeEnabled = { animeEnabled = it; platform.store.put("module.anime", it.toString()) },
                                    openPlugins = openPluginSettings, onEditMenu = { editMenu = true },
                                    homeLayout = homeLayout, navDesign = navDesign, onNavDesignChange = {
                                        navDesign = it
                                        platform.store.put("desktop.navDesign", it.name)
                                    }, ampDesign = ampDesign, onAmpDesignChange = {
                                        ampDesign = it
                                        platform.store.put("desktop.ampDesign", it.name)
                                    }) { weatherReload++ }
                                Destination.More -> PageColumn {
                                    orderedMenu.forEach { entry ->
                                        item(entry.id) {
                                            Pill(entry.label, entry.icon) {
                                                menuDestinations.firstOrNull { it.name == entry.id }?.let(::navigate)
                                                    ?: pluginPages.firstOrNull { "plugin:${it.key}" == entry.id }?.let(::openPlugin)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            if (metrics.compact) {
                Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                    Box(Modifier.weight(1f)) { content() }
                    FloatingMenu(Modifier.padding(start = 18.dp, end = 18.dp, bottom = 10.dp)) {
                        orderedMenu.take(2).forEach { item ->
                            FloatingMenuButton(item.icon, item.label, !search && details.isEmpty() &&
                                (pluginPage?.let { "plugin:${it.key}" } ?: page.name) == item.id) {
                                menuDestinations.firstOrNull { it.name == item.id }?.let(::navigate)
                                    ?: pluginPages.firstOrNull { "plugin:${it.key}" == item.id }?.let(::openPlugin)
                            }
                        }
                        FloatingMenuButton(Icons.Outlined.Search, t("Search"), search) { searchFocus.requestFocus() }
                        ReleaseNotificationBell(platform, savedForAlerts, compact = true, dock = true, onAlert = ::openAlert)
                        FloatingMenuButton(Destination.Settings.icon, t("Settings"), page == Destination.Settings) { navigate(Destination.Settings) }
                    }
                }
            } else {
                Row(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                    SideMenu(destinations.filterNot { it in setOf(Destination.Movies, Destination.Shows, Destination.Servers) }, if (!search && details.isEmpty() && pluginPage == null) page else null, ::navigate,
                        pluginPages = pluginPages, activePlugin = pluginPage?.key, onPlugin = ::openPlugin, menuOrder = menuOrder,
                        design = if (desktop) navDesign else NavigationDesign.TextAndIcons) {
                        if (platform.device == Device.DESKTOP) platform.extensions?.ContinueRow(vertical = true, open = ::open)
                    }
                    Box(Modifier.weight(1f)) { content() }
                }
            }
            // Video plays inside the window: over the content area next to the menu, or over everything in fullscreen.
            // One place in the tree, so switching fullscreen does not restart the stream.
            platform.extensions?.let { ext ->
                val inset = if (ext.videoExpanded) Modifier else if (metrics.compact)
                    Modifier.windowInsetsPadding(WindowInsets.safeDrawing).padding(bottom = 80.dp)
                else Modifier.windowInsetsPadding(WindowInsets.safeDrawing).padding(start = SideMenuWidth)
                Box(Modifier.fillMaxSize().then(inset)) { ext.Overlay() }
                if (!ext.videoExpanded && platform.device != Device.TV)
                    ext.RemoteButton(if (metrics.compact) 80.dp else 0.dp)
                ext.ConnectPrompts()
                if (ext.smartHomeDoorbell) no.aura.box.ui.DoorbellAlert(ext.smartHome)
            }
        }
    }
}

internal val SideMenuWidth = 264.dp
internal const val AuraHomeMovedKey = "module.auraHome.plugin"

@Composable
internal fun SideMenu(destinations: List<Destination>, current: Destination?, navigate: (Destination) -> Unit, homeLabel: String = Destination.Home.label,
                      pluginPages: List<AuraPluginPage> = emptyList(), activePlugin: String? = null,
                      onPlugin: (AuraPluginPage) -> Unit = {}, menuOrder: MenuOrder? = null,
                      design: NavigationDesign = NavigationDesign.TextAndIcons, resume: @Composable () -> Unit) {
    // Two parts: the menu takes at most half the screen height and scrolls on its own, so the section below
    // (Continue watching) always stays in view however many pages and plugins there are.
    BoxWithConstraints(Modifier.width(SideMenuWidth).fillMaxHeight()) {
    val menuMax = maxHeight * 0.5f
    Column(Modifier.fillMaxSize().padding(horizontal = 18.dp, vertical = 16.dp)) {
        Row(Modifier.height(48.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(painterResource(Res.drawable.aurabox_film_mark), null, Modifier.size(32.dp), tint = Color.Unspecified)
            Text("AuraBox", fontWeight = FontWeight.Bold, fontSize = 21.sp)
        }
        Spacer(Modifier.height(10.dp))
        Column(Modifier.heightIn(max = menuMax).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
        @Composable
        fun menuRow(label: String, icon: ImageVector, selected: Boolean, open: () -> Unit) {
            val (source, lit) = rememberHighlight()
            val ink = if (selected || lit) Brand else Muted
            Row(Modifier.fillMaxWidth().height(43.dp)
                .then(if (design == NavigationDesign.IconsOnly) Modifier.semantics { contentDescription = label } else Modifier)
                .hoverable(source).clickable(interactionSource = source, indication = null, onClick = open)
                .padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (design != NavigationDesign.TextOnly) Icon(icon, null, Modifier.size(19.dp), tint = ink)
                if (design != NavigationDesign.IconsOnly) Text(label, color = ink, maxLines = 1,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
            }
        }
        val entries = menuEntries(destinations.filter { it != Destination.Settings }, pluginPages, homeLabel)
        (menuOrder?.arrange(entries) ?: entries).forEach { entry ->
            key(entry.id) {
                destinations.firstOrNull { it.name == entry.id }?.let {
                    menuRow(entry.label, entry.icon, current == it) { navigate(it) }
                }
                pluginPages.firstOrNull { "plugin:${it.key}" == entry.id }?.let {
                    menuRow(entry.label, entry.icon, activePlugin == it.key) { onPlugin(it) }
                }
            }
        }
        }
        Spacer(Modifier.height(16.dp))
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) { resume() }
    }
    }
}

/** The top bar: the search field (type straight into it), weather and clock. */
@Composable
internal fun TopBar(
    page: Destination, navigate: (Destination) -> Unit, query: String, onQuery: (String) -> Unit, placeholder: String, compact: Boolean,
    platform: AuraPlatform, savedForAlerts: Set<String>, profileName: String,
    switchProfile: () -> Unit, onAlert: (ReleaseAlert) -> Unit, restrictedLabel: String? = null,
    searchFocus: androidx.compose.ui.focus.FocusRequester? = null, onMore: (() -> Unit)? = null,
    onPersonalSettings: (() -> Unit)? = null,
) {
    var categories by remember { mutableStateOf(false) }
    var profile by remember { mutableStateOf(false) }
    val rightGutter = if (compact) 7.dp else 12.dp
    val controlHeight = if (compact) 40.dp else 44.dp
    val controlShape = RoundedCornerShape(12.dp)
    BoxWithConstraints(Modifier.fillMaxWidth().height(if (compact) 56.dp else 64.dp)) {
        val heroFirstCardWidth = if (compact) maxWidth else (maxWidth * .83f).coerceAtMost((maxWidth - 156.dp).coerceAtLeast(240.dp))
        Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween) {
            Row(if (compact) Modifier.weight(1f) else Modifier.width(heroFirstCardWidth),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(rightGutter)) {
                if (compact) Icon(painterResource(Res.drawable.aurabox_film_mark), "AuraBox", Modifier.size(34.dp), tint = Color.Unspecified)
                Box {
                    Surface(
                        onClick = { if (restrictedLabel != null) navigate(Destination.Home) else categories = true },
                        modifier = Modifier.height(controlHeight),
                        color = PanelColor,
                        shape = controlShape,
                    ) {
                        Row(Modifier.fillMaxHeight().padding(horizontal = if (compact) 10.dp else 16.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(restrictedLabel ?: if (page == Destination.Shows) Destination.Shows.label else Destination.Movies.label,
                                fontSize = 14.sp, maxLines = 1, softWrap = false)
                            if (restrictedLabel == null) Icon(Icons.Outlined.KeyboardArrowDown, null, Modifier.size(17.dp))
                        }
                    }
                    DropdownMenu(expanded = categories, onDismissRequest = { categories = false }) {
                        listOf(Destination.Movies, Destination.Shows).forEach { destination ->
                            DropdownMenuItem(text = { Text(destination.label) }, onClick = { categories = false; navigate(destination) })
                        }
                    }
                }
                Row(Modifier.weight(1f).height(controlHeight)
                    .clip(controlShape).background(PanelColor)
                    .padding(horizontal = if (compact) 9.dp else 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(Icons.Outlined.Search, null, Modifier.size(20.dp), tint = Muted)
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                        if (query.isEmpty()) Text(placeholder, color = Muted, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        androidx.compose.foundation.text.BasicTextField(query, { onQuery(it.take(100)) }, Modifier.fillMaxWidth().then(if (searchFocus != null) Modifier.focusRequester(searchFocus) else Modifier), singleLine = true,
                            textStyle = androidx.compose.ui.text.TextStyle(color = Color.White, fontSize = 14.sp),
                            cursorBrush = androidx.compose.ui.graphics.SolidColor(Orange))
                    }
                    if (query.isNotEmpty()) Icon(Icons.Outlined.Close, t("Clear"), Modifier.size(18.dp).clip(CircleShape).clickable { onQuery("") }, tint = Muted)
                }
            }
            Row(Modifier.padding(start = rightGutter), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(rightGutter)) {
                if (onPersonalSettings != null) HeaderIcon(Icons.Outlined.Settings, t("Settings"), compact) { onPersonalSettings() }
                if (onMore != null) HeaderIcon(Icons.Rounded.Menu, t("More"), compact) { onMore() }
                if (restrictedLabel == null && !compact) {
                    HeaderIcon(Icons.Outlined.Settings, t("Settings"), compact) { navigate(Destination.Settings) }
                    ReleaseNotificationBell(platform, savedForAlerts, compact, onAlert = onAlert)
                }
                Box {
                    val portrait = LocalProfilePortrait.current
                    ProfileAvatarButton(portrait.avatar, portrait.photo, t("Profile") + " · " + profileName,
                        if (compact) 42.dp else 44.dp) { profile = true }
                    AuraHeaderMenu(profile, { profile = false }, 244) {
                        Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            ProfilePhoto(portrait.avatar, portrait.photo, Modifier.size(38.dp))
                            Text(profileName, color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        HorizontalDivider(color = Color.White.copy(alpha = .10f), modifier = Modifier.padding(horizontal = 10.dp))
                        LocalOpenProfileManager.current?.let { open ->
                            AuraHeaderMenuItem({ profile = false; open() }, leading = {
                                Icon(Icons.Outlined.Person, null, Modifier.size(20.dp), tint = Brand)
                            }) { Text(t("My profile"), color = Color.White) }
                        }
                        AuraHeaderMenuItem({ profile = false; switchProfile() }, leading = {
                            Icon(Icons.Outlined.SwapHoriz, null, Modifier.size(20.dp), tint = Brand)
                        }) { Text(t("Switch profile"), color = Color.White) }
                    }
                }
            }
        }
    }
}

@Composable
private fun MorePage(items: List<Destination>, navigate: (Destination) -> Unit,
                     plugins: List<AuraPluginPage>, openPlugin: (AuraPluginPage) -> Unit) {
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(t("More"), fontSize = 30.sp, fontWeight = FontWeight.ExtraBold)
        items.forEach { d -> Pill(d.label, d.icon, modifier = Modifier.fillMaxWidth()) { navigate(d) } }
        plugins.forEach { plugin -> Pill(t(plugin.title), plugin.icon,
            modifier = Modifier.fillMaxWidth()) { openPlugin(plugin) } }
    }
}

@Composable
fun ReleaseNotificationBell(
    platform: AuraPlatform, savedForAlerts: Set<String>, compact: Boolean,
    profileId: String = LocalAuraRemoteProfile.current,
    dock: Boolean = false,
    onAlert: (ReleaseAlert) -> Unit,
) {
    val extensions = platform.extensions
    var alerts by remember { mutableStateOf(emptyList<ReleaseAlert>()) }
    var alertsLoading by remember { mutableStateOf(false) }
    val pluginCount = extensions?.pluginCapacityCount ?: 0
    val warningKey = "notifications.aurastore.capacity.$profileId"
    var highestThreshold by remember(platform, warningKey) { mutableIntStateOf(platform.store.get(warningKey)?.toIntOrNull() ?: 0) }
    val threshold = when {
        pluginCount >= no.aura.box.jvm.MaxInstalledPlugins -> no.aura.box.jvm.MaxInstalledPlugins
        pluginCount > no.aura.box.jvm.PluginCapacityWarning -> no.aura.box.jvm.PluginCapacityWarning
        else -> 0
    }
    LaunchedEffect(platform, threshold) {
        if (threshold > highestThreshold) {
            highestThreshold = threshold
            platform.store.put(warningKey, threshold.toString())
        }
    }
    val allAlerts = buildList {
        val reached = maxOf(threshold, highestThreshold)
        if (reached >= no.aura.box.jvm.MaxInstalledPlugins) {
            add(ReleaseAlert("aurastore-capacity-50:$profileId", "AuraStore", t("You have reached the limit of 50 installed plugins."), ""))
        }
        if (reached >= no.aura.box.jvm.PluginCapacityWarning) {
            add(ReleaseAlert("aurastore-capacity-40:$profileId", "AuraStore", t("You have more than 40 installed plugins. The limit is 50."), ""))
        }
        addAll(alerts)
    }
    var readAlerts by remember(platform) {
        mutableStateOf(platform.store.get("notifications.read")?.split(',')?.filter(String::isNotBlank)?.toSet().orEmpty())
    }
    LaunchedEffect(savedForAlerts, I18n.language) {
        while (true) {
            alertsLoading = true
            alerts = releaseAlerts(savedForAlerts)
            alertsLoading = false
            delay(30 * 60_000L)
        }
    }
    fun markRead(ids: List<String>) {
        readAlerts = (readAlerts - ids.toSet() + ids).toList().takeLast(500).toSet()
        platform.store.put("notifications.read", readAlerts.joinToString(","))
    }

    var open by remember { mutableStateOf(false) }
    val unread = allAlerts.any { it.id !in readAlerts }
    Box {
        if (dock) {
            Box {
                FloatingMenuButton(Icons.Rounded.Notifications, t("Notifications"), open) { open = true }
                if (unread) Box(Modifier.align(Alignment.TopEnd).padding(top = 9.dp, end = 9.dp)
                    .size(7.dp).background(Brand, CircleShape))
            }
        } else HeaderIcon(Icons.Outlined.Notifications, t("Notifications"), compact, unread) { open = true }
        AuraHeaderMenu(open, { open = false }, 320) {
            Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Outlined.Notifications, null, Modifier.size(20.dp), tint = Brand)
                Text(t("Notifications"), color = Color.White, fontWeight = FontWeight.SemiBold)
            }
            HorizontalDivider(color = Color.White.copy(alpha = .10f), modifier = Modifier.padding(horizontal = 10.dp))
            if (allAlerts.isEmpty()) {
                Text(if (alertsLoading) t("Loading …") else t("No new releases"), Modifier.padding(14.dp), color = Muted, fontSize = 13.sp)
            } else {
                if (unread) AuraHeaderMenuItem({ markRead(allAlerts.map { it.id }) }) {
                    Text(t("Mark all as read"), color = Brand, fontSize = 13.sp)
                }
                allAlerts.forEach { alert ->
                    val isNew = alert.id !in readAlerts
                    AuraHeaderMenuItem(onClick = {
                        open = false
                        markRead(listOf(alert.id))
                        if (alert.video != null) onAlert(alert)
                    }, leading = {
                        Box(Modifier.size(7.dp).background(if (isNew) Brand else Muted, CircleShape))
                    }) {
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(alert.title, color = Color.White, maxLines = 2, fontWeight = FontWeight.SemiBold)
                            Text(alert.description, color = Color(0xFFC0C7CB), fontSize = 12.sp)
                            if (alert.date.isNotEmpty()) Text(alert.date, color = Muted, fontSize = 11.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HeaderIcon(icon: ImageVector, label: String, compact: Boolean, unread: Boolean = false, click: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(12.dp)
    Surface(onClick = click, shape = shape, color = if (focused) SurfaceColor else PanelColor,
        modifier = Modifier.onFocusChanged { focused = it.isFocused },
        border = if (focused) androidx.compose.foundation.BorderStroke(2.dp, Brand) else null) {
        Box(Modifier.size(if (compact) 38.dp else 42.dp), contentAlignment = Alignment.Center) {
            BadgedBox(badge = { if (unread) Badge(containerColor = Brand) }) {
                Icon(icon, label, Modifier.size(21.dp), tint = if (focused || unread) Color.White else Color(0xFFCED4D7))
            }
        }
    }
}

@Composable
private fun AuraHeaderMenu(open: Boolean, onClose: () -> Unit, width: Int, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(18.dp)
    DropdownMenu(open, onDismissRequest = onClose,
        modifier = Modifier.width(width.dp).heightIn(max = 430.dp),
        shape = shape, containerColor = LocalAuraAppearance.current.menu, tonalElevation = 0.dp, shadowElevation = 12.dp,
        border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = .16f)), content = content)
}

@Composable
private fun AuraHeaderMenuItem(onClick: () -> Unit, leading: (@Composable () -> Unit)? = null, content: @Composable () -> Unit) {
    val (interaction, lit) = rememberHighlight()
    val shape = RoundedCornerShape(10.dp)
    DropdownMenuItem(text = content, leadingIcon = leading, onClick = onClick, interactionSource = interaction,
        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp).clip(shape)
            .hoverable(interaction).background(if (lit) PanelColor else Color.Transparent)
            .then(if (lit) Modifier.border(1.dp, Brand, shape) else Modifier))
}
