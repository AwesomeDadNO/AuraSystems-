package no.aura.box.desktop

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import no.aura.box.ui.rememberVideoControlsVisibility
import no.aura.box.ui.videoControlsMouse
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.focusable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.window.WindowPlacement
import com.sun.jna.NativeLibrary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import no.aura.box.jvm.preferredVideoTrack
import no.aura.box.ui.VideoPlayerControls
import no.aura.box.ui.VideoCertification
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import uk.co.caprica.vlcj.binding.support.runtime.RuntimeUtil
import uk.co.caprica.vlcj.factory.MediaPlayerFactory
import uk.co.caprica.vlcj.factory.discovery.NativeDiscovery
import uk.co.caprica.vlcj.player.base.MediaPlayer
import uk.co.caprica.vlcj.player.base.MediaPlayerEventAdapter
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.BufferFormat
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.BufferFormatCallback
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.RenderCallback
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.format.RV32BufferFormat
import java.io.File
import java.nio.ByteBuffer

/**
 * libVLC for in-app video. A libVLC bundled with the app (`<app resources>/libvlc`, see desktop/libvlc/README.md)
 * is used first, otherwise an installed VLC is found by vlcj's discovery. Without libVLC, playback falls back to the
 * system's default player.
 */
internal object Vlc {
    val factory: MediaPlayerFactory? by lazy { createFactory() }

    fun createFactory(vararg options: String): MediaPlayerFactory? =
        runCatching {
            // Bundled libVLC: in the app's resources (.app/.msi/.deb) or next to the jar (portable zip).
            val jarDir = runCatching { File(Vlc::class.java.protectionDomain.codeSource.location.toURI()).parentFile }.getOrNull()
            val bundled = listOfNotNull(
                System.getProperty("compose.application.resources.dir")?.let { File(it, "libvlc") },
                jarDir?.let { File(it, "libvlc") },
            ).firstOrNull { it.isDirectory }
            if (bundled != null) {
                val lib = File(bundled, "lib").takeIf { it.isDirectory } ?: bundled
                NativeLibrary.addSearchPath(RuntimeUtil.getLibVlcLibraryName(), lib.absolutePath)
                NativeLibrary.addSearchPath(RuntimeUtil.getLibVlcCoreLibraryName(), lib.absolutePath)
                // macOS: libvlc links @rpath/libvlccore; loading libvlccore first satisfies it (as vlcj does for VLC.app).
                File(lib, "libvlccore.dylib").takeIf { it.isFile }?.let { NativeLibrary.getInstance(it.absolutePath) }
                // On Windows libVLC finds plugins/ next to libvlc.dll by itself.
                if (!System.getProperty("os.name").lowercase().contains("win"))
                    uk.co.caprica.vlcj.binding.lib.LibC.INSTANCE.setenv("VLC_PLUGIN_PATH", File(bundled, "plugins").absolutePath, 1)
                MediaPlayerFactory(null as NativeDiscovery?, "--no-video-title-show", "--quiet", *options)
            } else {
                if (!NativeDiscovery().discover()) return@runCatching null
                MediaPlayerFactory(null as NativeDiscovery?, "--no-video-title-show", "--quiet", *options)
            }
        }.onFailure { if (System.getProperty("aura.vlcDebug") != null) it.printStackTrace() }.getOrNull()

    val available get() = factory != null
}

