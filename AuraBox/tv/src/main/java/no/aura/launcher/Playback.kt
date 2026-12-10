package no.aura.launcher

import no.aura.box.t

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import android.view.WindowManager
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.activity.compose.BackHandler
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import java.io.IOException
import no.aura.os.v2.mediaserver.ConfinedMediaDataSource
import no.aura.os.v2.mediaserver.ServerPlayback
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import no.aura.corelink.*
import no.aura.os.v2.tmdb.MediaType
import no.aura.os.v2.tmdb.TmdbResult
import no.aura.os.v2.tmdb.TitleRef
import no.aura.os.v2.ultramax.*

// On Google TV Streamer an sRGB backdrop can be lifted above black against HDR video.
internal fun defaultTrueBlackBars(device: String): Boolean = device.equals("kirkwood", ignoreCase = true)

internal class PlaybackSettings(context: Context, val auraCore: AuraCoreClient? = null, val auraProfile: String = "p_admin", val preferences: () -> no.aura.box.AuraPlaybackPreferences = { no.aura.box.AuraPlaybackPreferences() }, private val storeExtensions: no.aura.box.AuraExtensions? = null,
    private val profileExtensions: no.aura.box.AuraExtensions? = null, val autoSync: () -> Boolean = { true }) {
    private val displayPreferences = context.getSharedPreferences("aura_video_output", 0)
    var trueBlackBars by mutableStateOf(displayPreferences.getBoolean("true_black_bars", defaultTrueBlackBars(android.os.Build.DEVICE)))
        private set

    fun updateTrueBlackBars(enabled: Boolean) {
        trueBlackBars = enabled
        displayPreferences.edit().putBoolean("true_black_bars", enabled).apply()
    }

    private val prefs = context.getSharedPreferences("aura_playback", 0)
    private val store = KeystoreUltraCodeStore(context)
    private val legacyStore = KeystoreUltraCodeStore(prefs)
    private fun activeCode() = store.load() ?: legacyStore.load()?.also {
        if (store.save(it)) legacyStore.clear()
    }
    var initialized by mutableStateOf(false)
        private set
    private val legacyUltraMax = no.aura.box.UltraMaxPluginState(prefs.getString("ultramax_enabled", null)?.toBooleanStrictOrNull()) {
        prefs.edit().putString("ultramax_enabled", it.toString()).commit()
    }
    val ultraMax get() = profileExtensions?.profileUltraMax ?: legacyUltraMax
    val connected get() = ultraMax.connected
    fun storeCanPlay(ref: TitleRef) = storeExtensions?.hasAuraStoreSourceFor(ref.key) == true
    fun videoSourceConnected(ref: TitleRef) = connected || storeCanPlay(ref) || storeExtensions?.hasAuraCoreMedia == true
    suspend fun coreSources(selection: PlaySelection): List<UltraStream> =
        storeExtensions?.coreMediaSources(selection.title, selection.ref.key, selection.season, selection.episode).orEmpty()
            .map { UltraStream(it.label, it.provider, Quality.detect("${it.height}p"), it.url) }
    val client = UltraMaxClient(UrlConnectionUltraHttp())

    suspend fun refresh() {
        if (profileExtensions == null) {
            ultraMax.configured = withContext(Dispatchers.IO) { activeCode() != null }
        } else {
            val enabled = prefs.getString("ultramax_enabled", null)?.toBooleanStrictOrNull()
            val code = withContext(Dispatchers.IO) { legacyStore.load()?.value }
            if ((enabled != null || code != null) && profileExtensions.importLegacyUltraMax(enabled, code)) {
                withContext(Dispatchers.IO) {
                    prefs.edit().remove("ultramax_enabled").apply()
                    legacyStore.clear()
                }
            }
        }
        initialized = true
    }

    suspend fun connect(raw: String): String {
        profileExtensions?.let { return it.connectProfileUltraMax(raw) }
        val code = UltraCode.parse(raw) ?: return t("Enter a valid UltraMax code.")
        if (client.verify(code) !is UltraResult.Ok) return t("Could not verify the UltraMax code.")
        val saved = withContext(Dispatchers.IO) { store.save(code) }
        if (saved) ultraMax.configured = true
        return if (saved) t("UltraMax is connected.") else "Kunne ikke lagre forbindelsen."
    }

    suspend fun disconnect() {
        profileExtensions?.let { return it.forgetProfileUltraMax() }
        withContext(Dispatchers.IO) { store.clear(); legacyStore.clear() }
        ultraMax.configured = false
    }

    suspend fun storeSources(ref: TitleRef, season: Int?, episode: Int?): List<UltraStream> {
        val store = storeExtensions ?: return emptyList()
        val imdb = (Catalog.details(ref) as? TmdbResult.Ok)?.value?.imdbId
        return store.auraStoreSources(ref.key, imdb, season, episode).map {
            UltraStream(it.label, it.provider, Quality.detect("${it.height}p"), it.url)
        }
    }

    suspend fun ultraSources(ref: TitleRef, season: Int?, episode: Int?): List<UltraStream> {
        if (!ultraMax.enabled) return emptyList()
        val code = if (profileExtensions == null) withContext(Dispatchers.IO) { activeCode() }
            else UltraCode.parse(profileExtensions.profileUltraMaxCode())
        if (code == null) return emptyList()
        val imdb = (Catalog.details(ref) as? TmdbResult.Ok)?.value?.imdbId
            ?.takeIf { UltraRoute.IMDB.matches(it) } ?: return emptyList()
        val route = if (ref.type == MediaType.MOVIE) UltraRoute.Movie(imdb)
        else UltraRoute.Episode(imdb, season?.takeIf { it in 1..999 } ?: return emptyList(),
            episode?.takeIf { it in 1..9999 } ?: return emptyList())
        return (client.streams(code, route) as? UltraResult.Ok)?.value.orEmpty()
    }

}

