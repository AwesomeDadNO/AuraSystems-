package no.aura.launcher

import no.aura.box.AuraAmpWidgetDesign
import no.aura.box.NavigationDesign
import no.aura.box.ui.discoveryRows
import no.aura.box.ui.AuraAppearance
import no.aura.box.ui.AuraAppearanceTheme
import no.aura.box.ui.LocalAuraAppearance
import no.aura.box.ui.auraBackdrop

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.core.content.edit
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import no.aura.os.v2.mediaserver.ServerPlayback
import no.aura.box.HomeRow
import androidx.compose.foundation.Image
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import no.aura.box.LocalPlaybackAccounting
import no.aura.box.PlaybackMedium
import no.aura.box.ReleaseNotificationBell
import no.aura.box.I18n
import no.aura.box.t
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import coil.compose.AsyncImage
import no.aura.plugins.iptv.IptvChannelWithEpg
import no.aura.plugins.iptv.IptvRepository
import no.aura.os.v2.tmdb.MediaType
import no.aura.os.v2.tmdb.TitleRef
import no.aura.os.v2.tmdb.TmdbImages
import no.aura.os.v2.tmdb.TmdbResult
import no.aura.os.v2.tmdb.TmdbTitle

class MainActivity : ComponentActivity() {
    private var resumeCount by mutableIntStateOf(0)

