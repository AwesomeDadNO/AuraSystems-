package com.aura.amp

import com.aura.amp.player.AudioPlayerManager
import com.aura.amp.player.RepeatMode
import com.aura.amp.sonos.AndroidSonosBridge
import com.aura.amp.ui.model.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import no.aura.connect.modules.play.AuraPlayModule
import no.aura.connect.modules.play.PlayAction
import no.aura.connect.modules.play.PlayCommand
import no.aura.connect.modules.play.PlayMediaItem
import no.aura.connect.modules.play.PlaybackState
import no.aura.connect.modules.play.RepeatModeWire

/**
 * AuraPlay receiver on the phone backed by the unified [AuraPlayModule] (`play.*`).
 * Any paired desktop, TV, tablet, or phone can cast music here and steer playback.
 */
object AuraPlayReceiver {
    private val scope = CoroutineScope(Dispatchers.Main)
    private var started = false
    private var watcher: Job? = null

    fun start(deviceId: String, playModule: AuraPlayModule) {
        if (started) return
        started = true

        scope.launch {
            playModule.incomingCasts.collect { event ->
                val req = event.request
                if (req.items.isEmpty()) return@collect
                if (AuraConnectManager.isCasting) AuraConnectManager.playOnPhone(handBack = false)
                val tracks = req.items.map { it.toTrack() }
                val startIdx = req.startIndex.coerceIn(0, tracks.lastIndex)
                AudioPlayerManager.playQueue(tracks, startIdx, null, req.positionMs.coerceAtLeast(0L))
                playModule.publishState(currentPlaybackState(deviceId), targetId = event.senderId)
            }
        }

        scope.launch {
            playModule.incomingCommands.collect { event ->
                applyCommand(event.command)
                playModule.publishState(currentPlaybackState(deviceId), targetId = event.senderId)
            }
        }

        watcher = scope.launch {
            combine(
                AudioPlayerManager.currentTrack,
                AudioPlayerManager.isPlaying,
                AudioPlayerManager.queue,
                AudioPlayerManager.shuffle,
                AudioPlayerManager.repeatMode,
            ) { t, p, q, s, r -> listOf(t?.id, p, q.size, s, r) }
                .distinctUntilChanged()
                .collect { playModule.publishState(currentPlaybackState(deviceId)) }
        }

        scope.launch {
            while (isActive) {
                delay(5_000)
                if (AudioPlayerManager.isPlaying.value) {
                    playModule.publishState(currentPlaybackState(deviceId))
                }
            }
        }
    }

    private fun applyCommand(cmd: PlayCommand) {
        when (cmd.action) {
            PlayAction.PLAY -> if (!AudioPlayerManager.isPlaying.value) AudioPlayerManager.togglePlayPause()
            PlayAction.PAUSE -> if (AudioPlayerManager.isPlaying.value) AudioPlayerManager.togglePlayPause()
            PlayAction.TOGGLE -> AudioPlayerManager.togglePlayPause()
            PlayAction.NEXT -> AudioPlayerManager.next()
            PlayAction.PREVIOUS -> AudioPlayerManager.previous()
            PlayAction.SEEK -> {
                val pos = cmd.positionMs ?: return
                val dur = AudioPlayerManager.durationMs.value
                if (dur > 0) AudioPlayerManager.seekToFraction((pos.toFloat() / dur).coerceIn(0f, 1f))
            }
            PlayAction.SET_SHUFFLE -> {
                val on = cmd.shuffle
                if (on == null || on != AudioPlayerManager.shuffle.value) AudioPlayerManager.toggleShuffle()
            }
            PlayAction.SET_REPEAT -> {
                val next = when (cmd.repeatMode) {
                    RepeatModeWire.OFF -> RepeatMode.OFF
                    RepeatModeWire.ALL -> RepeatMode.ALL
                    RepeatModeWire.ONE -> RepeatMode.ONE
                    null -> when (AudioPlayerManager.repeatMode.value) {
                        RepeatMode.OFF -> RepeatMode.ALL
                        RepeatMode.ALL -> RepeatMode.ONE
                        RepeatMode.ONE -> RepeatMode.OFF
                    }
                }
                AudioPlayerManager.setRepeatMode(next)
            }
            PlayAction.QUEUE_ADD -> {
                val track = cmd.item?.toTrack() ?: return
                if (cmd.playNext) AudioPlayerManager.playNext(track) else AudioPlayerManager.addToQueue(track)
            }
            PlayAction.QUEUE_CLEAR -> AudioPlayerManager.clearQueue()
            PlayAction.SET_VOLUME -> {
                cmd.volume?.let { vol ->
                    if (AndroidSonosBridge.activeSpeaker.value != null) {
                        AndroidSonosBridge.setVolume((vol * 100).toInt())
                    }
                }
            }
            PlayAction.QUEUE_REMOVE -> cmd.fromIndex?.let { AudioPlayerManager.removeFromQueue(it) }
            PlayAction.QUEUE_MOVE -> {
                val from = cmd.fromIndex
                val to = cmd.toIndex
                if (from != null && to != null) AudioPlayerManager.moveInQueue(from, to)
            }
        }
    }

    fun currentPlaybackState(deviceId: String): PlaybackState {
        val current = AudioPlayerManager.currentTrack.value
        val (upNext, _) = AudioPlayerManager.remainingQueue()
        val repeatWire = when (AudioPlayerManager.repeatMode.value) {
            RepeatMode.OFF -> RepeatModeWire.OFF
            RepeatMode.ALL -> RepeatModeWire.ALL
            RepeatMode.ONE -> RepeatModeWire.ONE
        }
        return PlaybackState(
            deviceId = deviceId,
            playing = AudioPlayerManager.isPlaying.value,
            currentItem = current?.toPlayItem(),
            queue = upNext.take(40).map { it.toPlayItem() },
            currentIndex = 0,
            positionMs = AudioPlayerManager.currentPositionMs(),
            durationMs = AudioPlayerManager.durationMs.value,
            shuffle = AudioPlayerManager.shuffle.value,
            repeatMode = repeatWire,
        )
    }

    private fun PlayMediaItem.toTrack(): Track {
        val deezerId = (sourceRef ?: id.removePrefix("deezer:")).takeIf {
            (source.isBlank() || source.equals("deezer", ignoreCase = true)) && it.isNotEmpty() && it.all(Char::isDigit)
        }
        return Track(
            id = deezerId ?: "cast:${source.ifBlank { "catalog" }}:$id",
            title = title,
            artist = artist,
            album = album,
            coverUrl = coverUrl.orEmpty(),
            origin = "deezer",
            durationSeconds = (durationMs / 1000L).toInt(),
        )
    }

    private fun Track.toPlayItem(): PlayMediaItem {
        val wireId = if (origin == "deezer" && id.all(Char::isDigit)) "deezer:$id" else id
        return PlayMediaItem(
            id = wireId,
            title = title,
            artist = artist,
            album = album,
            durationMs = durationSeconds * 1000L,
            coverUrl = coverUrl.takeIf { it.startsWith("https://") },
            source = origin.ifBlank { "deezer" },
            sourceRef = if (origin == "deezer") id.removePrefix("deezer:") else null,
        )
    }
}
