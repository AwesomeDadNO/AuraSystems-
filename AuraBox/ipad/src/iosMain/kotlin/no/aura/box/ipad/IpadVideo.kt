@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)

package no.aura.box.ipad

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.UIKitInteropProperties
import androidx.compose.ui.viewinterop.UIKitView
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import no.aura.box.jvm.preferredVideoTrack
import no.aura.box.jvm.VideoSession
import no.aura.box.ui.VideoPlayerControls
import no.aura.box.ui.VideoCertification
import no.aura.box.t

/**
 * Video inside AuraBox on iPad: VLCKit draws into a native view under the Compose controls (touch: tap shows or hides
 * them). Starts on the session's first (automatic) source and moves on to the next when one fails, keeping the
 * position. Menus: audio/language, subtitles and source. Fullscreen hides AuraBox's menu.
 */
@Composable
internal fun IpadVideoView(bridge: NativeBridge, session: VideoSession, expanded: Boolean, onExpand: (Boolean) -> Unit, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var openingNext by remember(session) { mutableStateOf(false) }
    val next = session.nextEpisode
    var ended by remember(session) { mutableStateOf(false) }
    val playNext: (() -> Unit)? = next?.let { open -> {
        if (!openingNext) {
            openingNext = true
            scope.launch { try { open() } finally { openingNext = false } }
        }
    } }
    var index by remember(session) { mutableIntStateOf(0) }
    var failedAt by remember(session) { mutableIntStateOf(-1) }
    var resume by remember(session) { mutableLongStateOf(0L) }
    var message by remember(session) { mutableStateOf<String?>(t("Starting …")) }
    var playing by remember { mutableStateOf(false) }
    no.aura.box.RecordPlayback(playing, session.playbackMedium)
    val player = remember(session) {
        bridge.createPlayer().also { p ->
            p.setListener(object : NativePlayerListener {
                override fun playingChanged(playing: Boolean) { if (playing) message = null }
                override fun ended() { ended = true }
                override fun error() { failedAt = index }
            })
        }
    }
    DisposableEffect(player) {
        bridge.setVideoMode(true)
        onDispose { player.dispose(); bridge.setVideoMode(false) }
    }
    LaunchedEffect(failedAt) {
        if (failedAt >= 0 && failedAt == index) {
            resume = player.positionMs().coerceAtLeast(resume)
            if (session.canTry(index + 1)) { message = t("The source failed. Trying the next one …"); index++ }
            else message = t("No source could be played.")
        }
    }
    var preferenceAudioApplied by remember(session, index) { mutableStateOf(false) }
    var preferenceSubtitleApplied by remember(session, index) { mutableStateOf(false) }
    var loadedIndex by remember(session) { mutableIntStateOf(-1) }
    var sourceChapters by remember(session, index) { mutableStateOf(emptyList<no.aura.box.ui.EpisodeChapter>()) }
    LaunchedEffect(session, index) {
        val source = session.sourceAt(index)?.playback()
        if (source == null) {
            if (session.canTry(index + 1)) index++ else message = t("No source could be played.")
            return@LaunchedEffect
        }
        val url = source.url
        sourceChapters = source.chapters
        val start = resume
        ended = false
        player.load(url)
        player.play()
        loadedIndex = index
        if (start > 0) { delay(1500); player.seekTo(start) }
    }
    var time by remember { mutableLongStateOf(0L) }
    var length by remember(session) { mutableLongStateOf(0L) }
    LaunchedEffect(session, ended, playNext != null) {
        if (ended && playNext == null) onClose()
    }
    var controls by remember { mutableStateOf(true) }
    var lastTouch by remember { mutableLongStateOf(0L) }
    LaunchedEffect(player) {
        var shownFor = 0L
        while (true) {
            if (!ended) {
                val duration = player.durationMs()
                if (duration > 0) length = duration
                time = player.positionMs()
            }
            playing = player.playing()
            if (loadedIndex == index && playing) {
                if (!preferenceAudioApplied) {
                    val tracks = player.audioTracks().map { it.id to it.name }.filter { it.first >= 0 }
                    if (tracks.isNotEmpty()) {
                        preferredVideoTrack(tracks, session.audioLanguage)?.let { player.selectAudioTrack(it) }
                        preferenceAudioApplied = true
                    }
                }
                if (!preferenceSubtitleApplied) {
                    val tracks = player.subtitleTracks().map { it.id to it.name }.filter { it.first >= 0 }
                    if (tracks.isNotEmpty()) {
                        player.selectSubtitleTrack(preferredVideoTrack(tracks, session.subtitleLanguage) ?: -1)
                        preferenceSubtitleApplied = true
                    }
                }
            }
            shownFor = if (controls && playing) shownFor + 300 else 0
            if (shownFor > 4_000 && lastTouch >= 0) { controls = false; shownFor = 0 }
            delay(300)
        }
    }
    Box(Modifier.fillMaxSize().background(Color.Black)
        .clickable(MutableInteractionSource(), indication = null) { controls = !controls; lastTouch++ }) {
        UIKitView(
            factory = { player.videoView() },
            modifier = Modifier.fillMaxSize(),
            properties = UIKitInteropProperties(isInteractive = false, isNativeAccessibilityEnabled = false),
        )
        message?.let {
            Text(it, Modifier.align(Alignment.Center).background(Color(0xAA000000), RoundedCornerShape(12.dp)).padding(14.dp), color = Color.White)
        }
        VideoCertification(session.certification, session.certificationDescriptors, time,
            Modifier.align(Alignment.TopStart).padding(start = 22.dp, top = 92.dp))
        no.aura.box.ui.SmartEpisodeActions(session to index, if (ended) length else time, length, playing, ended,
            sourceChapters, session.smartPlayback, { player.seekTo(it) }, playNext.takeIf { loadedIndex == index },
            Modifier.align(Alignment.BottomEnd).navigationBarsPadding()
                .padding(end = 22.dp, bottom = if (controls) 120.dp else 32.dp))
        if (controls) {
            VideoPlayerControls(
                title = session.title, subtitle = session.subtitle, artwork = session.artwork,
                positionMs = time, durationMs = length, playing = playing,
                audioTracks = player.audioTracks().map { it.id to it.name }, selectedAudio = player.currentAudioTrack(),
                selectAudio = { preferenceAudioApplied = true; player.selectAudioTrack(it) },
                subtitleTracks = listOf(-1 to t("Off")) + player.subtitleTracks().filter { it.id >= 0 }.map { it.id to it.name },
                selectedSubtitle = player.currentSubtitleTrack(), selectSubtitle = { preferenceSubtitleApplied = true; player.selectSubtitleTrack(it) },
                sources = session.sources.mapIndexed { i, s -> "${i + 1}. " + listOf(s.quality, s.label, s.detail).filter(String::isNotBlank).joinToString(" · ").take(80) },
                selectedSource = index, selectSource = { i -> if (i != index) { resume = player.positionMs().coerceAtLeast(0); message = t("Switching source …"); index = i } },
                seekTo = { player.seekTo(it) },
                skipBack = { player.seekTo((player.positionMs() - 10_000).coerceAtLeast(0)) },
                togglePlay = { if (player.playing()) player.pause() else player.play() },
                skipForward = { player.seekTo(player.positionMs() + 10_000) }, close = onClose,
                nextEpisode = playNext,
                toggleFullscreen = { onExpand(!expanded) },
            )
        }
    }
}