/**
 * Video inside AuraBox's own window: libVLC frames are drawn by Skia into a Compose canvas, with Compose controls.
 * Starts on the session's first (automatic) source and moves on to the next when one fails, keeping the position.
 * Menus: audio/language, subtitles and source. Fullscreen covers the menu too and switches the window to fullscreen.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun VlcVideoView(factory: MediaPlayerFactory, session: no.aura.box.jvm.VideoSession, expanded: Boolean, onExpand: (Boolean) -> Unit, onClose: () -> Unit) {
    val video = remember(session) { VideoFrames() }
    var index by remember(session) { mutableIntStateOf(0) }
    var failedAt by remember(session) { mutableIntStateOf(-1) }
    var resume by remember(session) { mutableLongStateOf(session.startPositionMs) }
    var message by remember(session) { mutableStateOf<String?>(null) }
    val hasFrame by remember(video) { derivedStateOf { video.frame != 0 } }
    var exhausted by remember(session) { mutableStateOf(false) }
    var ended by remember(session) { mutableStateOf(false) }
    val player = remember(session) {
        factory.mediaPlayers().newEmbeddedMediaPlayer().also { mp ->
            mp.videoSurface().set(factory.videoSurfaces().newVideoSurface(video, video, true))
            mp.events().addMediaPlayerEventListener(object : MediaPlayerEventAdapter() {
                // libVLC thread: only flag the failure; the source change happens in composition.
                override fun error(mediaPlayer: MediaPlayer) { failedAt = index }
                override fun playing(mediaPlayer: MediaPlayer) { message = null; ended = false }
                override fun finished(mediaPlayer: MediaPlayer) { ended = true }
            })
        }
    }
    DisposableEffect(player) {
        onDispose {
            session.playbackEnded?.invoke(player.status().time(), player.status().length())
            player.controls().stop()
            player.release()
            MainWindow.fullscreen(false)
        }
    }
    LaunchedEffect(expanded) { MainWindow.fullscreen(expanded) }
    LaunchedEffect(failedAt) {
        if (failedAt >= 0 && failedAt == index) {
            resume = player.status().time().coerceAtLeast(resume)
            if (session.canTry(index + 1)) { message = no.aura.box.t("The source failed. Trying the next one …"); index++ }
            else { exhausted = true; message = no.aura.box.t("No source could be played.") }
        }
    }
    var sourceChapters by remember(session, index) { mutableStateOf(emptyList<no.aura.box.ui.EpisodeChapter>()) }
    LaunchedEffect(session, index) {
        exhausted = false
        val source = session.sourceAt(index)?.playback()
        if (source == null) {
            if (session.canTry(index + 1)) index++ else { exhausted = true; message = no.aura.box.t("No source could be played.") }
            return@LaunchedEffect
        }
        val url = source.url
        sourceChapters = source.chapters
        val start = resume
        player.media().play(url)
        if (start > 0) { delay(1500); player.controls().setTime(start) }
    }
    var audioApplied by remember(session, index) { mutableStateOf(false) }
    var subtitlesApplied by remember(session, index) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var openingNext by remember(session) { mutableStateOf(false) }
    val next: (() -> Unit)? = session.nextEpisode?.let { open ->
        { if (!openingNext) { openingNext = true; scope.launch { try { open() } finally { openingNext = false } } } }
    }
    var playing by remember { mutableStateOf(false) }
    no.aura.box.RecordPlayback(playing, session.playbackMedium)
    var time by remember { mutableLongStateOf(0L) }
    var length by remember { mutableLongStateOf(0L) }
    var chapters by remember(session, index) { mutableStateOf(emptyList<no.aura.box.ui.EpisodeChapter>()) }
    var chaptersRead by remember(session, index) { mutableStateOf(false) }
    var seekRevision by remember(session, index) { mutableIntStateOf(0) }
    fun seek(target: Long) {
        time = target
        seekRevision++
        player.controls().setTime(target)
    }
    var fractionPending by remember(session) { mutableStateOf(session.startPositionMs == 0L && session.startFraction > 0f) }
    LaunchedEffect(player, index) {
        while (true) {
            time = player.status().time(); length = player.status().length(); playing = player.status().isPlaying
            if (fractionPending && length > 0) {
                fractionPending = false
                player.controls().setTime((length * session.startFraction.coerceIn(0f, .95f)).toLong())
            } else if (playing) session.savePosition?.invoke(time, length)
            if (length > 0) {
                if (!chaptersRead && playing) {
                    chapters = player.chapters().descriptions().orEmpty().mapNotNull { chapter ->
                        val end = if (chapter.offset() in 0 until length && chapter.duration() in 1..(length - chapter.offset()))
                            chapter.offset() + chapter.duration() else return@mapNotNull null
                        no.aura.box.ui.EpisodeChapter(chapter.offset(), end, chapter.name().orEmpty())
                    }
                    chaptersRead = true
                }
                if (!audioApplied) {
                    val tracks = player.audio().trackDescriptions().map { it.id() to it.description() }.filter { it.first >= 0 }
                    if (tracks.isNotEmpty()) {
                        preferredVideoTrack(tracks, session.audioLanguage)?.let { player.audio().setTrack(it) }
                        audioApplied = true
                    }
                }
                if (!subtitlesApplied) {
                    val tracks = player.subpictures().trackDescriptions().map { it.id() to it.description() }
                    if (tracks.isNotEmpty() || playing && time > 1_000) {
                        player.subpictures().setTrack(preferredVideoTrack(tracks, session.subtitleLanguage) ?: -1)
                        subtitlesApplied = true
                    }
                }
            }
            delay(300)
        }
    }
    val controls = rememberVideoControlsVisibility(session)
    fun showControls() { controls.show() }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Box(Modifier.fillMaxSize().background(Color.Black)
        .videoControlsMouse(controls)
        .focusRequester(focus).focusable()
        .onPreviewKeyEvent {
            if (it.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
            if (it.key == Key.Escape || it.key == Key.Back) {
                if (controls.visible) controls.hide() else if (expanded) onExpand(false) else onClose()
                return@onPreviewKeyEvent true
            }
            showControls()
            when (it.key) {
                Key.Spacebar -> { if (playing) player.controls().pause() else player.controls().play(); true }
                Key.DirectionRight -> { player.controls().skipTime(10_000); true }
                Key.DirectionLeft -> { player.controls().skipTime(-10_000); true }
                Key.F -> { onExpand(!expanded); true }
                else -> false
            }
        }) {
        Canvas(Modifier.fillMaxSize()) {
            video.frame // read so each new frame redraws
            video.draw()?.let { img ->
                val scale = minOf(size.width / img.width, size.height / img.height)
                val w = img.width * scale; val h = img.height * scale
                drawImage(img, dstOffset = IntOffset(((size.width - w) / 2).toInt(), ((size.height - h) / 2).toInt()), dstSize = IntSize(w.toInt(), h.toInt()))
            }
        }
        Box(Modifier.fillMaxSize().clickable { controls.toggle() })
        if (!hasFrame && !exhausted) no.aura.box.ui.VideoLoadingSplash("AuraBox", session.artwork)
        message?.let { Text(it, Modifier.align(Alignment.Center).background(Color(0xAA000000), androidx.compose.foundation.shape.RoundedCornerShape(12.dp)).padding(14.dp), color = Color.White) }
        VideoCertification(session.certification.takeIf { hasFrame }, session.certificationDescriptors, time,
            Modifier.align(Alignment.TopStart).padding(start = 22.dp, top = 92.dp))
        no.aura.box.ui.SmartEpisodeActions(session to index, time, length, playing, ended, sourceChapters.ifEmpty { chapters },
            session.smartPlayback, ::seek, next.takeIf { hasFrame && !exhausted },
            Modifier.align(Alignment.BottomEnd).padding(end = 22.dp, bottom = if (controls.visible) 120.dp else 32.dp),
            seekRevision = seekRevision)
        if (controls.visible) VideoPlayerControls(
            title = session.title, subtitle = session.subtitle, artwork = session.artwork,
            positionMs = time, durationMs = length, playing = playing,
            audioTracks = player.audio().trackDescriptions().map { it.id() to it.description() },
            selectedAudio = player.audio().track(), selectAudio = { audioApplied = true; player.audio().setTrack(it) },
            subtitleTracks = listOf(-1 to no.aura.box.t("Off")) + player.subpictures().trackDescriptions().filter { it.id() >= 0 }.map { it.id() to it.description() },
            selectedSubtitle = player.subpictures().track(), selectSubtitle = { subtitlesApplied = true; player.subpictures().setTrack(it) },
            sources = session.sources.mapIndexed { i, s -> "${i + 1}. " + listOf(s.quality, s.label, s.detail).filter(String::isNotBlank).joinToString(" · ").take(80) },
            selectedSource = index, selectSource = { i -> if (i != index) { resume = player.status().time().coerceAtLeast(0); message = no.aura.box.t("Switching source …"); index = i } },
            seekTo = ::seek,
            skipBack = { seek((time - 10_000).coerceAtLeast(0L)) },
            togglePlay = { if (playing) player.controls().pause() else player.controls().play() },
            skipForward = { seek((time + 10_000).coerceAtMost(length.coerceAtLeast(time))) }, close = onClose,
            nextEpisode = next, toggleFullscreen = { onExpand(!expanded) },
            onOptionsChanged = { showControls() },
        )
    }
}

/** A player menu (audio tracks, subtitles or sources): the current one is marked. */
@Composable
private fun TrackMenu(open: Boolean, setOpen: (Boolean) -> Unit, icon: androidx.compose.ui.graphics.vector.ImageVector, label: String,
    items: () -> List<Pair<Int, String>>, current: () -> Int, choose: (Int) -> Unit) {
    Box {
        IconButton({ setOpen(true) }) { Icon(icon, label, tint = Color.White) }
        DropdownMenu(open, { setOpen(false) }) {
            Text(label, Modifier.padding(horizontal = 14.dp, vertical = 6.dp), fontSize = 13.sp, color = Color.Gray)
            val list = remember(open) { runCatching(items).getOrDefault(emptyList()) }
            val selected = remember(open) { runCatching(current).getOrDefault(-2) }
            if (list.isEmpty()) DropdownMenuItem({ Text(no.aura.box.t("Nothing to choose in this file.")) }, { setOpen(false) })
            list.forEach { (id, name) ->
                DropdownMenuItem({ Text((if (id == selected) "✓ " else "   ") + name.ifBlank { "#$id" }) }, { choose(id); setOpen(false) })
            }
        }
    }
}