internal data class PlaySelection(
    val ref: TitleRef, val title: String, val season: Int?, val episode: Int?,
    val artwork: String? = null, val startMs: Long = 0, val startFraction: Float = 0f,
)

private fun isDisplayDolbyVisionSupported(context: Context): Boolean {
    val displays = context.getSystemService(android.hardware.display.DisplayManager::class.java)
    val activeDisplay = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
        runCatching { context.display }.getOrNull()
    } else null
    val display = activeDisplay ?: displays?.getDisplay(android.view.Display.DEFAULT_DISPLAY)
    return display?.hdrCapabilities?.supportedHdrTypes
        ?.contains(android.view.Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION) == true
}

private val dolbyVisionTag = Regex("""\b(?:DV|DOVI|Dolby[ ._-]+Vision)\b""", RegexOption.IGNORE_CASE)
private val hdrFallbackTag = Regex("""\b(?:HDR(?:10)?|HLG)\b""", RegexOption.IGNORE_CASE)

internal fun sortStreamsForDisplay(streams: List<UltraStream>, dvSupported: Boolean): List<UltraStream> {
    if (dvSupported) return streams
    // Format labels are hints. Try sources with a likely compatible format first, but keep all sources selectable.
    return streams.sortedBy { stream ->
        val description = "${stream.label} ${stream.detail}"
        dolbyVisionTag.containsMatchIn(description) && !hdrFallbackTag.containsMatchIn(description)
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun AuraBoxPlayer(
    selection: PlaySelection, settings: PlaybackSettings,
    serverSource: Pair<ServerMatch, ServerPlayback>?, syncScope: kotlinx.coroutines.CoroutineScope,
    transparentBars: Boolean = false, nextEpisode: (() -> Unit)? = null,
    openQueue: (() -> Unit)? = null, onEnded: () -> Unit = {}, close: () -> Unit,
) {
    val currentOnEnded by androidx.compose.runtime.rememberUpdatedState(onEnded)
    val context = LocalContext.current
    val dvSupported = remember { isDisplayDolbyVisionSupported(context) }
    val auraCore = settings.auraCore
    val coreMediaId = coreMediaId(selection.ref.key, selection.season, selection.episode)
    val history = LocalViewingHistory.current
    val simkl = LocalSimkl.current.takeIf { LocalProfiles.current?.active == "main" }
    val rating by produceState<no.aura.os.v2.tmdb.TmdbDetails?>(null, selection.ref) {
        value = (Catalog.details(selection.ref) as? no.aura.os.v2.tmdb.TmdbResult.Ok)?.value
    }
    val serverPlayback = LocalMediaServers.current?.service?.libraryPlayback
    var useServer by remember(serverSource) { mutableStateOf(serverSource != null && serverPlayback != null) }
    var streams by remember(selection) { mutableStateOf<List<UltraStream>?>(null) }
    var ultraPending by remember(selection) { mutableStateOf(settings.connected) }
    var storePending by remember(selection) { mutableStateOf(settings.storeCanPlay(selection.ref)) }
    var sourceIndex by remember(selection) { mutableIntStateOf(0) }
    var reloadSource by remember(selection) { mutableIntStateOf(0) }
    var playOnSwitch by remember(selection) { mutableStateOf(true) }
    val player = remember {
        ExoPlayer.Builder(context).setAudioAttributes(androidx.media3.common.AudioAttributes.DEFAULT, true).build().also { player ->
            val preferred = settings.preferences()
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .setPreferredAudioLanguage(preferred.audio.ifBlank { null })
                .setPreferredTextLanguage(preferred.subtitles.ifBlank { null })
                .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_TEXT, preferred.subtitles.isBlank())
                .setMaxVideoSize(Int.MAX_VALUE, preferred.height)
                .build()
        }
    }
    var resumePosition by remember { mutableLongStateOf(selection.startMs) }
    var fractionPending by remember { mutableStateOf(selection.startMs == 0L && selection.startFraction > 0f) }
    var hasFrame by remember(selection) { mutableStateOf(false) }
    var colorTransfer by remember(player) { mutableStateOf(player.videoFormat?.colorInfo?.colorTransfer) }
    val empty = !useServer && !ultraPending && !storePending && streams?.let { sourceIndex >= it.size } == true
    fun switchSource(index: Int) {
        if (player.currentPosition > 0) resumePosition = player.currentPosition
        playOnSwitch = player.playWhenReady
        sourceIndex = index
        reloadSource++
    }
    LaunchedEffect(selection, useServer) {
        if (useServer && serverSource != null && serverPlayback != null) {
            val (match, handle) = serverSource
            val factory = DataSource.Factory {
                ConfinedPlayerSource(handle) {
                    ConfinedMediaDataSource(handle) {
                        serverPlayback.streamHeaders(ServerProfile, match.account, handle)
                    }
                }
            }
            player.setMediaSource(ProgressiveMediaSource.Factory(factory)
                .createMediaSource(MediaItem.fromUri(handle.url)), if (fractionPending) 0L else resumePosition.takeIf { it > 0 } ?: handle.entry.resumeMs ?: 0L)
            player.prepare()
            player.play()
        } else {
            streams = sortStreamsForDisplay(settings.coreSources(selection), dvSupported)
        }
    }
    LaunchedEffect(useServer, streams, sourceIndex, ultraPending, storePending) {
        val sources = streams ?: return@LaunchedEffect
        if (useServer || sourceIndex < sources.size) return@LaunchedEffect
        when {
            ultraPending -> {
                val fallback = settings.ultraSources(selection.ref, selection.season, selection.episode)
                streams = sources + sortStreamsForDisplay(fallback, dvSupported)
                ultraPending = false
            }
            storePending -> {
                val fallback = settings.storeSources(selection.ref, selection.season, selection.episode)
                streams = sources + sortStreamsForDisplay(fallback, dvSupported)
                storePending = false
            }
        }
    }
    // Ambient mode must never start over a film or episode.
    DisposableEffect(Unit) {
        no.aura.box.VideoActivity.begin()
        onDispose { no.aura.box.VideoActivity.end() }
    }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() {
                colorTransfer = player.videoFormat?.colorInfo?.colorTransfer
                hasFrame = true
            }

            override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) {
                colorTransfer = player.videoFormat?.colorInfo?.colorTransfer
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY && fractionPending && player.duration > 0) {
                    fractionPending = false
                    player.seekTo((player.duration * selection.startFraction.coerceIn(0f, .95f)).toLong())
                }
                if (playbackState == Player.STATE_ENDED) {
                    history?.save(selection, player.currentPosition, player.duration, complete = true)
                    currentOnEnded()
                }
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (!isPlaying) history?.save(selection, player.currentPosition, player.duration)
            }
            override fun onPlayerError(error: PlaybackException) {
                if (player.currentPosition > 0) resumePosition = player.currentPosition
                if (useServer) useServer = false else {
                    playOnSwitch = true
                    sourceIndex++
                }
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            history?.save(selection, player.currentPosition, player.duration, player.playbackState == Player.STATE_ENDED)
            simkl?.playbackEnded(selection.ref, selection.season, selection.episode, player.currentPosition, player.duration)
            val position = player.currentPosition
            val duration = player.duration
            val completed = player.playbackState == Player.STATE_ENDED
            if (auraCore?.server != null && coreMediaId != null && settings.autoSync() && duration > 0 && position >= 5_000) {
                val status = if (completed || position.toDouble() / duration >= .95) "COMPLETED" else "PAUSED"
                syncScope.launch {
                    auraCore.syncProgress(coreMediaId, if (selection.season == null) "movie" else "tv", selection.title,
                        selection.season, selection.episode, position, duration, status, settings.auraProfile)
                }
            }
            // Tell AuraCore playback has stopped (no media), so cinema mode can run its "stopped" scene.
            if (auraCore?.server != null && coreMediaId != null) syncScope.launch {
                auraCore.publishRemoteState(mapOf("position_ms" to 0L, "duration_ms" to 0L, "is_playing" to false,
                    "hlc_timestamp" to System.currentTimeMillis()))
            }
            player.release()
        }
    }
    LaunchedEffect(streams, sourceIndex, reloadSource) {
        val url = streams?.getOrNull(sourceIndex)?.playUrl() ?: return@LaunchedEffect
        val item = MediaItem.Builder().setUri(url)
        val path = android.net.Uri.parse(url).path.orEmpty()
        when {
            path.endsWith(".m3u8", ignoreCase = true) -> item.setMimeType(MimeTypes.APPLICATION_M3U8)
            path.endsWith(".mpd", ignoreCase = true) -> item.setMimeType(MimeTypes.APPLICATION_MPD)
        }
        player.setMediaItem(item.build(), resumePosition)
        player.playWhenReady = playOnSwitch
        player.prepare()
    }
    LaunchedEffect(player, auraCore?.server, coreMediaId) {
        if (auraCore?.server == null || coreMediaId == null) return@LaunchedEffect
        var savedProgress: Pair<Long, Boolean>? = null
        var lastSavedAt = 0L
        var lastPlaying: Boolean? = null
        var previousPublished = 0L
        while (true) {
            val now = System.currentTimeMillis()
            val position = player.currentPosition.coerceAtLeast(0)
            val duration = player.duration.coerceAtLeast(0)
            val playing = player.isPlaying
            if (playing != lastPlaying || now - previousPublished >= 15_000) {
                auraCore.publishRemoteState(mapOf("media_id" to coreMediaId, "title" to selection.title,
                    "season" to selection.season, "episode" to selection.episode, "position_ms" to position,
                    "duration_ms" to duration, "is_playing" to playing, "hlc_timestamp" to now))
                lastPlaying = playing
                previousPublished = now
            }
            val completed = player.playbackState == Player.STATE_ENDED
            val progress = position to completed
            if (settings.autoSync() && duration > 0 && (completed || position >= 5_000) && savedProgress != progress &&
                (completed || !playing || now - lastSavedAt >= 10_000)) {
                if (auraCore.syncProgress(coreMediaId, if (selection.season == null) "movie" else "tv", selection.title,
                    selection.season, selection.episode, position, duration,
                    if (completed) "COMPLETED" else if (playing) "WATCHING" else "PAUSED", settings.auraProfile) is CoreResult.Ok) {
                    savedProgress = progress
                    lastSavedAt = now
                }
            }
            kotlinx.coroutines.delay(5_000)
        }
    }
    LaunchedEffect(player, auraCore?.server) {
        if (auraCore?.server == null) return@LaunchedEffect
        while (true) {
            val status = auraCore.remoteEvents { command ->
                if (auraCore.isOurDevice(command["target_device_id"])) withContext(Dispatchers.Main) {
                    when (command["action"]) {
                        "PAUSE" -> player.pause()
                        "RESUME" -> player.play()
                        "SEEK" -> {
                            val position = ((command["payload"] as? Map<*, *>)?.get("position_ms") as? Number)?.toLong()
                            if (position != null && player.duration > 0) player.seekTo(position.coerceIn(0, player.duration))
                        }
                    }
                }
            }
            if (status == 401 || status == 403) break
            kotlinx.coroutines.delay(2_000)
        }
    }
    LaunchedEffect(player) {
        while (true) {
            kotlinx.coroutines.delay(15_000)
            if (player.isPlaying) history?.save(selection, player.currentPosition, player.duration)
        }
    }
    val windowView = androidx.compose.ui.platform.LocalView.current
    var videoSurface by remember(player) { mutableStateOf<android.view.View?>(null) }
    if (android.os.Build.VERSION.SDK_INT >= 34 && transparentBars && defaultTrueBlackBars(android.os.Build.DEVICE)) {
        val hdrDataSpace = when (colorTransfer) {
            C.COLOR_TRANSFER_ST2084 -> android.hardware.DataSpace.DATASPACE_BT2020_PQ
            C.COLOR_TRANSFER_HLG -> android.hardware.DataSpace.DATASPACE_BT2020_HLG
            else -> null
        }
        val surface = videoSurface
        DisposableEffect(windowView, surface, hdrDataSpace) {
            val backdrop = if (surface != null && hdrDataSpace != null) {
                runCatching { createHdrBlackBackdrop(windowView, surface, hdrDataSpace) }.onFailure {
                    android.util.Log.w("AuraVideo", "Could not create the HDR backdrop", it)
                }.getOrNull()
            } else null
            onDispose { backdrop?.close() }
        }
    }
    LaunchedEffect(hasFrame) {
        if (hasFrame) {
            windowView.invalidate()
            windowView.rootView.postInvalidateOnAnimation()
        }
    }
    BackHandler(onBack = close)
    var resizeMode by remember { mutableIntStateOf(androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT) }
    Box(Modifier.fillMaxSize().then(if (transparentBars) Modifier else Modifier.background(Color.Black)), contentAlignment = Alignment.Center) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    videoSurface = videoSurfaceView
                    this.resizeMode = resizeMode
                    this.player = player
                    useController = false
                    keepScreenOn = true
                    isFocusable = false
                }
            },
            update = {
                val backdrop = if (transparentBars) android.graphics.Color.TRANSPARENT else android.graphics.Color.BLACK
                it.setBackgroundColor(backdrop)
                it.setShutterBackgroundColor(backdrop)
                it.findViewById<android.view.View>(androidx.media3.ui.R.id.exo_content_frame)?.setBackgroundColor(backdrop)
                if (it.resizeMode != resizeMode) it.resizeMode = resizeMode
                if (hasFrame) it.requestLayout()
            },
            modifier = Modifier.fillMaxSize(),
            onRelease = { it.player = null }
        )
        if (!hasFrame && !empty) {
            val artwork = selection.artwork ?: no.aura.os.v2.tmdb.TmdbImages.url(
                no.aura.os.v2.tmdb.TmdbImages.HERO, rating?.backdropPath ?: rating?.posterPath,
            )
            if (transparentBars) {
                // Keep the cover in a separate window so it cannot become the HDR window's backdrop.
                androidx.compose.ui.window.Popup(
                    alignment = Alignment.Center,
                    properties = androidx.compose.ui.window.PopupProperties(focusable = false, clippingEnabled = false),
                ) { no.aura.box.ui.VideoLoadingSplash("AuraOS", artwork) }
            } else {
                no.aura.box.ui.VideoLoadingSplash("AuraOS", artwork)
            }
        }
        if (empty) Text(no.aura.box.t("No source could be played."), color = Color.White)
        VideoControls(player, selection, streams.orEmpty(), sourceIndex,
            chapters = serverSource?.second?.chapters.orEmpty().takeIf { useServer }.orEmpty(),
            selectSource = ::switchSource, close = close, nextEpisode = nextEpisode, openQueue = openQueue, certification = rating?.certification.takeIf { hasFrame },
            descriptors = rating?.certificationDescriptors.orEmpty(),
            hasFrame = hasFrame,
            separateWindow = transparentBars,
            resizeMode = resizeMode,
            onSelectResizeMode = { resizeMode = it })
        Box(Modifier.align(Alignment.TopEnd).padding(18.dp)) {
        }
    }
}


