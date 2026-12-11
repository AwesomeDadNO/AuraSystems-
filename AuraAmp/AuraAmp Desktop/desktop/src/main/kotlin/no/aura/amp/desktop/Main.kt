package no.aura.amp.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.window.WindowDraggableArea
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import no.aura.amp.desktop.audio.PlaybackStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import no.aura.amp.desktop.core.AuraBoxNowPlayingPublisher
import no.aura.amp.desktop.core.CompanionShelf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import no.aura.amp.desktop.core.DesktopAuraCoreRepository
import no.aura.amp.desktop.core.DesktopAuraPlayGateway
import no.aura.amp.desktop.core.DesktopCatalogGateway
import no.aura.amp.desktop.core.DesktopEqualizerStore
import no.aura.amp.desktop.core.DesktopLyricsFetcher
import no.aura.amp.desktop.core.DesktopMediaServersGateway
import no.aura.amp.desktop.core.DesktopPlaylistStore
import no.aura.amp.desktop.core.DesktopSpotifyImportGateway
import no.aura.amp.desktop.core.DesktopTopWidgetStore
import no.aura.amp.desktop.core.DesktopUserProfileStore
import no.aura.amp.desktop.core.LocalAudioLoader
import no.aura.amp.desktop.theme.AuraColors
import no.aura.amp.desktop.ui.AuraAmpApp

