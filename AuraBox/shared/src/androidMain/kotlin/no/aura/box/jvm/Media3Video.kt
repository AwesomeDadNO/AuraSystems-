package no.aura.box.jvm

import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.*
import no.aura.box.ui.rememberVideoControlsVisibility
import no.aura.box.ui.videoControlsMouse
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import no.aura.box.t
import no.aura.box.ui.VideoPlayerControls
import no.aura.box.ui.VideoCertification
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Video on Android with Media3 (+ FFmpeg audio). Starts on the session's first (automatic) source and moves to the next
 * one, keeping the position, when a source fails. AuraBox draws the same audio, subtitle, source and transport controls
 * used by the desktop/iPad player.
 */
@OptIn(UnstableApi::class)
@Composable
internal fun Media3VideoPlayer(session: VideoSession, expanded: Boolean, onExpand: (Boolean) -> Unit, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var openingNext by remember(session) { mutableStateOf(false) }
    val playNext: (() -> Unit)? = session.nextEpisode?.let { open -> {
        if (!openingNext) {
            openingNext = true
            scope.launch { try { open() } finally { openingNext = false } }
        }
    } }
    val context = LocalContext.current
    val player = remember(session) { newPlayer(context) }
    var fractionPending by remember(session) { mutableStateOf(session.startPositionMs == 0L && session.startFraction > 0f) }
    var index by remember(session) { mutableIntStateOf(0) }
    var resume by remember(session) { mutableLongStateOf(session.startPositionMs) }
    var message by remember(session) { mutableStateOf<String?>(null) }
    var hasFrame by remember(session) { mutableStateOf(false) }
    var exhausted by remember(session) { mutableStateOf(false) }
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }
    var playing by remember { mutableStateOf(false) }
    var ended by remember(player) { mutableStateOf(false) }
    var seekRevision by remember(player) { mutableIntStateOf(0) }
    no.aura.box.RecordPlayback(playing, session.playbackMedium)
    var refresh by remember { mutableIntStateOf(0) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() { hasFrame = true }
            override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
                position = newPosition.positionMs
                seekRevision++
            }

            override fun onPlayerError(error: PlaybackException) {
                if (player.currentPosition > 0) resume = player.currentPosition
                // The player's own error code goes with the message, so a failure can be told apart: refused by the
                // server (IO_BAD_HTTP_STATUS), no connection (IO_NETWORK_…), or a format the device cannot decode.
                val code = " (" + error.errorCodeName.removePrefix("ERROR_CODE_") + ")"
                android.util.Log.w("AuraVideo", "playback failed: ${error.errorCodeName}", error)
                if (session.canTry(index + 1)) { index++; message = t("The source failed. Trying the next one …") + code }
                else { exhausted = true; message = t("No source could be played.") + code }
            }
            override fun onPlaybackStateChanged(state: Int) {
                ended = state == Player.STATE_ENDED
                if (state == Player.STATE_READY) {
                    message = null
                    if (fractionPending && player.duration > 0) {
                        fractionPending = false
                        player.seekTo((player.duration * session.startFraction.coerceIn(0f, .95f)).toLong())
                    }
                }
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            session.playbackEnded?.invoke(player.currentPosition, player.duration)
            player.release()
        }
    }
    var sourceChapters by remember(session, index) { mutableStateOf(emptyList<no.aura.box.ui.EpisodeChapter>()) }
    LaunchedEffect(session, index) {
        exhausted = false
        val source = session.sourceAt(index)?.playback()
        if (source == null) {
            if (session.canTry(index + 1)) index++ else { exhausted = true; message = t("No source could be played.") }
            return@LaunchedEffect
        }
        val url = source.url
        sourceChapters = source.chapters
        val item = MediaItem.Builder().setUri(url)
        val path = android.net.Uri.parse(url).path.orEmpty()
        if (path.endsWith(".m3u8", true)) item.setMimeType(MimeTypes.APPLICATION_M3U8)
        if (path.endsWith(".mpd", true)) item.setMimeType(MimeTypes.APPLICATION_MPD)
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .setPreferredAudioLanguage(session.audioLanguage)
            .setPreferredTextLanguage(session.subtitleLanguage)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, session.subtitleLanguage == null)
            .build()
        player.setMediaItem(item.build(), resume)
        player.prepare()
        player.play()
    }
    LaunchedEffect(player) {
        while (true) {
            position = player.currentPosition.coerceAtLeast(0)
            duration = player.duration.takeIf { it != C.TIME_UNSET }?.coerceAtLeast(0) ?: 0L
            playing = player.isPlaying
            if (playing) session.savePosition?.invoke(position, duration)
            refresh++
            delay(250)
        }
    }
    val controls = rememberVideoControlsVisibility(session)
    val inputFocus = remember { FocusRequester() }
    LaunchedEffect(controls.visible) { if (!controls.visible) inputFocus.requestFocus() }
    androidx.activity.compose.BackHandler {
        if (controls.visible) controls.hide() else if (expanded) onExpand(false) else onClose()
    }
    @Suppress("UNUSED_VARIABLE") val tracksRefresh = refresh
    val audioGroups = player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
    val textGroups = player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }
    val audioOptions = audioGroups.flatMapIndexed { groupIndex, group ->
        (0 until group.length).map { trackIndex ->
            val format = group.getTrackFormat(trackIndex)
            (groupIndex * 100 + trackIndex) to (format.label?.takeIf(String::isNotBlank) ?: format.language?.takeIf(String::isNotBlank) ?: t("Audio track %s", trackIndex + 1))
        }
    }
    val textOptions = listOf(-1 to t("Off")) + textGroups.flatMapIndexed { groupIndex, group ->
        (0 until group.length).map { trackIndex ->
            val format = group.getTrackFormat(trackIndex)
            (groupIndex * 100 + trackIndex) to (format.label?.takeIf(String::isNotBlank) ?: format.language?.takeIf(String::isNotBlank) ?: t("Subtitle %s", trackIndex + 1))
        }
    }
    fun selectedIndex(groups: List<androidx.media3.common.Tracks.Group>): Int {
        groups.forEachIndexed { gi, group -> for (ti in 0 until group.length) if (group.isTrackSelected(ti)) return gi * 100 + ti }
        return -1
    }
    fun selectTrack(groups: List<androidx.media3.common.Tracks.Group>, type: Int, id: Int) {
        if (id < 0) {
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .clearOverridesOfType(type).setTrackTypeDisabled(type, true).build()
        } else {
            val group = groups.getOrNull(id / 100) ?: return
            val track = id % 100
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(type, false).clearOverridesOfType(type)
                .addOverride(TrackSelectionOverride(group.mediaTrackGroup, track)).build()
        }
    }
    Box(Modifier.fillMaxSize().background(Color.Black).videoControlsMouse(controls)
        .focusRequester(inputFocus).focusable().onPreviewKeyEvent {
            if (it.type != KeyEventType.KeyDown) false
            else if (it.key == Key.DirectionUp && !controls.visible) { controls.show(); true }
            else if (it.key == Key.Escape) {
                if (controls.visible) controls.hide() else if (expanded) onExpand(false) else onClose()
                true
            }
            else { if (controls.visible) controls.show(); false }
        }) {
        AndroidView({ PlayerView(it).apply {
            setBackgroundColor(android.graphics.Color.BLACK)
            setShutterBackgroundColor(android.graphics.Color.BLACK)
            this.player = player; useController = false; keepScreenOn = true
        } }, Modifier.fillMaxSize())
        Box(Modifier.fillMaxSize().clickable { controls.toggle() })
        if (!hasFrame && !exhausted) no.aura.box.ui.VideoLoadingSplash("AuraBox", session.artwork)
        VideoCertification(session.certification.takeIf { hasFrame }, session.certificationDescriptors, position,
            Modifier.align(Alignment.TopStart).padding(start = 22.dp, top = 92.dp))
        if (controls.visible) VideoPlayerControls(
            title = session.title, subtitle = session.subtitle, artwork = session.artwork,
            positionMs = position, durationMs = duration, playing = playing,
            audioTracks = audioOptions, selectedAudio = selectedIndex(audioGroups),
            selectAudio = { selectTrack(audioGroups, C.TRACK_TYPE_AUDIO, it) },
            subtitleTracks = textOptions, selectedSubtitle = selectedIndex(textGroups),
            selectSubtitle = { selectTrack(textGroups, C.TRACK_TYPE_TEXT, it) },
            sources = session.sources.mapIndexed { i, s -> "${i + 1}. " + listOf(s.quality, s.label, s.detail).filter(String::isNotBlank).joinToString(" · ").take(80) },
            selectedSource = index, selectSource = { i -> if (i != index) { resume = player.currentPosition.coerceAtLeast(0); message = t("Switching source …"); index = i } },
            seekTo = { player.seekTo(it.coerceIn(0L, duration.coerceAtLeast(0))) },
            skipBack = { player.seekTo((player.currentPosition - 10_000).coerceAtLeast(0)) },
            togglePlay = { if (player.isPlaying) player.pause() else player.play() },
            skipForward = { player.seekTo((player.currentPosition + 10_000).coerceAtMost(duration.takeIf { it > 0 } ?: Long.MAX_VALUE)) },
            close = onClose,
            nextEpisode = playNext,
            toggleFullscreen = { onExpand(!expanded) },
        )
        no.aura.box.ui.SmartEpisodeActions(session to index, position, duration, playing, ended, sourceChapters,
            session.smartPlayback, { player.seekTo(it) }, playNext.takeIf { hasFrame && !exhausted },
            Modifier.align(Alignment.BottomEnd).padding(end = 22.dp, bottom = if (controls.visible) 120.dp else 32.dp),
            seekRevision = seekRevision)
        message?.let { Text(it, Modifier.align(Alignment.Center).clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp)).background(Color(0xAA000000)).padding(14.dp), color = Color.White) }
    }
}
