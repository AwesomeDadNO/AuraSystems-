package no.aura.amp.desktop

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import no.aura.amp.desktop.audio.PlaybackStatus
import no.aura.amp.desktop.core.DesktopStorage
import no.aura.amp.desktop.model.TrackItem
import no.aura.amp.desktop.ui.components.ScreensaverWallpaper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.sin

class DesktopLiveWallpaperTest {
    @get:Rule
    val tempDir = TemporaryFolder()

    private fun frameDigest(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    @Test
    fun allBundledWallpaperAssetsResolveCleanlyAndMissingAssetHandledGracefully() {
        val isolated = tempDir.newFolder("wallpaper-assets")
        DesktopStorage.configure(isolated, deviceName = "WallpaperTestMac")

        for (wp in ScreensaverWallpaper.entries) {
            val path = wp.assetPath ?: continue
            val extracted = extractBundledWallpaper(path)
            assertTrue("Missing bundled wallpaper: $path", extracted != null && extracted.isFile && extracted.length() > 100_000L)
        }

        val missingEngine = DesktopLiveWallpaperEngine(assetPath = "wallpapers/nonexistent-test.mp4")
        assertFalse(missingEngine.start())
        missingEngine.dispose()
        assertTrue(missingEngine.isDisposed)
    }

    @Test
    fun ambientWallpapersAnimateAcrossMultipleFramesSwitchCleanlyAndCoexistWithMusic() {
        val isolated = tempDir.newFolder("wallpaper-runtime")
        DesktopStorage.configure(isolated, deviceName = "WallpaperRuntimeTest")

        assertNotNull("VlcRuntime.videoFactory must initialize with bundled libvlc", VlcRuntime.videoFactory)

        // 1. Start concurrent VlcAudioEngine music playback to verify wallpaper never interrupts audio.
        val wavFile = tempDir.newFile("ambient-music-test.wav")
        writeSineWav(wavFile, durationSec = 8)
        val audioEngine = VlcAudioEngine()
        audioEngine.setQueue(
            listOf(
                TrackItem(
                    id = "wav-1",
                    number = 1,
                    title = "Ambient Test Tone",
                    artist = "AuraTest",
                    album = "Diagnostics",
                    durationSec = 8,
                    artwork = no.aura.amp.desktop.model.DemoCatalog.artMonochrome,
                    localPath = wavFile.absolutePath,
                    origin = "local",
                )
            ),
            startIndex = 0,
            autoPlay = true,
        )
        runBlocking { delay(900) }
        assertEquals(PlaybackStatus.PLAYING, audioEngine.status.value)
        val posBefore = audioEngine.positionMs.value

        try {
            // 2. Test multiple live wallpapers + real frame changes over time + repeated entry/exit cleanup.
            val targets = listOf(
                ScreensaverWallpaper.SUNSET_TRAIN,
                ScreensaverWallpaper.SNOWFALL_FOREST,
                ScreensaverWallpaper.HYDRANGEAS_RAIN,
            )

            for (wp in targets) {
                val hashes = Collections.synchronizedSet(linkedSetOf<String>())
                val frameTimes = CopyOnWriteArrayList<Long>()
                val uiFrames = java.util.concurrent.atomic.AtomicInteger(0)
                val multiFrameLatch = CountDownLatch(15)

                val engine = DesktopLiveWallpaperEngine(
                    assetPath = wp.assetPath!!,
                    targetW = 320,
                    targetH = 180,
                    onFrame = { bmp ->
                        if (bmp.width == 320 && bmp.height == 180) uiFrames.incrementAndGet()
                    },
                    onRawFrame = { bytes, _ ->
                        hashes.add(frameDigest(bytes))
                        frameTimes.add(System.currentTimeMillis())
                        multiFrameLatch.countDown()
                    },
                )
                assertTrue("Failed to start live wallpaper ${wp.id}", engine.start())
                val received = multiFrameLatch.await(8, TimeUnit.SECONDS)
                assertTrue("Expected >=15 live frames for ${wp.id}, got ${engine.frameCount}", received)
                assertTrue("Expected distinct changing frames for ${wp.id}, saw ${hashes.size} unique hashes", hashes.size >= 4)
                assertTrue("Expected UI ImageBitmap frames delivered for ${wp.id}, saw ${uiFrames.get()}", uiFrames.get() >= 1)

                engine.dispose()
                assertTrue(engine.isDisposed)
                Thread.sleep(250)
            }

            // 3. Music must still be playing uninterrupted and advancing after 3 wallpaper enter/switch/exit cycles.
            assertEquals(PlaybackStatus.PLAYING, audioEngine.status.value)
            assertTrue("Expected music position to advance (${audioEngine.positionMs.value} > $posBefore)", audioEngine.positionMs.value > posBefore)
        } finally {
            audioEngine.release()
        }
    }

    private fun writeSineWav(file: File, durationSec: Int) {
        val sampleRate = 44_100
        val totalSamples = sampleRate * durationSec
        val pcmBytes = ByteArray(totalSamples * 2)
        val buf = ByteBuffer.wrap(pcmBytes).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until totalSamples) {
            val s = (sin(2.0 * PI * 440.0 * i / sampleRate) * 6000.0).toInt().toShort()
            buf.putShort(s)
        }
        val out = ByteArrayOutputStream()
        fun writeAscii(s: String) = out.write(s.toByteArray(Charsets.US_ASCII))
        fun writeIntLe(v: Int) = out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array())
        fun writeShortLe(v: Short) = out.write(ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort(v).array())

        writeAscii("RIFF")
        writeIntLe(36 + pcmBytes.size)
        writeAscii("WAVEfmt ")
        writeIntLe(16)
        writeShortLe(1)
        writeShortLe(1)
        writeIntLe(sampleRate)
        writeIntLe(sampleRate * 2)
        writeShortLe(2)
        writeShortLe(16)
        writeAscii("data")
        writeIntLe(pcmBytes.size)
        out.write(pcmBytes)
        file.writeBytes(out.toByteArray())
    }
}