// Media3 requests ranges through the same confined reader used by the legacy TV app.
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class ConfinedPlayerSource(
    private val handle: ServerPlayback, private val createReader: () -> ConfinedMediaDataSource,
) : BaseDataSource(true) {
    private var reader: ConfinedMediaDataSource? = null
    private var opened: DataSpec? = null
    private var position = 0L
    private var remaining = C.LENGTH_UNSET.toLong()

    override fun open(dataSpec: DataSpec): Long {
        if (dataSpec.uri != Uri.parse(handle.url)) throw IOException("Unexpected stream address")
        transferInitializing(dataSpec)
        reader = createReader()
        opened = dataSpec
        position = dataSpec.position
        remaining = dataSpec.length
        transferStarted(dataSpec)
        return remaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        val limit = if (remaining == C.LENGTH_UNSET.toLong()) length else minOf(remaining, length.toLong()).toInt()
        val count = (reader ?: throw IOException("Source is closed")).readAt(position, buffer, offset, limit)
        if (count > 0) {
            position += count
            if (remaining != C.LENGTH_UNSET.toLong()) remaining -= count
            bytesTransferred(count)
        }
        return count
    }

    override fun getUri(): Uri? = opened?.uri

    override fun close() {
        reader?.close()
        reader = null
        if (opened != null) {
            opened = null
            transferEnded()
        }
    }
}