/** The app's main window, so video fullscreen can switch the real window too. */
internal object MainWindow {
    var state: androidx.compose.ui.window.WindowState? = null
    private var before: WindowPlacement? = null
    fun fullscreen(on: Boolean) {
        val s = state ?: return
        if (on && s.placement != WindowPlacement.Fullscreen) { before = s.placement; s.placement = WindowPlacement.Fullscreen }
        else if (!on && s.placement == WindowPlacement.Fullscreen) s.placement = before ?: WindowPlacement.Floating
    }
}

internal fun clock(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

/** Receives libVLC frames (BGRA) and hands the newest one to Compose. */
private class VideoFrames : BufferFormatCallback, RenderCallback {
    private val lock = Any()
    private var width = 0
    private var height = 0
    private var pixels = ByteArray(0)
    private val bitmap = Bitmap()
    var frame by mutableIntStateOf(0)
        private set

    override fun getBufferFormat(sourceWidth: Int, sourceHeight: Int): BufferFormat {
        synchronized(lock) { width = sourceWidth; height = sourceHeight; pixels = ByteArray(sourceWidth * sourceHeight * 4) }
        return RV32BufferFormat(sourceWidth, sourceHeight)
    }
    override fun newFormatSize(bufferWidth: Int, bufferHeight: Int, displayWidth: Int, displayHeight: Int) {}
    override fun allocatedBuffers(buffers: Array<out ByteBuffer>) {}
    override fun lock(mediaPlayer: MediaPlayer) {}
    override fun unlock(mediaPlayer: MediaPlayer) {}
    override fun display(mediaPlayer: MediaPlayer, nativeBuffers: Array<out ByteBuffer>, bufferFormat: BufferFormat, displayWidth: Int, displayHeight: Int) {
        synchronized(lock) {
            val b = nativeBuffers[0]
            if (pixels.size != b.capacity()) return
            b.rewind(); b.get(pixels)
        }
        frame++
    }

    fun draw(): androidx.compose.ui.graphics.ImageBitmap? = synchronized(lock) {
        if (width == 0 || pixels.isEmpty()) return null
        if (bitmap.width != width || bitmap.height != height) bitmap.allocPixels(ImageInfo(width, height, ColorType.BGRA_8888, ColorAlphaType.OPAQUE))
        bitmap.installPixels(pixels)
        bitmap.asComposeImageBitmap()
    }
}