fun main() {
    println("AuraSdkBridge: isNativeLoaded=${no.aura.sdk.AuraSdkBridge.isNativeLoaded} protocolVersion=${no.aura.sdk.AuraSdkBridge.protocolVersion()}")
    application {
    val windowState = rememberWindowState(size = DpSize(1360.dp, 860.dp))
    val isMac = remember { System.getProperty("os.name").startsWith("Mac", ignoreCase = true) }

    val audioEngine = remember { VlcAudioEngine() }
    val nowPlayingPublisher = remember { AuraBoxNowPlayingPublisher() }
    var companionShelf by remember { mutableStateOf(CompanionShelf()) }
    val auraCore = remember {
        val storage = no.aura.amp.desktop.core.DesktopStorage
        val vault = storage.vault("tailscale")
        val binaryName = if (System.getProperty("os.name").startsWith("Windows", true)) "auraamp-tailscale.exe" else "auraamp-tailscale"
        val tailnet = no.aura.connect.tailnet.AppTailnet(
            { desktopTailnetBinary(storage.dataDir, binaryName) },
            java.io.File(storage.dataDir, "tailscale"),
            vault::get,
            { name, value -> if (value == null) vault.remove(name) else vault.put(name, value) },
        )
        val broker = no.aura.connect.pairing.DesktopCoreBroker(no.aura.connect.pairing.AuraApp.Amp)
        val guard = no.aura.connect.guard.DesktopAuraGuardKeys(storage.dataDir, "amp").endpoint { base, port ->
            tailnet.dial(base, port) ?: broker.peerGuardRoute(base, port)
        }
        DesktopAuraCoreRepository(
            guardEndpoint = guard,
            tailnet = tailnet,
            guardedHello = DesktopAuraGuardHello.configured(),
            sharedCoreProfiles = no.aura.amp.desktop.core.DesktopSharedCoreProfileAdapter(no.aura.connect.pairing.SharedCoreProfileStore()),
            siblingBroker = no.aura.amp.desktop.core.DesktopCoreBrokerAdapter(broker),
        )
    }
    LaunchedEffect(auraCore) {
        auraCore.offerSiblingBroker()
        while (true) {
            auraCore.connectFromSibling()
            auraCore.ensureAuraGuard()
            kotlinx.coroutines.delay(30_000)
        }
    }
    val auraPlay = remember { DesktopAuraPlayGateway() }
    val catalog = remember { DesktopCatalogGateway() }
    val mediaServers = remember { DesktopMediaServersGateway() }
    val playlistStore = remember { DesktopPlaylistStore() }
    val userProfileStore = remember { DesktopUserProfileStore() }
    val topWidgetStore = remember { DesktopTopWidgetStore() }
    val equalizerStore = remember { DesktopEqualizerStore() }
    val spotifyImport = remember { DesktopSpotifyImportGateway() }
    val lyricsFetcher = remember { DesktopLyricsFetcher() }

    DisposableEffect(Unit) {
        onDispose {
            nowPlayingPublisher.clear()
            auraPlay.stop()
            audioEngine.release()
        }
    }

    Window(
        onCloseRequest = {
            auraPlay.stop()
            audioEngine.release()
            exitApplication()
        },
        state = windowState,
        title = "AuraAmp Desktop",
    ) {
        // Frameless transparent macOS titlebar matching AuraBox's desktop chrome
        SideEffect {
            window.minimumSize = java.awt.Dimension(980, 640)
            if (isMac) {
                window.background = java.awt.Color(AuraColors.BgTopLeft.toArgb())
                window.rootPane.putClientProperty("apple.awt.fullWindowContent", true)
                window.rootPane.putClientProperty("apple.awt.transparentTitleBar", true)
                window.rootPane.putClientProperty("apple.awt.windowTitleVisible", false)
            }
        }

        val localTrack by audioEngine.currentTrack.collectAsState()
        val localPos by audioEngine.positionMs.collectAsState()
        val localDur by audioEngine.durationMs.collectAsState()
        val localStatus by audioEngine.status.collectAsState()
        val connectedRemote by auraPlay.connectedDevice.collectAsState()
        val remoteState by auraPlay.remoteState.collectAsState()

        val isRemote = connectedRemote != null
        val nowTitle = if (isRemote) remoteState?.title.orEmpty() else localTrack?.title.orEmpty()
        val nowArtist = if (isRemote) remoteState?.artist.orEmpty() else localTrack?.artist.orEmpty()
        val nowDurationMs = if (isRemote) (remoteState?.durationMs ?: 0L) else localDur
        val nowPositionMs = if (isRemote) (remoteState?.positionMs ?: 0L) else localPos
        val nowPlaying = if (isRemote) {
            remoteState?.playing == true
        } else {
            localStatus == PlaybackStatus.PLAYING || localStatus == PlaybackStatus.BUFFERING
        }

        val nowArtwork = if (isRemote) remoteState?.coverUrl.orEmpty() else localTrack?.coverUrl.orEmpty()
        val livePosState by androidx.compose.runtime.rememberUpdatedState(nowPositionMs)
        val liveDurState by androidx.compose.runtime.rememberUpdatedState(nowDurationMs)
        LaunchedEffect(nowTitle, nowArtist, nowPlaying, nowArtwork, companionShelf) {
            withContext(Dispatchers.IO) {
                if (nowTitle.isBlank()) {
                    nowPlayingPublisher.clear()
                } else {
                    while (true) {
                        nowPlayingPublisher.publish(
                            title = nowTitle,
                            artist = nowArtist,
                            playing = nowPlaying,
                            artwork = nowArtwork,
                            shelf = companionShelf,
                            positionMs = livePosState,
                            durationMs = liveDurState,
                        )
                        delay(1_000)
                    }
                }
            }
        }

        LaunchedEffect(isRemote) {
            while (true) {
                val command = withContext(Dispatchers.IO) { nowPlayingPublisher.takeTransport() }
                when (command) {
                    "play" -> if (isRemote) auraPlay.play() else audioEngine.play()
                    "pause" -> if (isRemote) auraPlay.pause() else audioEngine.pause()
                    "next" -> if (isRemote) auraPlay.next() else audioEngine.next()
                    "previous" -> if (isRemote) auraPlay.previous() else audioEngine.previous()
                }
                delay(350)
            }
        }
        DesktopMediaKeys(
            title = nowTitle,
            artist = nowArtist,
            durationMs = nowDurationMs,
            positionMs = nowPositionMs,
            isPlaying = nowPlaying,
            onTogglePlay = { if (isRemote) auraPlay.togglePlay() else audioEngine.togglePlayPause() },
            onPlay = { if (isRemote) auraPlay.play() else audioEngine.play() },
            onPause = { if (isRemote) auraPlay.pause() else audioEngine.pause() },
            onNext = { if (isRemote) auraPlay.next() else audioEngine.next() },
            onPrevious = { if (isRemote) auraPlay.previous() else audioEngine.previous() },
        )

        Box(modifier = Modifier.fillMaxSize()) {
            AuraAmpApp(
                audioEngine = audioEngine,
                onCompanionShelf = { companionShelf = it },
                auraCore = auraCore,
                auraPlay = auraPlay,
                catalog = catalog,
                mediaServers = mediaServers,
                playlistStore = playlistStore,
                userProfileStore = userProfileStore,
                topWidgetStore = topWidgetStore,
                equalizerStore = equalizerStore,
                spotifyImport = spotifyImport,
                lyricsFetcher = lyricsFetcher,
                onPickLocalAudioFiles = LocalAudioLoader::pickLocalAudioFiles,
                onPickLocalAudioFolder = LocalAudioLoader::pickLocalAudioFolder,
                onPickProfilePhotoBase64 = no.aura.amp.desktop.core.DesktopProfilePhotoPicker::pickProfilePhotoBase64,
                onOpenExternalUrl = { url ->
                    runCatching {
                        val uri = java.net.URI(url)
                        if (java.awt.Desktop.isDesktopSupported() && java.awt.Desktop.getDesktop().isSupported(java.awt.Desktop.Action.BROWSE)) {
                            java.awt.Desktop.getDesktop().browse(uri)
                        } else if (isMac) {
                            ProcessBuilder("open", url).start()
                        }
                    }
                },
                screensaverWallpaperContent = { wp -> DesktopLiveWallpaper(wp) },
            )

            // Invisible top drag strip so the frameless macOS window can be dragged smoothly
            if (isMac && windowState.placement != WindowPlacement.Fullscreen) {
                WindowDraggableArea(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .height(22.dp),
                )
            }
        }
    }
    }
}

/** Compose's packaged resource copy can strip the source executable bit. */
private fun desktopTailnetBinary(data: java.io.File, name: String): java.io.File? = runCatching {
    val resources = System.getProperty("compose.application.resources.dir") ?: return null
    val bundled = java.io.File(resources, name).takeIf { it.isFile } ?: return null
    if (bundled.canExecute()) return bundled
    val directory = java.io.File(data, "tailnet-bin")
    check(directory.mkdirs() || directory.isDirectory)
    val target = java.io.File(directory, name)
    if (target.canExecute() && java.nio.file.Files.mismatch(target.toPath(), bundled.toPath()) == -1L) return target
    val staged = java.io.File.createTempFile("tailnet-", ".tmp", directory)
    try {
        bundled.copyTo(staged, overwrite = true)
        check(staged.setExecutable(true, true) || staged.canExecute())
        java.nio.file.Files.move(staged.toPath(), target.toPath(),
            java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        target.takeIf { it.canExecute() }
    } finally {
        staged.delete()
    }
}.getOrNull()