    private var homeRequest by mutableIntStateOf(0)
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.hasCategory(Intent.CATEGORY_HOME)) homeRequest++
    }

    override fun onResume() {
        super.onResume()
        resumeCount++
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // AuraStore's developer switch (local plugins) exists in debug and preview builds only.
        no.aura.box.AuraStoreDeveloper.available = BuildConfig.BUILD_TYPE != "release"
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.BLACK))
        no.aura.os.v2.tmdb.UrlConnectionTmdbHttp.DiskCache.dir = java.io.File(cacheDir, "tmdb")
        setContent {
            no.aura.box.ConfigureAuraImages()
            val playingVideo = no.aura.box.VideoActivity.active
            androidx.compose.runtime.DisposableEffect(playingVideo) {
                val flag = android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                val added = playingVideo && (window.attributes.flags and flag) == 0
                if (added) window.addFlags(flag)
                onDispose { if (added) window.clearFlags(flag) }
            }
            TvViewport {
                MaterialTheme(colorScheme = darkColorScheme(primary = Color(0xFFFF7A1A), background = Night, surface = SurfaceColor),
                        typography = Typography().let { defaults ->
                            val family = FontFamily(
                                Font(R.font.poppins_regular, FontWeight.Normal),
                                Font(R.font.poppins_semibold, FontWeight.SemiBold),
                                Font(R.font.poppins_bold, FontWeight.Bold),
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
                    val context = LocalContext.current
                    val musicPlatform = remember(context.applicationContext) { TvMusicPlatform(context.applicationContext) }
                    val servers = remember(context) { MediaServers(context) }
                    val simkl = remember(context) { Simkl(context) }
                    val profiles = remember(context) { Profiles(context) }
                    val auraCore = remember(context) { createAuraCore(context.applicationContext) }
                    AuraCoreConnectionLifecycle(auraCore,context.applicationContext)
                    val ownerModules = remember(context) { ModuleSettings(context.applicationContext) }
                    val modules = remember(context, profiles.active) {
                        if (profiles.active == "main" || profiles.active.isBlank()) ownerModules
                        else ModuleSettings(context.applicationContext, profiles.preferencesName("aura_modules"),
                            ownerModules.flags.copy(auraLibrary = true))
                    }
                    DisposableEffect(profiles, musicPlatform) {
                        profiles.onSwitch = { id ->
                            musicPlatform.extensions.closeProfilePlayback()
                            musicPlatform.extensions.selectPlaybackProfile(id)
                            musicPlatform.loadLanguage(id)
                        }
                        musicPlatform.extensions.selectPlaybackProfile(profiles.active)
                        musicPlatform.loadLanguage(profiles.active)
                        onDispose { profiles.onSwitch = {} }
                    }
                    musicPlatform.extensions.Startup(receiveAuraPlay = true)
                    LaunchedEffect(servers) { servers.refresh() }
                    LaunchedEffect(simkl) { simkl.sendPlaybackUpdates() }
                    LaunchedEffect(simkl.connected, resumeCount) {
                        while (simkl.connected) { simkl.sync(); kotlinx.coroutines.delay(120_000) }
                    }
                    LaunchedEffect(auraCore.server?.id, profiles.active) {
                        musicPlatform.extensions.reloadAuraCoreConnection()
                    }
                    AuraAppearanceTheme(profiles.appearance(profiles.active)) {
                        ProfileStartup(profiles, auraCore) {
                            SideEffect {
                                val policy = profiles.options(profiles.active)
                                musicPlatform.extensions.selectAuraStoreProfile(profiles.remoteId(profiles.active),
                                    policy.restricted, policy)
                            }
                            musicPlatform.extensions.BindLocalProfiles(profiles.active == "main", profiles::backupRows,
                                profiles::archiveByRemoteId, profiles::applyLocalArchive, profiles::refreshLocalSync, connectSimkl = simkl::connect,
                                portableStore = musicPlatform.store, connectionsChanged = {
                                    auraCore.reloadPairing()
                                    servers.refreshImportedAccounts()
                                }, parentalPin = no.aura.box.ParentalPinAccess(
                                    profiles::parentalPinVerifier, { profiles.savePin(it, "") }, profiles::importParentalPin),
                                updateAge = profiles::updateImportedAge)
                            CompositionLocalProvider(no.aura.box.LocalPlatform provides musicPlatform, no.aura.box.LocalProfileSettingsAccess provides profiles.mayCreate(), LocalContentColor provides Color.White, LocalMediaServers provides servers,
                                LocalSimkl provides simkl, LocalProfiles provides profiles,
                                LocalAuraCore provides auraCore) {
                                key(profiles.active, profiles.restoreRevision) {
                                    val profileId = profiles.active
                                    val account = remember(profileId) {
                                        { medium: PlaybackMedium, seconds: Long -> profiles.recordPlayback(medium, seconds, profileId) }
                                    }
                                    val history = remember(profiles.localSyncRevision) { ViewingHistory(context, profiles) }
                                    CompositionLocalProvider(LocalViewingHistory provides history, LocalPlaybackAccounting provides account) {
                                        key(homeRequest) {
                                            AuraLauncher(resumeCount, simkl, history, profiles, musicPlatform, modules, window)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

internal val Orange = Color(0xFFFF822B)
internal val Night: Color @Composable get() = LocalAuraAppearance.current.background
internal val SurfaceColor: Color @Composable get() = LocalAuraAppearance.current.surface

internal enum class Destination(private val labelKey: String, val icon: ImageVector) {
    Home("Home", Icons.Outlined.Home),
    Popular("New & Popular", Icons.Outlined.LocalFireDepartment),
    ComingSoon("Coming soon", Icons.Outlined.CalendarToday),
    Shows("TV Shows", Icons.Outlined.Tv),
    Movies("Movies", Icons.Outlined.Movie),
    List("My List", Icons.Outlined.Add),
    Likes("Liked", Icons.Outlined.FavoriteBorder),
    Anime("Anime", no.aura.box.ui.AnimeHeadIcon),
    CoreMedia("AuraLibrary", Icons.Outlined.VideoLibrary),
    Photos("Photos", Icons.Outlined.PhotoLibrary),
    MediaServer("Media servers", Icons.Outlined.Dns),
    Music("AuraAmp", Icons.Outlined.GraphicEq),
    Live("Live", Icons.Outlined.Sensors),
    Profile("Profile", Icons.Outlined.AccountCircle),
    Settings("Settings", Icons.Outlined.Settings);

    val label get() = t(labelKey)
}

internal const val AuraHomeMovedKey = "auraHome.plugin"

internal fun destinationMediaType(destination: Destination): MediaType? = when (destination) {
    Destination.Movies -> MediaType.MOVIE
    Destination.Shows -> MediaType.TV
    else -> null
}

internal fun menuEntryFor(page: Destination, visibleDestinations: List<Destination>): Destination =
    page.takeIf { it in visibleDestinations } ?: Destination.Home

internal fun TmdbTitle.summary(): String =
    listOfNotNull(if (ref.type == MediaType.MOVIE) "Film" else "Serie", year).joinToString(" · ")

@Composable
private fun AuraLauncher(resumeCount: Int, simkl: Simkl, history: ViewingHistory, profiles: Profiles, musicPlatform: TvMusicPlatform, modules: ModuleSettings, window: android.view.Window) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val mediaServers = LocalMediaServers.current
    val owner = profiles.active == "main"
    val child = profiles.isChild
    val canSettings = profiles.mayOpenSettings()
    val tvAccess = remember(context) { context.getSharedPreferences("aura_tv_history", 0) }
    var tvEnabled by remember { mutableStateOf(tvAccess.getBoolean("enabled", false)) }
    var askTvAccess by remember { mutableStateOf(owner && !tvAccess.getBoolean("asked", false)) }
    var systemHistory by remember { mutableStateOf(TvHistory()) }
    var tvReload by remember { mutableIntStateOf(0) }
    val permission = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
    ) { tvReload++ }
    fun setTvAccess(enabled: Boolean) {
        tvAccess.edit().putBoolean("asked", true).putBoolean("enabled", enabled).apply()
        askTvAccess = false
        tvEnabled = enabled
        if (enabled && !hasTvListingsPermission(context)) permission.launch(TvListingsPermission)
        else tvReload++
    }
    LaunchedEffect(owner, tvEnabled, resumeCount, tvReload) {
        systemHistory = when {
            !owner || !tvEnabled -> TvHistory()
            !hasTvListingsPermission(context) -> TvHistory(blocked = true)
            else -> readSystemHistory(context)
        }
    }
    val auraCore = LocalAuraCore.current
    val remoteProfile = profiles.remoteId(profiles.active)
    val auraSync = musicPlatform.extensions
    val storeAllowed = !profiles.options(profiles.active).restricted
    val pluginPolicy = profiles.options(profiles.active)
    val pluginPages = auraSync.pluginPages
    var pluginKey by remember(profiles.active) { mutableStateOf<String?>(null) }
    val pluginPage = pluginPages.firstOrNull { it.key == pluginKey }
    LaunchedEffect(pluginPages) { if (pluginPage == null) pluginKey = null }
    val playback = remember(context, auraCore, auraSync, remoteProfile, storeAllowed) {
        PlaybackSettings(context, auraCore, remoteProfile, auraSync::portablePlayback,
            storeExtensions = auraSync.takeIf { storeAllowed }, profileExtensions = auraSync) { auraSync.auraAutoSync }
    }
    LaunchedEffect(playback) { playback.refresh() }
    val preferences = remember(context) { context.getSharedPreferences(profiles.preferencesName("aura"), 0) }
    var navDesign by remember(preferences) {
        mutableStateOf(NavigationDesign.entries.firstOrNull { it.name == preferences.getString("tv.navDesign", null) }
            ?: NavigationDesign.TextAndIcons)
    }
    var ampDesign by remember(preferences) {
        mutableStateOf(AuraAmpWidgetDesign.entries.firstOrNull { it.name == preferences.getString("tv.ampDesign", null) }
            ?: AuraAmpWidgetDesign.Widescreen)
    }
    val homeLayout = remember(preferences) {
        no.aura.box.HomeLayout(object : no.aura.box.KeyValueStore {
            override fun get(key: String) = preferences.getString(key, null)
            override fun put(key: String, value: String?) { preferences.edit().putString(key, value).apply() }
        })
    }
    var editHome by remember { mutableStateOf(false) }
    var approveApps by remember { mutableStateOf(false) }
    var approvedApps by remember {
        mutableStateOf(musicPlatform.store.get(no.aura.box.ApprovedHomeAppsKey).orEmpty()
            .lineSequence().filter(String::isNotBlank).toList())
    }
    // Smart home used to be the AuraHome module switch; it is now the official AuraHome plugin. Once per TV: where
    // the switch was on and the TV was already paired with AuraCore, install the plugin for the main profile.
    LaunchedEffect(Unit) {
        val device = context.getSharedPreferences("aura_modules", 0)
        if (device.contains(AuraHomeMovedKey)) return@LaunchedEffect
        val wasOn = device.getBoolean("auraHome", true) && auraCore?.server != null
        if (!wasOn || auraSync.adoptLegacySmartHome()) device.edit().putBoolean(AuraHomeMovedKey, true).apply()
    }
    val reactions = remember(context) { context.getSharedPreferences(profiles.preferencesName("aura_love"), 0) }
    var liked by remember(profiles.localSyncRevision) { mutableStateOf(reactions.all.filterValues { it == true }.keys.toSet()) }
    var favoriteApps by remember(preferences) {
        mutableStateOf(preferences.getString("favorite_apps", "").orEmpty()
            .lineSequence().filter(String::isNotBlank).distinct().toList())
    }
    fun saveFavoriteApps(ids: List<String>) {
        favoriteApps = ids
        preferences.edit().putString("favorite_apps", ids.joinToString("\n")).apply()
    }
    var favoriteAppsOnTop by remember(preferences) { mutableStateOf(preferences.getBoolean("favorite_apps_on_top", false)) }
    val myServices = remember(profiles.active) {
        no.aura.box.ui.MyServices(musicPlatform.store, "watch.services.${profiles.active}")
    }
    var editingFavoriteApps by remember { mutableStateOf(false) }
    var installedApps by remember { mutableStateOf<List<TvApp>?>(null) }
    LaunchedEffect(resumeCount) { installedApps = loadTvApps(context) }
    val profileApps = installedApps?.filter { !child || it.packageName in approvedApps }

    var saved by remember(profiles.localSyncRevision) { mutableStateOf(preferences.getStringSet("watchlist", emptySet()).orEmpty().toSet()) }
    var syncResume by remember(auraCore?.server) { mutableStateOf<List<ResumeItem>>(emptyList()) }
    var syncBusy by remember { mutableStateOf(false) }
    suspend fun refreshAuraSync() {
        val server = auraCore?.server ?: return
        if (syncBusy) return
        syncBusy = true
        try {
            val result = auraCore.syncState(remoteProfile) as? no.aura.corelink.CoreResult.Ok ?: return
            if (auraCore.server != server) return
            val data = no.aura.box.parseAuraVideoSync(result.data)
            val importedLocal = "aurasync.${server.id}.importedLocalLibrary"
            if (!preferences.getBoolean(importedLocal, false)) {
                val savedResults = (saved - data.saved).mapNotNull { key ->
                    val ref = no.aura.os.v2.tmdb.TitleRef.parse(key) ?: return@mapNotNull null
                    auraCore.syncWatchlist(key, if (ref.type == MediaType.MOVIE) "movie" else "tv", true, remoteProfile)
                }
                val likedResults = (liked - data.liked).filter { it.startsWith("tmdb:") }.map {
                    auraCore.syncLike("media", it, true, profileId = remoteProfile)
                }
                if ((savedResults + likedResults).all { it is no.aura.corelink.CoreResult.Ok }) {
                    preferences.edit().putBoolean(importedLocal, true).apply()
                }
            }
            val savedRemote = "aurasync.${server.id}.saved"
            val likedRemote = "aurasync.${server.id}.liked"
            val oldSaved = preferences.getStringSet(savedRemote, emptySet()).orEmpty()
            val oldLiked = preferences.getStringSet(likedRemote, emptySet()).orEmpty()
            if (oldSaved != data.saved || oldLiked != data.liked) {
                if (oldSaved != data.saved) saved = (saved - oldSaved) + data.saved
                if (oldLiked != data.liked) {
                    val nextLiked = (liked - oldLiked) + data.liked
                    reactions.edit().apply {
                        (liked - nextLiked).forEach { remove(it) }
                        (nextLiked - liked).forEach { putBoolean(it, true) }
                    }.apply()
                    liked = nextLiked
                }
                preferences.edit().putStringSet("watchlist", saved).putStringSet(savedRemote, data.saved)
                    .putStringSet(likedRemote, data.liked).apply()
            }
            syncResume = data.resume.mapNotNull { item ->
                val ref = no.aura.os.v2.tmdb.TitleRef.parse(item.refKey) ?: return@mapNotNull null
                ResumeItem("aurasync:${item.refKey}:${item.season}:${item.episode}", item.title, null, "AuraSync",
                    item.updatedAtMs, ref, item.season, item.episode, item.positionMs, item.fraction)
            }
        } finally { syncBusy = false }
    }
    LaunchedEffect(auraCore?.server, auraSync.auraAutoSync, resumeCount) {
        while (auraCore?.server != null && auraSync.auraAutoSync) { refreshAuraSync(); delay(10_000) }
    }
    var page by remember { mutableStateOf(Destination.Home) }
    var menuItem by remember { mutableStateOf<String?>(null) }
    var lastMenuItem by remember { mutableStateOf<String?>(null) }
    var catalog by remember { mutableStateOf<Sections?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var selected by remember { mutableStateOf<TmdbTitle?>(null) }
    var allApps by remember(profiles.active) { mutableStateOf(false) }
    var restoreAllAppsFocus by remember(profiles.active) { mutableStateOf(false) }
    var weatherCity by remember(profiles.active) { mutableStateOf(musicPlatform.store.get("weather.city").orEmpty()) }
    val weather = remember(context) { LocalWeather(context) }
    val weatherPrefs = remember(context) { context.getSharedPreferences("aura_weather", 0) }
    var weatherReload by remember { mutableIntStateOf(0) }
    val locationPermission = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
    ) { weatherReload++ }
    LaunchedEffect(weather) {
        // Ask once for the TV's location; without it the time zone city is used.
        if (!weather.hasLocationPermission && !weatherPrefs.getBoolean("asked", false)) {
            weatherPrefs.edit { putBoolean("asked", true) }
            locationPermission.launch(android.Manifest.permission.ACCESS_COARSE_LOCATION)
        }
    }
    LaunchedEffect(weather, weatherReload, weatherCity) {
        while (true) {
            weather.refresh(weatherCity)
            delay(30 * 60_000L)
        }
    }
    var homeGenres by remember { mutableStateOf<Map<Int, String>>(emptyMap()) }
    LaunchedEffect(I18n.language) { homeGenres = Catalog.genres(MediaType.TV) + Catalog.genres(MediaType.MOVIE) }
    var activePlayback by remember { mutableStateOf<Pair<PlaySelection, Pair<ServerMatch, ServerPlayback>?>?>(null) }
    var videoQueue by remember { mutableStateOf<List<PlaySelection>>(emptyList()) }
    var showVideoQueue by remember { mutableStateOf(false) }
    var openingQueued by remember { mutableStateOf(false) }
    fun addQueued(selection: PlaySelection): Boolean {
        if (videoQueue.any { it.ref == selection.ref && it.season == selection.season && it.episode == selection.episode }) return true
        if (videoQueue.size >= 50) return false
        videoQueue = videoQueue + selection.copy(startMs = 0, startFraction = 0f)
        return true
    }
    fun queueVideo(selection: PlaySelection) {
        addQueued(selection)
        showVideoQueue = true
    }
    var activeLiveChannel by remember { mutableStateOf<IptvChannelWithEpg?>(null) }
    var details by remember { mutableStateOf<TmdbTitle?>(null) }
    var resume by remember { mutableStateOf<ResumeItem?>(null) }
    var resumeError by remember { mutableStateOf(false) }
    var openingResume by remember { mutableStateOf(false) }
    val resumeCandidates = remember(history.items, history.watched, systemHistory.items, simkl.progress, tvEnabled) {
        selectHomeContinue(
            history.items + (if (tvEnabled) systemHistory.items else emptyList()) + if (profiles.active == "main") simkl.progress else emptyList(),
            history.watched,
        )
    }
    val childResume by produceState(emptyList<ResumeItem>(), resumeCandidates, child, I18n.language) {
        if (child) {
            val candidates = resumeCandidates.filter { it.external == null }
            val entries = candidates.mapNotNull { resumeTitle(it) }
            val allowed = Catalog.allowedForProfile(entries, profiles).map { it.ref }.toSet()
            value = candidates.filter { it.ref in allowed }
        }
    }
    val localSharedResume = auraSync.localSharedResume(remoteProfile).mapNotNull { entry ->
        val ref = no.aura.os.v2.tmdb.TitleRef.parse(entry.refKey) ?: return@mapNotNull null
        val id = resumeKey(ref, entry.season, entry.episode)
        if (id in history.watched) return@mapNotNull null
        ResumeItem(id, entry.title, null, "AuraSync", entry.updatedAtMs, ref,
            entry.season, entry.episode, entry.positionMs, entry.fraction)
    }
    val continueWatching = if (child) childResume else (resumeCandidates + localSharedResume + if (auraSync.auraAutoSync) syncResume else emptyList()).sortedByDescending { it.updatedAt }
        .distinctBy { it.episodeKey ?: it.id }.take(ContinueHistoryLimit)
    val menuOrder = remember(profiles.active) { no.aura.box.MenuOrder(musicPlatform.store, "menu.order.${profiles.active}") }
    var editMenu by remember { mutableStateOf(false) }
    var personalSettings by remember { mutableStateOf(false) }
    val allowChildAnime = child && profiles.options(profiles.active).allowAnime
    val auraAmp = musicPlatform.auraAmp.takeIf { profiles.allowsMusic }
    val showAuraAmpWidgets = owner && homeLayout.isShown(HomeRow.Music)
    val ampAvailability = no.aura.box.rememberAuraAmp(
        auraAmp, showPlayback = showAuraAmpWidgets, retainLastPlayback = false,
    )
    val homeRows = listOf(HomeRow.Watchlist, HomeRow.Apps, HomeRow.Trending, HomeRow.New, HomeRow.Continue,
        HomeRow.Movies, HomeRow.Series, HomeRow.Family, HomeRow.Animation)
    fun defaultHomeRow(row: HomeRow): Boolean = when (row) {
        HomeRow.Watchlist -> true
        HomeRow.Continue -> true
        HomeRow.Movies, HomeRow.Series -> false
        else -> row.shown
    }
    fun setFavoriteAppsOnTop(onTop: Boolean) {
        favoriteAppsOnTop = onTop
        preferences.edit().putBoolean("favorite_apps_on_top", onTop).apply()
    }
    val favoriteAboveHero = favoriteAppsOnTop && homeLayout.isShown(HomeRow.Apps)
    val availablePages = remember(modules.flags, mediaServers?.videoServerState, child, canSettings, allowChildAnime, profiles.allowsMusic, ampAvailability.installed, auraCore?.server, auraSync.hasAuraCoreMedia, auraSync.hasAuraCorePhotos) {
        visibleDestinations(modules.flags, mediaServers?.hasConnectedVideoServer == true, ampAvailability.installed).filter { destination ->
            (destination != Destination.CoreMedia || auraSync.hasAuraCoreMedia) &&
            (destination != Destination.Photos || auraSync.hasAuraCorePhotos) &&
            (!child || destination in setOf(Destination.Home, Destination.Popular, Destination.ComingSoon, Destination.List, Destination.Likes) ||
                (allowChildAnime && destination == Destination.Anime) || (profiles.allowsMusic && destination == Destination.Music)) && (destination != Destination.Settings || canSettings)
        }
    }
    val visiblePages = availablePages.filter { menuOrder.isVisible(it.name) }
    LaunchedEffect(visiblePages, page) {
        val safe = safeDestination(page, visiblePages)
        if (safe != page) page = safe
    }
    var serverVideos by remember { mutableStateOf<List<TmdbTitle>>(emptyList()) }
    LaunchedEffect(mediaServers?.videoServerState) {
        serverVideos = mediaServers?.recentServerVideos(15).orEmpty()
    }
    val detailParents = remember { mutableStateListOf<TmdbTitle>() }
    LaunchedEffect(reload, I18n.language) {
        val loaded = Catalog.load(profiles)
        catalog = loaded
        selected = loaded.firstTitle
    }
    var settings by remember { mutableStateOf(false) }
    val allAppsButton = remember { FocusRequester() }
    val settingsButton = remember { FocusRequester() }
    var openPluginSettings by remember { mutableStateOf(false) }
    var profilePicker by remember { mutableStateOf(false) }
    val imported = (if (profiles.active == "main") simkl.watchlist else emptySet()) + auraSync.localSharedWatchlist(remoteProfile)
    var search by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val menu = remember { FocusRequester() }
    val entry = remember { FocusRequester() }
    val categoryFocus = remember { FocusRequester() }
    var homeGenre by remember { mutableStateOf<WheelGenre?>(null) }
    val homeState = rememberLazyListState()
    var focusHomeHero by remember { mutableStateOf(true) }
    val homeCategoryState = rememberLazyListState()
    val libraryState = rememberLazyListState()
    fun resetPagePosition(focusContent: Boolean = true) {
        val state = when (page) {
            Destination.Home -> homeState
            Destination.Popular, Destination.ComingSoon, Destination.Shows, Destination.Movies, Destination.MediaServer -> libraryState
            else -> null
        }
        if (state != null) scope.launch {
            state.scrollToItem(0)
            if (focusContent) {
                withFrameNanos { }
                runCatching { entry.requestFocus() }
            }
        } else if (focusContent) runCatching { entry.requestFocus() }
    }
    val detailEntry = remember { FocusRequester() }
    var returnTarget by remember(page) { mutableStateOf(entry) }
    val clockFormat = remember { DateTimeFormatter.ofPattern("HH:mm") }
    var clock by remember { mutableStateOf(LocalTime.now().format(clockFormat)) }
    LaunchedEffect(clockFormat) {
        while (true) {
            clock = LocalTime.now().format(clockFormat)
            delay(60_000 - System.currentTimeMillis() % 60_000)
        }
    }
    fun returnToContent() {
        if (!runCatching { returnTarget.requestFocus() }.getOrDefault(false)) resetPagePosition()
    }
    fun closeAllApps() {
        restoreAllAppsFocus = true
        allApps = false
    }

    LaunchedEffect(page, search, allApps, pluginKey) {
        if (!search) {
            withFrameNanos { }
            runCatching {
                when {
                    restoreAllAppsFocus && !allApps -> {
                        restoreAllAppsFocus = false
                        allAppsButton.requestFocus()
                    }
                    menuItem != null -> Unit
                    page == Destination.Home && !allApps && pluginPage == null -> { focusHomeHero = true }
                    else -> entry.requestFocus()
                }
            }
        }
    }
    BackHandler(enabled = activePlayback == null && (menuItem != null || search || allApps || pluginPage != null || page != Destination.Home || homeGenre != null)) {
        when {
            menuItem != null -> returnToContent()
            search -> search = false
            allApps -> closeAllApps()
            pluginPage != null -> { pluginKey = null; page = Destination.Home }
            page == Destination.Home && homeGenre != null -> homeGenre = null
            else -> page = Destination.Home
        }
    }

    fun toggleFeaturedLike(item: TmdbTitle) {
            val key = item.ref.key
            val add = key !in liked
            liked = if (add) liked + key else liked - key
            reactions.edit().putBoolean(key, add).apply()
            if (auraCore != null && auraSync.auraAutoSync) scope.launch { auraCore.syncLike("media", key, add, item.title, profileId = remoteProfile) }
    }

    var openedFromResume by remember { mutableStateOf(false) }
    fun openResume(row: ResumeItem) {
        val intent = row.external
        if (intent != null) {
            resumeError = child || runCatching { context.startActivity(intent) }.isFailure
        } else if (!openingResume) {
            openingResume = true
            val origin = page
            val originDetails = details
            val originSearch = search
            scope.launch {
                try {
                    val title = resumeTitle(row)
                    if (title != null && page == origin && details == originDetails && search == originSearch) {
                        detailParents.clear()
                        openedFromResume = true
                        resume = row
                        details = title
                    } else if (title == null) resumeError = true
                } finally { openingResume = false }
            }
        }
    }

    fun openQueued(selection: PlaySelection) {
        if (openingQueued) return
        openingQueued = true
        val expected = activePlayback
        scope.launch {
            try {
                val detail = (Catalog.details(selection.ref) as? TmdbResult.Ok)?.value
                if (detail == null || !profiles.canWatchTitle(detail)) {
                    resumeError = true
                    return@launch
                }
                val item = TmdbTitle(detail.ref, detail.title, detail.overview, detail.posterPath, detail.backdropPath,
                    detail.date, detail.voteAverage, detail.voteCount, emptyList())
                val server = mediaServers?.open(mediaServers.matches(item), selection.season, selection.episode)
                if (activePlayback != expected || selection !in videoQueue) return@launch
                if (server == null && !playback.videoSourceConnected(selection.ref)) {
                    resumeError = true
                    return@launch
                }
                videoQueue = videoQueue - selection
                showVideoQueue = false
                resume = null
                activePlayback = Pair(selection, server)
            } finally {
                openingQueued = false
            }
        }
    }

    // AuraPlay for video: a phone, pad or desktop sent a title. It opens and plays like "Continue watching", so the
    // TV picks its own source and the profile's age rules still apply.
    val latestOpenResume by rememberUpdatedState(::openResume)
    DisposableEffect(auraSync) {
        auraSync.receiveRemoteVideo { sent ->
            val ref = TitleRef.parse(sent.titleKey) ?: return@receiveRemoteVideo
            runCatching {
                context.startActivity(Intent(context, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
            }
            activeLiveChannel = null
            activePlayback = null
            settings = false
            search = false
            allApps = false
            val now = System.currentTimeMillis()
            latestOpenResume(ResumeItem("auraplay:$now", sent.title, null, "AuraPlay", now, ref, sent.season, sent.episode,
                position = sent.positionMs))
        }
        auraSync.receiveRemoteVideoQueue { sent, reply ->
            val ref = TitleRef.parse(sent.titleKey)
            if (ref == null || ref.type == MediaType.TV && (sent.season == null || sent.episode == null)) reply(false)
            else scope.launch {
                val detail = (Catalog.details(ref) as? TmdbResult.Ok)?.value
                reply(detail != null && profiles.canWatchTitle(detail) &&
                    addQueued(PlaySelection(ref, detail.title, sent.season, sent.episode,
                        TmdbImages.url(TmdbImages.CARD_BACKDROP, detail.backdropPath))))
            }
        }
        onDispose {
            auraSync.receiveRemoteVideo(null)
            auraSync.receiveRemoteVideoQueue(null)
        }
    }

    val isPlayingVideo = no.aura.box.VideoActivity.active
    val transparentBars = activePlayback != null && playback.trueBlackBars
    DisposableEffect(window, transparentBars) {
        if (!transparentBars) return@DisposableEffect onDispose {}
        val originalFormat = window.attributes.format
        window.setFormat(android.graphics.PixelFormat.TRANSLUCENT)
        window.setBackgroundDrawableResource(android.R.color.transparent)
        onDispose {
            window.setBackgroundDrawableResource(android.R.color.black)
            window.setFormat(originalFormat)
        }
    }
    val bgModifier = when {
        transparentBars -> Modifier.drawBehind {
            // Clear the HDR window buffer even when no Compose overlay is showing.
            drawRect(color = Color.Transparent, blendMode = BlendMode.Src)
        }
        isPlayingVideo || activePlayback != null || activeLiveChannel != null -> Modifier.background(Color.Black)
        else -> Modifier.auraBackdrop(LocalAuraAppearance.current)
    }
    val iptvPrefs = auraSync.profileIptvSettings
    val iptvRepo = remember(iptvPrefs) { IptvRepository() }
    LaunchedEffect(iptvRepo, page, settings, pluginPage) {
        if (!settings && iptvPrefs != null && (pluginPage?.key == "no.aura.iptv" || page == Destination.Live) &&
            iptvRepo.isConfigured(iptvPrefs)) iptvRepo.reload(iptvPrefs, this)
    }
    CompositionLocalProvider(LocalLiveChannelLauncher provides { activeLiveChannel = it }, LocalIptvRepository provides iptvRepo) {
    Box(Modifier.fillMaxSize().then(bgModifier)) {
        if (activeLiveChannel != null) {
            LiveChannelPlayer(
                initialChannel = activeLiveChannel!!,
                channelList = iptvRepo.channels.takeIf { activeLiveChannel in it } ?: listOf(activeLiveChannel!!),
                onClose = { activeLiveChannel = null }
            )
        } else if (activePlayback != null) {
            val (target, serverSource) = activePlayback!!
            val nextEpisodeTarget by produceState<PlaySelection?>(null, target) {
                if (target.ref.type != MediaType.TV) return@produceState
                val currentSeason = target.season ?: return@produceState
                val currentEpisode = target.episode ?: return@produceState
                val current = (Catalog.episodes(target.ref, currentSeason) as? TmdbResult.Ok)?.value.orEmpty()
                val sameSeason = current.filter { it.number > currentEpisode }.minByOrNull { it.number }
                val nextSeason = currentSeason + 1
                val seasonCount = (Catalog.details(target.ref) as? TmdbResult.Ok)?.value?.seasons ?: 0
                val following = sameSeason ?: if (nextSeason <= seasonCount)
                    (Catalog.episodes(target.ref, nextSeason) as? TmdbResult.Ok)?.value?.minByOrNull { it.number }
                    else null
                value = following?.let { target.copy(season = if (sameSeason != null) currentSeason else nextSeason,
                    episode = it.number, artwork = TmdbImages.url(TmdbImages.CARD_BACKDROP, it.stillPath),
                    startMs = 0L, startFraction = 0f) }
            }
            key(target) {
                val playbackSession = activePlayback
                var openingNext by remember { mutableStateOf(false) }
                AuraBoxPlayer(
                    target, playback, serverSource, scope, transparentBars = transparentBars,
                    nextEpisode = nextEpisodeTarget?.let { next -> {
                        if (!openingNext) {
                            openingNext = true
                            scope.launch {
                                try {
                                    val detail = if (serverSource == null) null
                                        else (Catalog.details(next.ref) as? TmdbResult.Ok)?.value
                                    val nextServer = if (detail == null || mediaServers == null) null else {
                                        val title = TmdbTitle(detail.ref, detail.title, detail.overview, detail.posterPath,
                                            detail.backdropPath, detail.date, detail.voteAverage, detail.voteCount, emptyList())
                                        mediaServers.open(mediaServers.matches(title), next.season, next.episode)
                                    }
                                    if (activePlayback === playbackSession) activePlayback = Pair(next, nextServer)
                                } finally {
                                    openingNext = false
                                }
                            }
                        }
                    } },
                    openQueue = { showVideoQueue = true },
                    onEnded = { videoQueue.firstOrNull()?.let(::openQueued) },
                    close = {
                        activePlayback = null
                        resume = null
                        if (openedFromResume) {
                            details = null
                            openedFromResume = false
                        }
                        scope.launch {
                            withFrameNanos { }
                            if (details != null) runCatching { detailEntry.requestFocus() }
                            else returnToContent()
                        }
                    }
                )
            }
        } else {
        Column(Modifier.fillMaxSize().padding(horizontal = 30.dp, vertical = 8.dp)) {
            Row(Modifier.fillMaxWidth().height(57.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                Icon(painterResource(R.drawable.aurabox_film_mark), null, Modifier.size(25.dp), tint = Color.Unspecified)
                Text("AuraOS", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                TvTopDestinations(
                    modifier = Modifier.weight(1f),
                    design = navDesign,
                    page = page,
                    entry = menu,
                    categoryFocus = categoryFocus,
                    lastFocused = lastMenuItem,
                    focused = menuItem,
                    onFocus = { id ->
                        menuItem = id
                        if (id != null) lastMenuItem = id
                    },
                    destinations = visiblePages,
                    menuOrder = menuOrder,
                    plugins = pluginPages,
                    activePlugin = pluginPage?.key,
                    onPlugin = {
                        detailParents.clear()
                        details = null
                        resume = null
                        homeGenre = null
                        search = false
                        allApps = false
                        returnTarget = entry
                        page = Destination.Home
                        pluginKey = it.key
                        focusHomeHero = false
                    },
                    onNavigate = { destination ->
                        pluginKey = null
                        when (destination) {
                            Destination.Music -> if (ampAvailability.installed) { auraAmp?.open() }
                            Destination.Profile -> profilePicker = true
                            Destination.Settings -> settings = true
                            else -> {
                                detailParents.clear()
                                details = null
                                resume = null
                                homeGenre = null
                                search = false
                                allApps = false
                                if (page == destination) resetPagePosition() else page = destination
                            }
                        }
                    },
                )
                if (!child) TopBarAction(null, Icons.Outlined.Apps, Modifier.focusRequester(allAppsButton),
                    active = allApps, description = t("All apps")) {
                    if (allApps) closeAllApps() else {
                        detailParents.clear()
                        details = null
                        resume = null
                        search = false
                        returnTarget = entry
                        allApps = true
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    TopBarAction(null, Icons.Outlined.Search, description = t("Search movies or series")) {
                        detailParents.clear()
                        details = null
                        resume = null
                        allApps = false
                        if (!search) query = ""
                        search = true
                    }
                    val alertKeys = saved + imported + history.watched.mapNotNull { key ->
                        key.split(':').takeIf { it.size == 5 }?.take(3)?.joinToString(":")
                    } + (if (profiles.active == "main") simkl.progress else emptyList()).mapNotNull { it.ref?.key }
                    if (!child) ReleaseNotificationBell(musicPlatform, alertKeys, compact = true, profileId = remoteProfile) { alert ->
                        detailParents.clear()
                        resume = null
                        search = false
                        allApps = false
                        homeGenre = null
                        details = alert.video?.let { video ->
                            TitleRef.parse(video.ref.key)?.let { ref ->
                                TmdbTitle(ref, video.title, video.overview, video.posterPath, video.backdropPath,
                                    video.date, video.voteAverage, video.voteCount, video.genreIds)
                            }
                        }

                    }
                    TopBarAction(null, Icons.Outlined.Settings, Modifier.focusRequester(settingsButton),
                        active = settings || personalSettings, description = t("Settings")) {
                        if (canSettings) settings = true else personalSettings = true
                    }
                    no.aura.box.ProfileAvatarButton(profiles.avatar(profiles.active), profiles.photo(profiles.active),
                        t("Profile") + " · " + profiles.users[profiles.active].orEmpty(), 37.dp) { profilePicker = true }
                }
            }
            if (details != null) {
                details?.let { item ->
                    TitleDetails(item, playback, resume, nav = menu, primary = detailEntry, modifier = Modifier.weight(1f), loved = item.ref.key in liked, onLove = {
                        toggleFeaturedLike(item)
                    }, saved = item.ref.key in saved, imported = item.ref.key in imported, onWatchlist = {
                        val add = item.ref.key !in saved
                        saved = if (add) saved + item.ref.key else saved - item.ref.key
                        if (auraCore != null) scope.launch {
                            if (auraSync.auraAutoSync) auraCore.syncWatchlist(item.ref.key, if (item.ref.type == MediaType.MOVIE) "movie" else "tv", add, remoteProfile)
                        }
                        if (add && profiles.active == "main") scope.launch { simkl.addToWatchlist(item.ref) }
                        preferences.edit().putStringSet("watchlist", saved).apply()
                    }, onQueue = ::queueVideo, onRelated = {
                        detailParents.add(item)
                        resume = null
                        details = it
                    }, onClose = {
                        resume = null
                        details = detailParents.removeLastOrNull()
                        if (details == null) scope.launch { withFrameNanos { }; returnToContent() }
                    }, onPlay = { selection, server ->
                        resume = null
                        activePlayback = Pair(selection, server)
                    })
                }
            } else if (search) {
                val searchFocus = remember { FocusRequester() }
                val resultsFocus = remember { FocusRequester() }
                val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
                val term = query.trim()
                var results by remember(term) { mutableStateOf<Sections?>(null) }
                val allMatches = titles(results?.movies) + titles(results?.series)
                val serviceMatches = no.aura.box.ui.rememberServiceMatches(myServices.takeUnless { child }, allMatches) { it.ref.sharedRef() }
                val matches = serviceMatches.filter(allMatches)
                OutlinedTextField(query, { query = it.take(100) }, Modifier.fillMaxWidth().focusRequester(searchFocus)
                    .onPreviewKeyEvent {
                        if (it.key == Key.DirectionDown && it.type == KeyEventType.KeyDown &&
                            matches.isNotEmpty()) {
                            keyboard?.hide()
                            resultsFocus.requestFocus()
                            true
                        } else false
                    }, label = { Text(t("Search movies, series or music")) }, singleLine = true)
                LaunchedEffect(Unit) { searchFocus.requestFocus() }
                LaunchedEffect(term) {
                    if (term.length >= 2) {
                        delay(350)
                        results = Catalog.search(term, profiles)
                    }
                }
                if (!child) no.aura.box.ui.MyServicesControls(myServices, Modifier.padding(vertical = 8.dp))
                if (matches.isNotEmpty()) {
                    ContentRow(t("Search results"), matches, menu, resultsFocus, { requester, _ -> returnTarget = requester },
                        portrait = true, open = { details = it })
                } else if (term.length >= 2) {
                    val failure = (results?.movies as? TmdbResult.Failure) ?: (results?.series as? TmdbResult.Failure)
                    Text(failure?.error?.message() ?: if (results == null || serviceMatches.loading) t("Searching …") else t("No results."),
                        Modifier.padding(top = 16.dp), color = Color.LightGray)
                }
            } else if (allApps) {
                AllAppsPage(menu, entry, { returnTarget = it }, ::closeAllApps)
            } else if (pluginPage != null) {
                if (pluginPage.key == no.aura.box.AuraHomeId) SmartHomePage(menu, entry)
                else if (pluginPage.key == "no.aura.iptv") LivePage(menu, entry, iptvRepo,
                    onSettings = if (profiles.mayCreate()) ({ openPluginSettings = true; settings = true }) else null)
                else key(pluginPage.key) {
                    auraSync.PluginPage(pluginPage, Modifier.focusRequester(entry).focusProperties { left = menu },
                        onSettings = if (profiles.mayCreate()) ({ openPluginSettings = true; settings = true }) else null,
                        onPlay = { url, title ->
                            activeLiveChannel = IptvChannelWithEpg(no.aura.plugins.iptv.IptvChannel(pluginPage.key, title, streamUrl = url))
                        },
                        policy = pluginPolicy.takeIf { it.restricted },
                        onOpenTitle = { title ->
                            val tvType = if (title.ref.type.name == "TV") MediaType.TV else MediaType.MOVIE
                            details = TmdbTitle(
                                ref = TitleRef(tvType, title.ref.id),
                                title = title.title,
                                overview = title.overview,
                                posterPath = title.posterPath,
                                backdropPath = title.backdropPath,
                                date = title.date,
                                voteAverage = title.voteAverage,
                                voteCount = title.voteCount,
                                genreIds = title.genreIds
                            )
                        })
                }
            } else if (page == Destination.CoreMedia) {
                auraSync.CoreMediaPage(Modifier.focusRequester(entry).focusProperties { left = menu })
            } else if (page == Destination.Photos) {
                // The profile's photos from its phones (AuraCore photo backup).
                Box(Modifier.fillMaxSize().padding(start = 48.dp, top = 36.dp, end = 48.dp)) { auraSync.PhotosPage(remoteProfile) }
            } else if (page == Destination.Live) {
                LivePage(menu, entry, iptvRepo)
            } else if (page == Destination.Anime) {
                GenreBrowse(WheelGenre(AnimeGenre, t("Anime")), listOf(MediaType.MOVIE, MediaType.TV), menu, entry,
                    { returnTarget = it }, onBack = { page = Destination.Home }, onOpen = { details = it })
            } else if (page == Destination.Popular) {
                PopularPage(menu, entry, libraryState, liked, ::toggleFeaturedLike, categoryFocus, onFocused = { requester, _ -> returnTarget = requester }) { details = it }
            } else if (page == Destination.ComingSoon) {
                ComingSoonPage(menu, entry, libraryState, liked, ::toggleFeaturedLike, categoryFocus,
                    onFocused = { requester -> returnTarget = requester }, watchlist = saved + imported) { details = it }
            } else if (page in setOf(Destination.Shows, Destination.Movies, Destination.MediaServer)) {
                VideoLibrary(menu, entry, libraryState, fixedType = destinationMediaType(page),
                    continueItems = continueWatching, animeEnabled = modules.flags.anime,
                    liked = liked, onLike = ::toggleFeaturedLike, categoryFocus = categoryFocus,
                    serverItems = serverVideos.filter { destinationMediaType(page) == null || it.ref.type == destinationMediaType(page) },
                    onFocused = { requester, _ -> returnTarget = requester }) { details = it }
            } else if (page == Destination.List || page == Destination.Likes) {
                val isLikes = page == Destination.Likes
                key(isLikes) {
                    WatchlistPage(if (isLikes) liked else saved + imported, isLikes, menu, entry, homeGenres, liked, ::toggleFeaturedLike, categoryFocus,
                        { returnTarget = it }, onBrowse = { page = menuEntryFor(Destination.Popular, visiblePages) },
                        continueItems = if (isLikes) emptyList() else continueWatching,
                        onResume = ::openResume,
                        sync = auraCore?.server?.let { { scope.launch { refreshAuraSync() }; Unit } }) { details = it }
                }
            } else {
                val movies = titles(catalog?.movies)
                val series = titles(catalog?.series)
                val homeSaved = saved + imported
                val watchlist by produceState(emptyList<TmdbTitle>(), homeSaved, catalog) {
                    val known = (movies + series).associateBy { it.ref }
                    val refs = homeSaved.mapNotNull(TitleRef::parse)
                    val (savedMovies, savedSeries) = refs.partition { it.type == MediaType.MOVIE }
                    val alternating = (0 until 20).flatMap { i ->
                        listOfNotNull(savedMovies.getOrNull(i), savedSeries.getOrNull(i))
                    }.take(20)
                    value = alternating.chunked(4).flatMap { batch -> kotlinx.coroutines.coroutineScope {
                        batch.map { ref -> async {
                            known[ref] ?: (Catalog.details(ref) as? TmdbResult.Ok)?.value?.takeIf { profiles.canWatchTitle(it) }?.let {
                                TmdbTitle(it.ref, it.title, it.overview, it.posterPath, it.backdropPath,
                                    it.date, it.voteAverage, it.voteCount, emptyList())
                            }
                        } }.map { it.await() }.filterNotNull()
                    } }
                }
                val newTitles by produceState(emptyList<TmdbTitle>(), reload) {
                    value = kotlinx.coroutines.coroutineScope {
                        val newMovies = async { titles(Catalog.browse(MediaType.MOVIE, profiles.catalogGenre, true, profiles)) }
                        val newSeries = async { titles(Catalog.browse(MediaType.TV, profiles.catalogGenre, true, profiles)) }
                        mostViewed(newMovies.await(), newSeries.await(), emptyList())
                    }
                }
                val choices = genreWheel(homeGenres.filterKeys { it < 10759 || it == 10770 }, MediaType.MOVIE,
                    modules.flags.anime && (!child || allowChildAnime))
                val genre = choices.firstOrNull { it.id == homeGenre?.id }
                var genreRows by remember(genre?.id, I18n.language) {
                    mutableStateOf<List<Pair<String, List<TmdbTitle>>>?>(null)
                }
                LaunchedEffect(genre?.id, I18n.language) {
                    if (genre != null) genreRows = kotlinx.coroutines.coroutineScope {
                        listOf(MediaType.MOVIE, MediaType.TV).flatMap { type ->
                            val id = if (type == MediaType.TV) tvGenreFor(genre.id) else genre.id
                            listOf(false, true).map { latest ->
                                val name = if (type == MediaType.MOVIE) {
                                    if (latest) t("New movies") else t("Popular movies")
                                } else {
                                    if (latest) t("New series") else t("Popular series")
                                }
                                name to async { titles(Catalog.browse(type, id, latest, profiles)) }
                            }
                        }.map { (name, items) -> name to items.await() }
                    }
                }
                val genreTitles = genreRows.orEmpty().flatMap { it.second }
                val animeKeys = if (genre?.id == AnimeGenre) genreRows?.let { genreTitles.map { it.ref }.toSet() } else null
                var genreTrending by remember(genre?.id, animeKeys, I18n.language) {
                    mutableStateOf<Pair<List<TmdbTitle>, List<TmdbTitle>>?>(null)
                }
                LaunchedEffect(genre?.id, animeKeys, I18n.language) {
                    if (genre != null && (genre.id != AnimeGenre || animeKeys != null)) {
                        genreTrending = Catalog.genreTrending(profiles) { title ->
                            when {
                                genre.id == AnimeGenre -> title.ref in animeKeys.orEmpty()
                                title.ref.type == MediaType.TV -> tvGenreFor(genre.id) in title.genreIds
                                else -> genre.id in title.genreIds
                            }
                        }
                    }
                }
                val (trendMovies, trendSeries) = genreTrending ?: (emptyList<TmdbTitle>() to emptyList())
                val serviceMatches = no.aura.box.ui.rememberServiceMatches(myServices.takeUnless { child },
                    if (genre == null) movies + series + newTitles else trendMovies + trendSeries + genreTitles) { it.ref.sharedRef() }
                val visibleMovies = serviceMatches.filter(movies)
                val visibleSeries = serviceMatches.filter(series)
                val visibleTrendMovies = serviceMatches.filter(trendMovies)
                val visibleTrendSeries = serviceMatches.filter(trendSeries)
                val visibleGenre = serviceMatches.filter(genreTitles)
                val heroes = remember(visibleMovies, visibleSeries, genre?.id, visibleTrendMovies, visibleTrendSeries, visibleGenre) {
                    if (genre == null) homeHeroItems(visibleMovies, visibleSeries)
                    else homeHeroItems(visibleTrendMovies, visibleTrendSeries).ifEmpty {
                        homeHeroItems(visibleGenre.filter { it.ref.type == MediaType.MOVIE },
                            visibleGenre.filter { it.ref.type == MediaType.TV })
                    }
                }
                LaunchedEffect(focusHomeHero, heroes.isNotEmpty(), favoriteAboveHero) {
                    if (focusHomeHero) {
                        val hasHero = heroes.isNotEmpty()
                        homeState.scrollToItem(if (favoriteAboveHero && hasHero) 1 else 0)
                        if (hasHero) {
                            withFrameNanos { }
                            if (runCatching { entry.requestFocus() }.getOrDefault(false)) focusHomeHero = false
                        }
                    }
                }
                val favoriteRow: @Composable () -> Unit = {
                    FavoriteAppsRow(profileApps.orEmpty(), favoriteApps, menu,
                        entry.takeIf { choices.isEmpty() && heroes.isEmpty() && catalog == null },
                        onFocused = { returnTarget = it }, edit = { editingFavoriteApps = true })
                }
                val discovery = no.aura.box.rememberHomeDiscovery(
                    !child && !pluginPolicy.restricted && genre == null, liked,
                    continueWatching.mapNotNull { it.ref?.key },
                )
                val arrangedHomeRows = remember(homeLayout, homeRows) {
                    homeLayout.arranged(homeRows).filter { homeLayout.isShown(it, defaultHomeRow(it)) }
                }
                LazyColumn(
                    state = homeState,
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(13.dp),
                    contentPadding = PaddingValues(top = 2.dp, bottom = 24.dp),
                ) {
                    val popular = mostViewed(visibleMovies, visibleSeries, skip = emptyList())
                    if (favoriteAboveHero) item("favorite-apps") { favoriteRow() }
                    val firstPopulated = if (heroes.isNotEmpty() || popular.isNotEmpty()) 0 else -1
                    if (heroes.isNotEmpty() || genre != null) item(key = "home-hero") {
                        HomeHeroCarousel(heroes, homeGenres, menu, entry, { returnTarget = it }, homeState, liked, ::toggleFeaturedLike,
                            categoryFocus, compact = genre != null, emptyLabel = genre?.name, keepFocusInHero = true) { details = it }
                    }
                    val ampPlayback = ampAvailability.playback
                    if (showAuraAmpWidgets && auraAmp != null && ampPlayback != null) item("auraamp-companion") {
                        val controls = Modifier.focusProperties { left = menu }
                        when (ampDesign) {
                            AuraAmpWidgetDesign.Widescreen -> no.aura.box.AuraAmpHomeWidget(auraAmp, ampPlayback, controls)
                            AuraAmpWidgetDesign.InfoCards -> no.aura.box.AuraAmpInfoCards(auraAmp, ampPlayback, controls)
                        }
                    }
                    if (HomeRow.Continue in arrangedHomeRows && continueWatching.isNotEmpty()) item("home-continue") {
                        ContinueRow(continueWatching, menu, { returnTarget = it }, ::openResume, landscape = true)
                    }
                    if (choices.isNotEmpty()) item(key = "home-genres") {
                        LazyRow(state = homeCategoryState, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            item("trending") {
                                val focus = if (heroes.isEmpty()) entry else remember { FocusRequester() }
                                FilterButton(t("Trending"), selected = genre == null, modifier = Modifier
                                    .focusRequester(focus).focusProperties { left = menu }
                                    .onFocusChanged { if (it.isFocused) returnTarget = focus }) {
                                    homeGenre = null
                                }
                            }
                            itemsIndexed(choices, key = { _, item -> item.id }) { _, item ->
                                val focus = remember { FocusRequester() }
                                FilterButton(item.name, selected = genre?.id == item.id, modifier = Modifier
                                    .focusRequester(focus).onFocusChanged { if (it.isFocused) returnTarget = focus }) {
                                    homeGenre = item
                                }
                            }
                        }
                    }
                    if (!child) item("my-services") { no.aura.box.ui.MyServicesControls(myServices) }
                    if (serviceMatches.loading) item("service-loading") { Text(t("Checking streaming services…")) }
                    if (genre != null) {
                        val trending = mostViewed(visibleTrendMovies, visibleTrendSeries, skip = emptyList())
                        item("genre-trending") {
                            if (trending.isNotEmpty()) {
                                ContentRow(t("Trending"), trending, menu, null, { requester, _ -> returnTarget = requester },
                                    portrait = true) { details = it }
                            } else Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(t("Trending"), fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                                Text(if (genreTrending == null || serviceMatches.loading) t("Loading …") else t("No titles found."), color = Color.LightGray)
                            }
                        }
                        genreRows.orEmpty().map { (name, items) -> name to serviceMatches.filter(items) }
                            .filter { it.second.isNotEmpty() }.forEach { (name, items) ->
                            item("genre-$name") {
                                ContentRow(name, items, menu, null, { requester, _ -> returnTarget = requester },
                                    portrait = true) { details = it }
                            }
                        }
                        return@LazyColumn
                    }
                    for (row in arrangedHomeRows) {
                        if (row == HomeRow.Continue) continue
                        val items = when (row) {
                            HomeRow.Watchlist -> watchlist
                            HomeRow.Trending -> popular
                            HomeRow.New -> serviceMatches.filter(newTitles)
                            HomeRow.Movies -> visibleMovies
                            HomeRow.Series -> visibleSeries
                            HomeRow.Family -> (visibleMovies + visibleSeries).filter { 10751 in it.genreIds || 10762 in it.genreIds }
                            HomeRow.Animation -> (visibleMovies + visibleSeries).filter { 16 in it.genreIds }
                            else -> emptyList()
                        }
                        when (row) {
                            HomeRow.Apps -> if (!favoriteAboveHero) item("favorite-apps") { favoriteRow() }
                            else -> if (items.isNotEmpty()) item(row.name) {
                                ContentRow(t(row.label), items, menu,
                                    entry.takeIf { row == HomeRow.Trending && choices.isEmpty() && heroes.isEmpty() },
                                    { requester, item ->
                                        returnTarget = requester
                                        if (row == HomeRow.Trending) selected = item
                                    }, portrait = true) { details = it }
                            }
                        }
                    }
                    discoveryRows(discovery, onFocus = { returnTarget = it }, openCollection = { name ->
                        no.aura.box.pluginCollectionPage(name, pluginPages)?.let {
                            focusHomeHero = false
                            pluginKey = it.key
                            true
                        } ?: false
                    }) { title ->
                        TitleRef.parse(title.ref.key)?.let { ref ->
                            details = TmdbTitle(ref, title.title, title.overview, title.posterPath, title.backdropPath,
                                title.date, title.voteAverage, title.voteCount, title.genreIds)
                        }
                    }
                    val failure = (catalog?.movies as? TmdbResult.Failure) ?: (catalog?.series as? TmdbResult.Failure)
                    if (failure != null || firstPopulated < 0) item {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(failure?.error?.message() ?: if (catalog == null) t("Loading titles from TMDB …") else t("No titles found."))
                            if (catalog != null) Pill(t("Try again"), modifier = Modifier
                                .then(if (choices.isEmpty() && firstPopulated < 0) Modifier.focusRequester(entry) else Modifier)
                                .focusProperties { left = menu }) {
                                catalog = null
                                reload++
                            }
                        }
                    }

                }
            }
        }

        }
    }
    }
    if (showVideoQueue) AlertDialog(
        onDismissRequest = { showVideoQueue = false },
        title = { Text(t("Video queue")) },
        text = {
            if (videoQueue.isEmpty()) Text(t("The video queue is empty."))
            else LazyColumn(Modifier.heightIn(max = 340.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                itemsIndexed(videoQueue, key = { _, item -> Triple(item.ref.key, item.season, item.episode).toString() }) { index, item ->
                    val label = item.episode?.let { "${item.title} · S${item.season}E$it" } ?: item.title
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Pill(label, modifier = Modifier.weight(1f)) { openQueued(item) }
                        if (index > 0) Pill(t("Up")) {
                            videoQueue = videoQueue.toMutableList().apply { add(index - 1, removeAt(index)) }
                        }
                        if (index < videoQueue.lastIndex) Pill(t("Down")) {
                            videoQueue = videoQueue.toMutableList().apply { add(index + 1, removeAt(index)) }
                        }
                        Pill(t("Remove")) { videoQueue = videoQueue - item }
                    }
                }
            }
        },
        confirmButton = { Pill(t("Close")) { showVideoQueue = false } },
        dismissButton = if (videoQueue.isNotEmpty()) ({ Pill(t("Clear queue")) { videoQueue = emptyList() } }) else null,
    )
    if (editHome) no.aura.box.HomeLayoutEditor(homeLayout, homeRows, ::defaultHomeRow,
        onReorder = { if (favoriteAppsOnTop) setFavoriteAppsOnTop(false) }) { editHome = false }
    if (approveApps && owner) {
        val appCatalog = remember(installedApps) {
            object : no.aura.box.AppCatalog {
                override suspend fun list() = installedApps.orEmpty().map { no.aura.box.AppEntry(it.packageName, it.label, null) }
                override fun launch(id: String) = false
            }
        }
        no.aura.box.HomeAppPicker(appCatalog, approvedApps, "Approved apps for children", { ids ->
            approvedApps = ids
            musicPlatform.store.put(no.aura.box.ApprovedHomeAppsKey, ids.joinToString("\n"))
        }) { approveApps = false }
    }
    if (editingFavoriteApps) EditFavoriteApps(profileApps, favoriteApps, ::saveFavoriteApps,
        favoriteAppsOnTop, ::setFavoriteAppsOnTop) {
        editingFavoriteApps = false
    }
    if (auraSync.smartHomeDoorbell && !child) DoorbellAlerts(auraCore)
    if (profiles.active == "main") no.aura.box.ProfileBackupReceiver(musicPlatform.extensions) { id, archive ->
        profiles.applyArchive(id, archive).also { if (it) profiles.reloadRestoredProfile() }
    }
    if (profilePicker) AlertDialog(onDismissRequest = { profilePicker = false },
        title = { Text(t("Choose profile")) }, text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ProfileControls(profiles, manage = false, transfer = musicPlatform.extensions)
            if (!owner) musicPlatform.extensions.ProfilePluginSwitches()
        } }, confirmButton = { Pill(t("Close")) { profilePicker = false } })
    if (askTvAccess) AlertDialog(
        onDismissRequest = { setTvAccess(false) },
        title = { Text(t("Continue watching from Android TV")) },
        text = { Text(t("Show what you started watching in other TV apps? You can change this under Settings → Continue watching.")) },
        confirmButton = { Pill(t("Allow access")) { setTvAccess(true) } },
        dismissButton = { Pill(t("Not now")) { setTvAccess(false) } },
    )
    if (personalSettings) AlertDialog(onDismissRequest = { personalSettings = false },
        title = { Text(t("Settings")) }, text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill(t("Menu editor")) { personalSettings = false; editMenu = true }
            Pill(t("Customize Home")) { personalSettings = false; editHome = true }
            Pill(t("Favorite apps")) { personalSettings = false; editingFavoriteApps = true }
            no.aura.box.ui.SmartPlaybackOptions(musicPlatform.store, "smartPlayback.${profiles.active}.")
        } },
        confirmButton = { Pill(t("Close")) { personalSettings = false } })
    if (editMenu) {
        val choices = listOf(Destination.Popular, Destination.ComingSoon) + listOfNotNull(Destination.Photos.takeUnless { child })
        no.aura.box.MenuEditor(menuOrder, tvMenuEntries(availablePages, pluginPages), tvMenuEntries(choices, emptyList())) { editMenu = false }
    }
    if (settings && canSettings) SettingsPanel(playback, catalog?.firstTitle != null, systemHistory, modules,
        tvEnabled = tvEnabled, canManageTvAccess = owner, setTvAccess = ::setTvAccess, openPlugins = openPluginSettings,
        onEditMenu = { editMenu = true },
        onEditHome = { editHome = true },
        navDesign = navDesign,
        onNavDesignChange = {
            navDesign = it
            preferences.edit { putString("tv.navDesign", it.name) }
        },
        ampDesign = ampDesign,
        onAmpDesignChange = {
            ampDesign = it
            preferences.edit { putString("tv.ampDesign", it.name) }
        },
        auraAmpWidgetsEnabled = showAuraAmpWidgets,
        onToggleAuraAmpWidgets = { homeLayout.toggle(HomeRow.Music, HomeRow.Music.shown) },
        onEditFavoriteApps = { editingFavoriteApps = true },
        onApproveApps = if (owner) ({ approveApps = true }) else null,
        onLanguageChange = { musicPlatform.setLanguage(it, profiles.active) },
        weatherCity = weatherCity, onWeatherCityChange = {
            weatherCity = it.trim().take(80)
            musicPlatform.store.put("weather.city", weatherCity.ifBlank { null })
        },
        playbackOptions = { musicPlatform.extensions.SettingsSections(no.aura.box.AuraIntegrationSection.Playback) },
        localSyncSettings = { auraSync.LocalProfileSyncSettings() },
        syncSettings = {
            no.aura.box.AuraSyncSettings(auraSync, profiles.backupRows(), profiles::archiveByRemoteId,
                profiles::applyArchive, removeLocal = profiles::removeByRemoteId, onRestored = profiles::reloadRestoredProfile, settings = {
                    val flags = modules.flags
                    no.aura.box.AuraPortableSettings(no.aura.box.I18n.language, false, false, flags.anime, flags.auraHome, flags.auraLibrary).encode()
                }) { data ->
                val backup = no.aura.box.AuraPortableSettings.decode(data)
                if (backup == null) false else {
                    musicPlatform.setLanguage(backup.language)
                    modules.setAnime(backup.anime)
                    modules.setAuraHome(backup.auraHome)
                    backup.auraLibrary?.let(modules::setAuraLibrary)
                    true
                }
            }
        },
        connectSettings = { musicPlatform.extensions.SettingsSections(no.aura.box.AuraIntegrationSection.Connect) },
        installedPluginCount = auraSync.installedAuraStorePlugins,
        plugins = {
            auraSync.PluginsPage(no.aura.box.AuraStoreBuiltInPlugin(playback.ultraMax.enabled, playback.ultraMax::setEnabled) {
                UltraMaxSection(playback)
            })
        },
        auraStore = {
            auraSync.AuraStorePage(listOf(
                no.aura.box.AuraStoreModule("AuraLibrary", "Personal movie and series library", modules.flags.auraLibrary,
                    requirement = "Requires AuraCore", toggle = modules::setAuraLibrary),
                no.aura.box.AuraStoreModule("Anime", "Anime hub", modules.flags.anime, toggle = modules::setAnime),
                no.aura.box.AuraStoreModule("AuraLive", "Live channels", modules.flags.live, toggle = modules::setLive),
            ), ultraMax = no.aura.box.AuraStoreBuiltInPlugin(playback.ultraMax.enabled, playback.ultraMax::setEnabled) { UltraMaxSection(playback) }) { value, change -> SettingsField(t("Manifest URL"), value, change) }
        },
        ) {
            settings = false
            openPluginSettings = false
            scope.launch { withFrameNanos { }; settingsButton.requestFocus() }
        }
    if (resumeError) androidx.compose.material3.AlertDialog(
        onDismissRequest = { resumeError = false },
        title = { Text(t("Continue watching")) },
        text = { Text(t("Could not open the title.")) },
        confirmButton = { Pill(t("Close")) { resumeError = false } },
    )
    musicPlatform.extensions.ConnectPrompts()
}

private val HeaderBackground: Color @Composable get() = LocalAuraAppearance.current.panel

private fun tvMenuEntries(destinations: List<Destination>, plugins: List<no.aura.box.AuraPluginPage>) =
    destinations.filterNot { it in setOf(Destination.Profile, Destination.Settings) }
        .map { no.aura.box.MenuEntry(it.name, it.label, it.icon) } +
        plugins.map { no.aura.box.MenuEntry("plugin:${it.key}", t(it.title), it.icon) }

internal fun restoreTvNavId(ids: List<String>, lastFocused: String?, active: String?): String? =
    lastFocused?.takeIf { it in ids } ?: active?.takeIf { it in ids } ?: ids.firstOrNull()

@Composable
private fun TvTopDestinations(
    modifier: Modifier,
    design: NavigationDesign,
    page: Destination,
    entry: FocusRequester,
    categoryFocus: FocusRequester,
    focused: String?,
    lastFocused: String?,
    onFocus: (String?) -> Unit,
    destinations: List<Destination>,
    plugins: List<no.aura.box.AuraPluginPage>,
    activePlugin: String?,
    menuOrder: no.aura.box.MenuOrder,
    onPlugin: (no.aura.box.AuraPluginPage) -> Unit,
    onNavigate: (Destination) -> Unit,
) {
    val entries = menuOrder.arrange(tvMenuEntries(destinations, plugins))
    val ids = entries.map { it.id }
    val active = activePlugin?.let { "plugin:$it" } ?: page.name
    val restore = restoreTvNavId(ids, lastFocused, active)
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    var focusedDestinationWasRemoved by remember { mutableStateOf(false) }
    LaunchedEffect(ids) {
        if (focusedDestinationWasRemoved || (focused != null && focused !in ids)) {
            focusedDestinationWasRemoved = false
            if (restore != null) entry.requestFocus()
        }
    }
    Box(modifier) {
        Row(Modifier.horizontalScroll(scroll), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            entries.forEach { item ->
                key(item.id) {
                    val destination = destinations.firstOrNull { it.name == item.id }
                    val plugin = plugins.firstOrNull { "plugin:${it.key}" == item.id }
                    val selected = item.id == active
                    val bringIntoView = remember { BringIntoViewRequester() }
                    val isFocused = focused == item.id
                    val removalHadFocus by rememberUpdatedState(isFocused)
                    DisposableEffect(Unit) {
                        onDispose { if (removalHadFocus) focusedDestinationWasRemoved = true }
                    }
                    val shape = RoundedCornerShape(10.dp)
                    val child = LocalProfiles.current?.takeIf { it.isChild }
                    val label = if (destination == Destination.Home && child != null) t(child.options(child.active).age.label)
                        else item.label
                    Column(
                        Modifier.then(if (item.id == restore) Modifier.focusRequester(entry).focusRequester(categoryFocus) else Modifier)
                            .bringIntoViewRequester(bringIntoView)
                            .onFocusChanged {
                                if (it.isFocused) {
                                    onFocus(item.id)
                                    scope.launch { bringIntoView.bringIntoView() }
                                } else if (isFocused) onFocus(null)
                            }
                            .clip(shape)
                            .then(if (design == NavigationDesign.IconsOnly) Modifier.semantics { contentDescription = label } else Modifier)
                            .border(1.dp, if (isFocused) Orange else Color.Transparent, shape)
                            .clickable {
                                if (destination != null) onNavigate(destination)
                                else if (plugin != null) onPlugin(plugin)
                            }
                            .padding(horizontal = 9.dp, vertical = 7.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        val ink = if (selected) Orange else if (isFocused) Color.White else Color(0xFF959CA3)
                        Row(Modifier.heightIn(min = 18.dp).widthIn(min = if (design == NavigationDesign.IconsOnly) 22.dp else 0.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)) {
                            if (design != NavigationDesign.TextOnly) Icon(item.icon, null, Modifier.size(16.dp), tint = ink)
                            if (design != NavigationDesign.IconsOnly) {
                                Text(label, color = ink, fontSize = 12.sp, maxLines = 1, softWrap = false)
                            }
                        }
                        Spacer(Modifier.padding(top = 3.dp).size(14.dp, 2.dp)
                            .background(if (selected) Orange else Color.Transparent, CircleShape))
                    }
                }
            }
        }
        val edge = HeaderBackground.copy(alpha = .85f)
        if (scroll.canScrollBackward) Box(Modifier.align(Alignment.CenterStart).width(10.dp).height(38.dp)
            .background(Brush.horizontalGradient(listOf(edge, Color.Transparent))))
        if (scroll.canScrollForward) Box(Modifier.align(Alignment.CenterEnd).width(10.dp).height(38.dp)
            .background(Brush.horizontalGradient(listOf(Color.Transparent, edge))))
    }
}

@Composable
internal fun ServerBadges(matches: List<ServerMatch>, modifier: Modifier = Modifier) {
    if (matches.isEmpty()) return
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        matches.map { it.account.kind }.distinct().forEach { kind ->
            val color = when (kind) {
                no.aura.os.v2.mediaserver.ServerKind.PLEX -> Color(0xFFFFB343)
                no.aura.os.v2.mediaserver.ServerKind.EMBY -> Color(0xFF76C873)
                no.aura.os.v2.mediaserver.ServerKind.JELLYFIN -> Color(0xFFAE9AFF)
            }
            Text(kind.title, Modifier.background(Color(0xEA172127), RoundedCornerShape(5.dp))
                .padding(horizontal = 6.dp, vertical = 3.dp), color = color, fontSize = 10.sp,
                fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
internal fun ContentRow(
    label: String,
    items: List<TmdbTitle>,
    menu: FocusRequester,
    entry: FocusRequester?,
    onFocused: (FocusRequester, TmdbTitle) -> Unit,
    portrait: Boolean = false,
    cardModifier: (Int) -> Modifier = { Modifier },
    open: (TmdbTitle) -> Unit,
) {
    val cardWidth = if (portrait) TvPosterWidth else null
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val width = cardWidth ?: ((maxWidth - 18.dp) / 3) * 1.10f
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (label.isNotBlank()) Text(label, fontSize = 21.sp, fontWeight = FontWeight.Bold)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                itemsIndexed(items, key = { _, item -> item.ref.key }) { index, item ->
                    val requester = remember { FocusRequester() }
                    val serverMatches = rememberServerMatches(item)
                    var focused by remember { mutableStateOf(false) }
                    val shape = RoundedCornerShape(if (portrait) 17.dp else 9.dp)
                    val edge = if (index == 0) Modifier
                        .then(if (entry != null) Modifier.focusRequester(entry) else Modifier)
                        .focusProperties { left = menu } else Modifier
                    Column(Modifier.width(width), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Box(cardModifier(index).then(edge).focusRequester(requester).fillMaxWidth()
                        .height(if (portrait) TvPosterHeight else width * 9f / 16f).clip(shape)
                        .background(SurfaceColor)
                        .onFocusChanged { focused = it.isFocused; if (it.isFocused) onFocused(requester, item) }
                        .clickable { open(item) }
                        .border(if (focused) 2.dp else 0.dp, if (focused) Orange else Color.Transparent, shape),
                        contentAlignment = Alignment.BottomStart) {
                        val artwork = if (portrait) TmdbImages.url("w342", item.posterPath)
                        else TmdbImages.url(TmdbImages.CARD_BACKDROP, item.backdropPath)
                            ?: TmdbImages.url("w342", item.posterPath)
                        AsyncImage(artwork, if (portrait && artwork != null) item.title else null,
                            Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                        if (!portrait || artwork == null) {
                            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
                                listOf(Color.Transparent, Night.copy(alpha = .95f)))))
                            Text(item.title, Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        } 
                        ServerBadges(serverMatches, Modifier.align(Alignment.TopEnd).padding(6.dp))
                    }
                    if (portrait) {
                        Text(item.title, Modifier.padding(horizontal = 4.dp), maxLines = 1,
                            overflow = TextOverflow.Ellipsis, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        Row(Modifier.padding(horizontal = 4.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            item.year?.let { Text(it, color = Color(0xFF959CA3), fontSize = 12.sp) }
                            item.voteAverage?.takeIf { it > 0 }?.let {
                                Text("★ %.1f".format(java.util.Locale.ROOT, it), color = Color(0xFFFFCC36), fontSize = 12.sp)
                            }
                        }
                    }
                    }
                }
            }
        }
    }
}

@Composable
internal fun Pill(
    label: String, icon: ImageVector? = null, primary: Boolean = false,
    modifier: Modifier = Modifier, onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(10.dp)
    val design = LocalAuraAppearance.current
    val pillFill = if (design == AuraAppearance.Classic) design.pill else Color(0xC8172329)
    Row(
        modifier.height(33.dp).clip(shape).background(if (primary) Color(0xFFFF720B) else pillFill)
            .onFocusChanged { focused = it.isFocused }.clickable(onClick = onClick)
            .border(if (focused) 3.dp else 1.dp, if (focused) Color.White else Color(0x38FFFFFF), shape)
            .padding(horizontal = 15.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        if (icon != null) Icon(icon, null, Modifier.size(17.dp))
        Text(label, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
internal fun FilterButton(
    label: String,
    selected: Boolean,
    icon: ImageVector? = null,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val shape = CircleShape
    val background = if (selected) Color.White else TvCategorySurface
    val content = if (selected) Night else Color.White
    Row(modifier.height(33.dp).clip(shape).background(background)
        .onFocusChanged { focused = it.isFocused }.clickable(onClick = onClick)
        .border(if (focused) 2.dp else 0.dp, if (focused) Orange else Color.Transparent, shape)
        .padding(horizontal = 15.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        if (icon != null) Icon(icon, null, Modifier.size(17.dp), tint = if (focused) Orange else content)
        Text(label, color = content, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    }
}


internal val TvPosterWidth = 116.dp * 1.10f
internal val TvPosterHeight = TvPosterWidth * 1.25f

internal val TvCategorySurface: Color @Composable get() = LocalAuraAppearance.current.pill

private fun TitleRef.sharedRef() = no.aura.box.ui.serviceTitleRef(type.path, id)