/** A player menu (audio tracks, subtitles or sources): the current one is marked. */
@Composable
private fun TrackMenu(open: Boolean, setOpen: (Boolean) -> Unit, icon: ImageVector, label: String,
    items: () -> List<Pair<Int, String>>, current: () -> Int, choose: (Int) -> Unit) {
    Box {
        IconButton({ setOpen(true) }, Modifier.size(52.dp)) { Icon(icon, label, Modifier.size(28.dp), tint = Color.White) }
        DropdownMenu(open, { setOpen(false) }) {
            Text(label, Modifier.padding(horizontal = 14.dp, vertical = 6.dp), fontSize = 13.sp, color = Color.Gray)
            val list = remember(open) { runCatching(items).getOrDefault(emptyList()) }
            val selected = remember(open) { runCatching(current).getOrDefault(-2) }
            if (list.isEmpty()) DropdownMenuItem({ Text(t("Nothing to choose in this file.")) }, { setOpen(false) })
            list.forEach { (id, name) ->
                DropdownMenuItem({ Text((if (id == selected) "✓ " else "   ") + name.ifBlank { "#$id" }) }, { choose(id); setOpen(false) })
            }
        }
    }
}

private fun clock(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    fun two(v: Long) = v.toString().padStart(2, '0')
    return if (s >= 3600) "${s / 3600}:${two(s / 60 % 60)}:${two(s % 60)}" else "${s / 60}:${two(s % 60)}"
}
