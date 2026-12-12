package no.aura.amp.desktop

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import no.aura.amp.desktop.core.DesktopStorage
import no.aura.amp.desktop.ui.components.ScreensaverWallpaper
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Image as SkiaImage
import org.jetbrains.skia.ImageInfo
import uk.co.caprica.vlcj.factory.MediaPlayerFactory
import uk.co.caprica.vlcj.player.base.MediaPlayer
import uk.co.caprica.vlcj.player.base.MediaPlayerEventAdapter
import uk.co.caprica.vlcj.player.embedded.EmbeddedMediaPlayer
import uk.co.caprica.vlcj.player.embedded.videosurface.CallbackVideoSurface
import uk.co.caprica.vlcj.player.embedded.videosurface.VideoSurfaceAdapters
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.BufferFormat
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.BufferFormatCallbackAdapter
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.RenderCallback
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.format.RV32BufferFormat
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.swing.SwingUtilities

/**
 * Pure-Compose muted, seamlessly looping MP4 live wallpaper renderer powered by libVLC's
 * [CallbackVideoSurface], composited cleanly BEHIND the Screensaver UI with zero AWT z-order issues.
 */
@Composable
fun DesktopLiveWallpaper(
    wallpaper: ScreensaverWallpaper,
    modifier: Modifier = Modifier,
) {
    val assetPath = wallpaper.assetPath ?: return
    var currentFrame by remember(assetPath) { mutableStateOf<ImageBitmap?>(null) }

    DisposableEffect(assetPath) {
        val engine = DesktopLiveWallpaperEngine(
            assetPath = assetPath,
            onFrame = { bmp -> currentFrame = bmp },
        )
        engine.start()
        onDispose {
            engine.dispose()
            currentFrame = null
        }
    }

    currentFrame?.let { bmp ->
        Image(
            bitmap = bmp,
            contentDescription = wallpaper.label,
            contentScale = ContentScale.Crop,
            modifier = modifier.fillMaxSize(),
        )
    }
}

/**
 * Isolated lifecycle controller for muted, looping MP4 wallpaper decoding via libVLC [CallbackVideoSurface].
 * Always duplicates and clears the shared vlcj [ByteBuffer] before reading so subsequent frames never drop.
 */
