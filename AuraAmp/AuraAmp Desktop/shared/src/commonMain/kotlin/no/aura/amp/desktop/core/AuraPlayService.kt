package no.aura.amp.desktop.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import no.aura.amp.desktop.model.OutputDevice
import no.aura.amp.desktop.model.RepeatMode
import no.aura.amp.desktop.model.TrackItem
import no.aura.connect.handoff.InstalledAuraApp
import no.aura.connect.model.AuraSnapshot
import no.aura.connect.modules.speaker.SpeakerStatus

data class AuraPlayDevice(
    val deviceId: String,
    val name: String,
    val host: String,
    val port: Int,
    val type: String = "TV",
    val isPaired: Boolean = false,
    val isConnected: Boolean = false,
)

data class AuraPlayQueueItem(
    val id: String,
    val title: String,
    val artist: String,
    val coverUrl: String = "",
)

data class AuraPlayRemoteState(
    val deviceId: String = "",
    val deviceName: String = "",
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val coverUrl: String = "",
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val playing: Boolean = false,
    val active: Boolean = false,
    val shuffle: Boolean = false,
    val repeatMode: RepeatMode = RepeatMode.OFF,
    val index: Int = -1,
    val queueItems: List<AuraPlayQueueItem> = emptyList(),
    val auraplayVersion: Int = 2,
    val updatedAtMs: Long = 0L,
)

enum class AuraPlayPhase {
    IDLE,
    SCANNING,
    CONNECTING,
    CONFIRM_SAS,
    AWAITING_APPROVAL,
    CONNECTED,
    FAILED,
}

data class PendingSasPrompt(
    val deviceName: String,
    val sasCode: String,
    val isIncoming: Boolean = false,
)

/** Bridge allowing AuraAmp Desktop & TV to act as a live AuraPlay / AuraConnect receiver for AuraAmp Phone & AuraBox. */
interface LocalAuraPlaybackBridge {
    fun resume()
    fun pause()
    fun next()
    fun previous()
    fun seek(positionMs: Long)
    fun setShuffle(on: Boolean?)
    fun setRepeatMode(mode: RepeatMode)
    fun handoffFromRemote(tracks: List<TrackItem>, positionMs: Long)
    fun addToQueue(track: TrackItem, playNext: Boolean) = Unit
    fun removeFromQueue(index: Int)
    fun moveInQueue(from: Int, to: Int) = Unit
    fun clearQueue() = Unit
    fun onReceivedDeezerArl(arl: String) = Unit
    fun onReceivedPlaylists(playlists: List<UserPlaylist>) = Unit
    fun activeProfileId(): String = "p_admin"
    fun exportSnapshot(): AuraSnapshot? = null
    fun applyRemoteSnapshot(snapshot: AuraSnapshot): Boolean = false
    fun snapshot(): Map<String, Any?>
}

interface AuraPlayGateway {
    val pairedDevices: StateFlow<List<AuraPlayDevice>>
    val discoveredDevices: StateFlow<List<AuraPlayDevice>>
    val connectedDevice: StateFlow<AuraPlayDevice?>
    val remoteState: StateFlow<AuraPlayRemoteState?>
    val phase: StateFlow<AuraPlayPhase>
    val statusMessage: StateFlow<String?>
    val pendingSas: StateFlow<PendingSasPrompt?>
    val receiverReady: StateFlow<Boolean>
    val pairingCode: StateFlow<String?>
    val localEndpoint: StateFlow<String?>
    val availableSpeakers: StateFlow<List<SpeakerStatus>> get() = MutableStateFlow(emptyList())
    val sonosSpeakers: StateFlow<List<OutputDevice>> get() = MutableStateFlow(emptyList())

