package no.aura.launcher

import no.aura.box.t
import no.aura.box.ui.rememberVideoControlsVisibility
import no.aura.box.ui.videoControlsMouse

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import kotlinx.coroutines.delay
import no.aura.box.ui.VideoCertification
import no.aura.box.ui.VideoPlayerControls
import no.aura.os.v2.ultramax.UltraStream
import java.util.Locale

internal fun videoSourceLabel(index: Int, quality: String, name: String, detail: String): String =
    listOf(quality, name, detail.lineSequence().firstOrNull().orEmpty())
        .map { it.replace(Regex("https?://\\S+", RegexOption.IGNORE_CASE), "").trim() }
        .filter(String::isNotBlank).distinct().joinToString(" · ").take(82)
        .ifBlank { "Kilde" }.let { "${index + 1}. $it" }

internal fun seekVideoPosition(time: Long, offset: Long, duration: Long): Long =
    (time + offset).coerceIn(0L, duration.coerceAtLeast(0L))

private data class VideoTrack(val group: Tracks.Group?, val index: Int, val label: String, val enabled: Boolean = true)

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun VideoControls(player: Player, selection: PlaySelection, streams: List<UltraStream>, sourceIndex: Int,
    selectSource: (Int) -> Unit, close: () -> Unit, nextEpisode: (() -> Unit)?,
    certification: String? = null, descriptors: List<String> = emptyList(),
    chapters: List<no.aura.box.ui.EpisodeChapter> = emptyList(),
    hasFrame: Boolean, openQueue: (() -> Unit)? = null,
    separateWindow: Boolean,
    resizeMode: Int = androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT,
    onSelectResizeMode: ((Int) -> Unit)? = null) {
    var playing by remember(player) { mutableStateOf(player.isPlaying) }
    var playWhenReady by remember(player) { mutableStateOf(player.playWhenReady) }
    var playbackState by remember(player) { mutableIntStateOf(player.playbackState) }
    no.aura.box.RecordPlayback(playing, if (selection.ref.type == no.aura.os.v2.tmdb.MediaType.MOVIE)
        no.aura.box.PlaybackMedium.Movie else no.aura.box.PlaybackMedium.Series)
    var tracks by remember(player) { mutableStateOf(player.currentTracks) }
    var parameters by remember(player) { mutableStateOf(player.trackSelectionParameters) }
    var time by remember(player) { mutableLongStateOf(0L) }
    var duration by remember(player) { mutableLongStateOf(0L) }
    val controlsState = rememberVideoControlsVisibility(selection)
    val shown = controlsState.visible
    val play = remember { FocusRequester() }
    val wake = remember { FocusRequester() }

    var seekRevision by remember(player) { mutableIntStateOf(0) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
            override fun onPlayWhenReadyChanged(ready: Boolean, reason: Int) { playWhenReady = ready }
            override fun onPlaybackStateChanged(state: Int) { playbackState = state }
            override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
                time = newPosition.positionMs
                seekRevision++
            }
            override fun onTracksChanged(updated: Tracks) { tracks = updated }
            override fun onTrackSelectionParametersChanged(value: androidx.media3.common.TrackSelectionParameters) { parameters = value }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }
    val showCertification = !certification.isNullOrBlank() && time < 20_000L
    val needsPosition = shown || showCertification || nextEpisode != null || chapters.isNotEmpty()
    LaunchedEffect(player, needsPosition) {
        if (!needsPosition) return@LaunchedEffect
        while (true) {
            time = player.currentPosition.coerceAtLeast(0L)
            duration = player.duration.coerceAtLeast(0L)
            delay(250)
        }
    }
    val store = no.aura.box.LocalPlatform.current.store
    val profileId = LocalProfiles.current?.active ?: "main"
    val smartPlayback = remember(store, profileId, selection) {
        no.aura.box.ui.SmartPlaybackSettings.load(store, "smartPlayback.$profileId.")
    }
    val nextFocus = remember { FocusRequester() }
    var cueFocused by remember { mutableStateOf(false) }
    LaunchedEffect(shown) {
        if (!shown) {
            withFrameNanos { }
            wake.requestFocus()
        }
    }

    fun seek(position: Long) {
        if (player.isCurrentMediaItemSeekable) player.seekTo(seekVideoPosition(position, 0, duration))
        controlsState.show()
    }
    fun choices(type: Int): List<VideoTrack> = buildList {
        add(VideoTrack(null, 0, "Automatisk"))
        if (type == C.TRACK_TYPE_TEXT) add(VideoTrack(null, 0, t("Off"), enabled = false))
        tracks.groups.filter { it.type == type }.forEach { group ->
            repeat(group.length) { index ->
                if (group.isTrackSupported(index)) {
                    val format = group.getTrackFormat(index)
                    val language = format.language?.takeUnless { it == "und" }?.let {
                        Locale.forLanguageTag(it).getDisplayName(Locale.forLanguageTag("nb")).replaceFirstChar(Char::uppercase)
                    }
                    val label = listOfNotNull(language, format.label).distinct().joinToString(" · ").ifBlank { t("Unknown language") }
                    add(VideoTrack(group, index, label))
                }
            }
        }
    }
    fun selected(options: List<VideoTrack>, type: Int) = when {
        type in parameters.disabledTrackTypes -> options.indexOfFirst { !it.enabled }
        else -> options.indexOfFirst { it.group?.isTrackSelected(it.index) == true }.coerceAtLeast(0)
    }
    fun changeTrack(options: List<VideoTrack>, type: Int, index: Int) {
        val option = options.getOrNull(index) ?: return
        val builder = player.trackSelectionParameters.buildUpon().clearOverridesOfType(type)
            .setTrackTypeDisabled(type, !option.enabled)
        option.group?.let { builder.setOverrideForType(TrackSelectionOverride(it.mediaTrackGroup, option.index)) }
        player.trackSelectionParameters = builder.build()
    }
    val audio = remember(tracks) { choices(C.TRACK_TYPE_AUDIO) }
    val text = remember(tracks) { choices(C.TRACK_TYPE_TEXT) }
    val audioLabels = remember(audio) { audio.mapIndexed { index, track -> index to track.label } }
    val subtitleLabels = remember(text) { text.mapIndexed { index, track -> index to track.label } }
    val sourceLabels = remember(streams) {
        streams.mapIndexed { index, source -> videoSourceLabel(index, source.quality.label, source.label, source.detail) }
    }
    val resizeOptions = remember {
        listOf(
            androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT to "Tilpass (Original)",
            androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM to "Fyll skjerm (Zoom - ingen stolper)",
            androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FILL to "Strekk (16:9)"
        )
    }
    val view = LocalView.current
    LaunchedEffect(shown, resizeMode) {
        // Redraw the overlay after visibility or native video surface geometry changes.
        view.invalidate()
        view.rootView.postInvalidateOnAnimation()
    }
    fun selectFormat(mode: Int) {
        val choose = onSelectResizeMode ?: return
        if (mode == resizeMode) return
        choose(mode)
        controlsState.show()
    }
    val handleKey: (KeyEvent) -> Boolean = handleKey@{ event ->
        if (event.key == Key.Back || event.key == Key.Escape) {
            if (event.type == KeyEventType.KeyUp) { if (shown) controlsState.hide() else close() }
            true
        } else if (event.type != KeyEventType.KeyDown) false
        else if (event.key == Key.MediaPlayPause) {
            if (player.playWhenReady) player.pause() else {
                if (player.playbackState == Player.STATE_ENDED) player.seekTo(0L)
                player.play()
            }
            controlsState.show()
            true
        } else if (event.key == Key.MediaPlay) {
            if (player.playbackState == Player.STATE_ENDED) player.seekTo(0L)
            player.play()
            controlsState.show()
            true
        } else if (event.key == Key.MediaPause) {
            player.pause()
            controlsState.show()
            true
        } else if (event.key == Key.MediaRewind) {
            seek(seekVideoPosition(player.currentPosition.coerceAtLeast(0L), -10_000L, player.duration.coerceAtLeast(0L)))
            controlsState.show()
            true
        } else if (event.key == Key.MediaFastForward) {
            seek(seekVideoPosition(player.currentPosition.coerceAtLeast(0L), 10_000L, player.duration.coerceAtLeast(0L)))
            controlsState.show()
            true
        } else if (event.key in setOf(Key.Menu, Key.F) && onSelectResizeMode != null) {
            if (event.nativeKeyEvent.repeatCount > 0) return@handleKey true
            val next = when (resizeMode) {
                androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT -> androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FILL
                else -> androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT
            }
            selectFormat(next)
            true
        }
        else if (!shown && !cueFocused && event.key in setOf(Key.DirectionCenter, Key.DirectionUp, Key.DirectionDown, Key.DirectionLeft, Key.DirectionRight, Key.Enter)) {
            controlsState.show()
            true
        } else {
            if (!cueFocused) controlsState.show()
            false
        }
    }
    val controls: @Composable () -> Unit = {
        LaunchedEffect(Unit) {
            withFrameNanos { }
            play.requestFocus()
        }
        Box(Modifier.fillMaxSize()) {
        VideoPlayerControls(
            title = selection.title, subtitle = selection.episode?.let { "S${selection.season} · E$it" }, artwork = selection.artwork,
            positionMs = time, durationMs = duration, playing = playing,
            audioTracks = audioLabels,
            selectedAudio = selected(audio, C.TRACK_TYPE_AUDIO),
            selectAudio = { changeTrack(audio, C.TRACK_TYPE_AUDIO, it) },
            subtitleTracks = subtitleLabels,
            selectedSubtitle = selected(text, C.TRACK_TYPE_TEXT),
            selectSubtitle = { changeTrack(text, C.TRACK_TYPE_TEXT, it) },
            sources = sourceLabels,
            selectedSource = sourceIndex, selectSource = selectSource,
            aspectRatioOptions = resizeOptions,
            selectedAspectRatio = resizeMode,
            onSelectAspectRatio = onSelectResizeMode?.let { ::selectFormat },
            seekTo = ::seek, skipBack = { seek(seekVideoPosition(time, -10_000L, duration)) },
            skipForward = { seek(seekVideoPosition(time, 10_000L, duration)) },
            togglePlay = {
                if (player.playWhenReady) player.pause()
                else {
                    if (player.playbackState == Player.STATE_ENDED) player.seekTo(0L)
                    player.play()
                }
                controlsState.show()
            },
            close = close, nextEpisode = nextEpisode, openQueue = openQueue, playButtonModifier = Modifier.focusRequester(play),
            onOptionsChanged = { controlsState.show() },
        )
        }
    }
    Box(Modifier.fillMaxSize().videoControlsMouse(controlsState).onPreviewKeyEvent(handleKey)) {
        VideoCertification(certification, descriptors, time, Modifier.align(Alignment.TopStart).padding(start = 22.dp, top = 92.dp))
        Box(Modifier.fillMaxSize().focusRequester(wake).clickable { controlsState.toggle() })
        no.aura.box.ui.SmartEpisodeActions(
            selection to sourceIndex, time, duration, playing, playbackState == Player.STATE_ENDED, chapters,
            smartPlayback, { if (player.isCurrentMediaItemSeekable) player.seekTo(it) },
            nextEpisode.takeIf { hasFrame && player.playerError == null },
            Modifier.align(Alignment.BottomEnd).padding(end = 22.dp, bottom = if (shown) 120.dp else 32.dp)
                .onFocusChanged { cueFocused = it.hasFocus }
                .focusGroup(),
            nextModifier = Modifier.focusRequester(nextFocus),
            seekRevision = seekRevision,
            preferredFocus = nextFocus.takeUnless { shown },
            onDismissFocus = { if (!shown) runCatching { wake.requestFocus() } },
        )
        when {
            !shown -> Unit
            separateWindow -> Popup(
                alignment = Alignment.Center,
                onDismissRequest = { controlsState.hide() },
                properties = PopupProperties(focusable = true, dismissOnClickOutside = false, clippingEnabled = false),
            ) {
                Box(Modifier.fillMaxSize().videoControlsMouse(controlsState).onPreviewKeyEvent(handleKey)) {
                    Box(Modifier.fillMaxSize().clickable { controlsState.hide() })
                    controls()
                }
            }
            else -> controls()
        }
    }
}