internal class DesktopLiveWallpaperEngine(
    private val assetPath: String,
    private val targetW: Int = 1280,
    private val targetH: Int = 720,
    private val factoryProvider: () -> MediaPlayerFactory? = { VlcRuntime.videoFactory },
    private val onFrame: (ImageBitmap) -> Unit = {},
    private val onRawFrame: ((ByteArray, Long) -> Unit)? = null,
) {
    private val disposed = AtomicBoolean(false)
    private val framePending = AtomicBoolean(false)
    private val renderedFrames = AtomicLong(0L)
    private val bufferLock = Any()

    private val rowBytes = targetW * 4
    private val byteCount = rowBytes * targetH
    private val stagingBytes = ByteArray(byteCount)
    private val drawBytes = ByteArray(byteCount)
    private val imageInfo = ImageInfo(targetW, targetH, ColorType.BGRA_8888, ColorAlphaType.OPAQUE)

    @Volatile
    private var mediaPlayer: EmbeddedMediaPlayer? = null

    @Volatile
    private var resolvedFile: File? = null

    val frameCount: Long
        get() = renderedFrames.get()

    val isDisposed: Boolean
        get() = disposed.get()

    fun start(): Boolean {
        if (disposed.get()) return false
        val videoFile = extractBundledWallpaper(assetPath) ?: return false
        resolvedFile = videoFile
        val factory = factoryProvider() ?: return false
        val player = runCatching { factory.mediaPlayers().newEmbeddedMediaPlayer() }.getOrNull() ?: return false
        mediaPlayer = player

        val surface = CallbackVideoSurface(
            object : BufferFormatCallbackAdapter() {
                override fun getBufferFormat(sourceWidth: Int, sourceHeight: Int): BufferFormat =
                    RV32BufferFormat(targetW, targetH)
            },
            object : RenderCallback {
                override fun lock(mediaPlayer: MediaPlayer) = Unit
                override fun unlock(mediaPlayer: MediaPlayer) = Unit
                override fun display(
                    mediaPlayer: MediaPlayer,
                    nativeBuffers: Array<ByteBuffer>,
                    bufferFormat: BufferFormat,
                    displayWidth: Int,
                    displayHeight: Int,
                ) {
                    if (disposed.get()) return
                    val buf = nativeBuffers.firstOrNull() ?: return
                    // vlcj reuses the same direct ByteBuffer across frames without resetting position.
                    val view = buf.duplicate()
                    view.clear()
                    if (view.remaining() < byteCount) return

                    synchronized(bufferLock) {
                        if (disposed.get()) return
                        view.get(stagingBytes, 0, byteCount)
                    }
                    val seq = renderedFrames.incrementAndGet()
                    onRawFrame?.let { listener ->
                        val copy = synchronized(bufferLock) { stagingBytes.copyOf() }
                        listener(copy, seq)
                    }

                    if (framePending.compareAndSet(false, true)) {
                        SwingUtilities.invokeLater {
                            framePending.set(false)
                            if (disposed.get()) return@invokeLater
                            synchronized(bufferLock) {
                                if (disposed.get()) return@invokeLater
                                System.arraycopy(stagingBytes, 0, drawBytes, 0, byteCount)
                            }
                            runCatching {
                                SkiaImage.makeRaster(imageInfo, drawBytes, rowBytes).use { skia ->
                                    onFrame(skia.toComposeImageBitmap())
                                }
                            }
                        }
                    }
                }
            },
            true,
            VideoSurfaceAdapters.getVideoSurfaceAdapter(),
        )

        player.events().addMediaPlayerEventListener(
            object : MediaPlayerEventAdapter() {
                override fun finished(mediaPlayer: MediaPlayer) {
                    if (disposed.get()) return
                    val f = resolvedFile ?: return
                    lifecycleExecutor.execute {
                        if (!disposed.get() && f.isFile) {
                            runCatching {
                                mediaPlayer.media().play(
                                    f.absolutePath,
                                    ":no-audio",
                                    ":input-repeat=65535",
                                )
                            }
                        }
                    }
                }
            }
        )

        return runCatching {
            player.videoSurface().set(surface)
            player.controls().repeat = true
            runCatching { player.audio().isMute = true }
            player.media().play(
                videoFile.absolutePath,
                ":no-audio",
                ":input-repeat=65535",
            )
            true
        }.getOrElse {
            dispose()
            false
        }
    }

    fun dispose() {
        if (!disposed.compareAndSet(false, true)) return
        val player = mediaPlayer
        mediaPlayer = null
        if (player != null) {
            lifecycleExecutor.execute {
                runCatching { player.controls().stop() }
                runCatching { player.release() }
            }
        }
    }

    companion object {
        private val lifecycleExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "auraamp-wallpaper-vlc").apply { isDaemon = true }
        }
    }
}

internal fun extractBundledWallpaper(assetPath: String): File? {
    val fileName = assetPath.substringAfterLast('/')
    if (fileName.isBlank()) return null
    val cacheDir = File(DesktopStorage.dataDir, "wallpapers").apply { mkdirs() }
    val target = File(cacheDir, fileName)
    if (target.isFile && target.length() > 10_000L) return target
    val stream = DesktopLiveWallpaperResourceAnchor::class.java.classLoader.getResourceAsStream(assetPath)
        ?: return null
    return runCatching {
        val staged = File(cacheDir, "$fileName.tmp")
        stream.use { input ->
            staged.outputStream().use { output -> input.copyTo(output) }
        }
        Files.move(staged.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        target
    }.getOrNull()
}

private object DesktopLiveWallpaperResourceAnchor