    fun start()
    fun openPairingWindow() = Unit
    fun closePairingWindow() = Unit
    fun pushSnapshotToPeers(snapshot: AuraSnapshot) = Unit
    fun syncSnapshotsWithAllPeers() = Unit
    suspend fun syncSnapshotsWithAllPeersResult(): Result<Int> = Result.success(0)
    suspend fun discoverLocalHandoffApps(): List<InstalledAuraApp> = emptyList()
    suspend fun importFromLocalApp(packageId: String): Result<AuraSnapshot> = Result.failure(UnsupportedOperationException())
    fun castToSpeakerGroup(deviceIds: List<String>, groupId: String, tracks: List<TrackItem>, startIndex: Int = 0) = Unit
    fun attachLocalPlaybackBridge(bridge: LocalAuraPlaybackBridge, arlSupplier: () -> String = { "" })
    fun notifyLocalPlaybackChanged()
    fun scan()
    fun pairDevice(device: AuraPlayDevice, code: String = "", onConnected: () -> Unit = {})
    fun pairManualAddress(hostPort: String, code: String = "", onConnected: () -> Unit = {})
    fun confirmSas(matches: Boolean)
    fun connectPaired(deviceId: String, onConnected: () -> Unit = {})
    fun disconnectRemote(pauseRemote: Boolean = true)
    fun forgetDevice(deviceId: String)
    fun playTrackOnSonos(speakerId: String, track: TrackItem, streamUrl: String) = Unit
    fun pauseSonos(speakerId: String) = Unit
    fun resumeSonos(speakerId: String) = Unit
    fun stopSonos(speakerId: String) = Unit
    fun setSonosVolume(speakerId: String, volume: Int) = Unit
    fun seekSonos(speakerId: String, positionMs: Long) = Unit
    fun handoffQueue(tracks: List<TrackItem>, startIndex: Int = 0, positionMs: Long = 0L)
    fun sendPlaylists(playlists: List<UserPlaylist>, likedTracks: List<TrackItem>)
    fun sendDeezerArl(arl: String)
    fun play()
    fun pause()
    fun togglePlay()
    fun next()
    fun previous()
    fun seekTo(positionMs: Long)
    fun setShuffle(enabled: Boolean)
    fun setRepeatMode(mode: RepeatMode)
    fun addToQueue(track: TrackItem, playNext: Boolean = false) = Unit
    fun removeFromQueue(index: Int)
    fun moveInQueue(fromIndex: Int, toIndex: Int) = Unit
    fun stop()
}

object NoOpAuraPlayGateway : AuraPlayGateway {
    private val _paired = MutableStateFlow<List<AuraPlayDevice>>(emptyList())
    override val pairedDevices: StateFlow<List<AuraPlayDevice>> = _paired.asStateFlow()
    private val _discovered = MutableStateFlow<List<AuraPlayDevice>>(emptyList())
    override val discoveredDevices: StateFlow<List<AuraPlayDevice>> = _discovered.asStateFlow()
    private val _connected = MutableStateFlow<AuraPlayDevice?>(null)
    override val connectedDevice: StateFlow<AuraPlayDevice?> = _connected.asStateFlow()
    private val _remote = MutableStateFlow<AuraPlayRemoteState?>(null)
    override val remoteState: StateFlow<AuraPlayRemoteState?> = _remote.asStateFlow()
    private val _phase = MutableStateFlow(AuraPlayPhase.IDLE)
    override val phase: StateFlow<AuraPlayPhase> = _phase.asStateFlow()
    private val _status = MutableStateFlow<String?>(null)
    override val statusMessage: StateFlow<String?> = _status.asStateFlow()
    private val _sas = MutableStateFlow<PendingSasPrompt?>(null)
    override val pendingSas: StateFlow<PendingSasPrompt?> = _sas.asStateFlow()
    private val _receiverReady = MutableStateFlow(false)
    override val receiverReady: StateFlow<Boolean> = _receiverReady.asStateFlow()
    private val _pairingCode = MutableStateFlow<String?>(null)
    override val pairingCode: StateFlow<String?> = _pairingCode.asStateFlow()
    private val _localEndpoint = MutableStateFlow<String?>(null)
    override val localEndpoint: StateFlow<String?> = _localEndpoint.asStateFlow()

    override fun start() = Unit
    override fun attachLocalPlaybackBridge(bridge: LocalAuraPlaybackBridge, arlSupplier: () -> String) = Unit
    override fun notifyLocalPlaybackChanged() = Unit
    override fun scan() = Unit
    override fun pairDevice(device: AuraPlayDevice, code: String, onConnected: () -> Unit) = Unit
    override fun pairManualAddress(hostPort: String, code: String, onConnected: () -> Unit) = Unit
    override fun confirmSas(matches: Boolean) = Unit
    override fun connectPaired(deviceId: String, onConnected: () -> Unit) = Unit
    override fun disconnectRemote(pauseRemote: Boolean) = Unit
    override fun forgetDevice(deviceId: String) = Unit
    override fun handoffQueue(tracks: List<TrackItem>, startIndex: Int, positionMs: Long) = Unit
    override fun sendPlaylists(playlists: List<UserPlaylist>, likedTracks: List<TrackItem>) = Unit
    override fun sendDeezerArl(arl: String) = Unit
    override fun play() = Unit
    override fun pause() = Unit
    override fun togglePlay() = Unit
    override fun next() = Unit
    override fun previous() = Unit
    override fun seekTo(positionMs: Long) = Unit
    override fun setShuffle(enabled: Boolean) = Unit
    override fun setRepeatMode(mode: RepeatMode) = Unit
    override fun removeFromQueue(index: Int) = Unit
    override fun stop() = Unit
}
