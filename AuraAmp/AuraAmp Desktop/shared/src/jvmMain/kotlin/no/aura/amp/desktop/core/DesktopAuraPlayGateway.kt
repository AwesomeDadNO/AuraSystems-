package no.aura.amp.desktop.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import no.aura.amp.desktop.model.OutputDevice
import no.aura.amp.desktop.model.RepeatMode
import no.aura.amp.desktop.model.TrackItem
import no.aura.amp.desktop.model.paletteForKey
import no.aura.connect.AuraConnectNode
import no.aura.connect.handoff.InstalledAuraApp
import no.aura.connect.handoff.createDefaultLocalHandoffProvider
import no.aura.connect.model.AuraSnapshot
import no.aura.connect.model.DeviceInfo
import no.aura.connect.model.NodeEndpoint
import no.aura.connect.model.NodeRole
import no.aura.connect.model.Platform
import no.aura.connect.modules.backup.AuraBackupModule
import no.aura.connect.modules.music.AuraMusicModule
import no.aura.connect.modules.music.MusicStreamDescriptor
import no.aura.connect.modules.play.AuraPlayModule
import no.aura.connect.modules.play.CastRequest
import no.aura.connect.modules.play.PlayAction
import no.aura.connect.modules.play.PlayCommand
import no.aura.connect.modules.play.PlayMediaItem
import no.aura.connect.modules.play.PlaybackState
import no.aura.connect.modules.play.RepeatModeWire
import no.aura.connect.modules.remote.AuraRemoteModule
import no.aura.connect.modules.speaker.AuraSpeakerModule
import no.aura.connect.modules.speaker.SpeakerStatus
import no.aura.connect.modules.sync.AuraSyncModule
import no.aura.connect.modules.sync.ProfileBundle
import no.aura.connect.modules.sync.SyncedPlaylist
import no.aura.connect.modules.sync.SyncedTrackRef
import no.aura.sdk.AuraSdkBridge
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Clean AuraConnect-powered gateway for AuraAmp Desktop & Android TV.
 *
 * Uses a single [AuraConnectNode] with:
 *  - [AuraSyncModule] (`sync.*` — atomic [AuraSnapshot] + [ProfileBundle] + profile-bound ARL)
 *  - [AuraPlayModule] (`play.*` — cast, remote control, queue sync, multi-speaker `castToGroup`)
 *  - [AuraRemoteModule] (`remote.*` — D-pad & text input)
 *  - [AuraBackupModule] (`backup.*` — encrypted snapshots)
 *  - [AuraSpeakerModule] (`speaker.*` — multi-room Pi/Linux speakers)
 *  - [no.aura.connect.handoff.LocalHandoffProvider] (on-device app-to-app handoff)
 */
class DesktopAuraPlayGateway(
    private val isTvDevice: Boolean = false,
) : AuraPlayGateway {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val vault = DesktopStorage.vault("auraconnect_v1")

    private val localDeviceId: String = vault.get("node.deviceId")?.takeIf { it.isNotBlank() }
        ?: (if (isTvDevice) "auraamp-tv-" else "auraamp-desktop-")
            .plus(UUID.randomUUID().toString().take(8))
            .also { vault.put("node.deviceId", it) }

    private val listenPort: Int = if (isTvDevice) NodeEndpoint.DEFAULT_PORT else NodeEndpoint.DEFAULT_PORT + 2

    private var localBridge: LocalAuraPlaybackBridge? = null
    private var arlSupplier: () -> String = { "" }
    private val localMediaStreamer = DesktopLocalMediaStreamer()
    private val localTrackFiles = ConcurrentHashMap<String, File>()
    private val reconnectLock = Mutex()
    private val explicitDisconnect = AtomicBoolean(false)

    fun registerLocalTrackFile(trackId: String, file: File) {
        if (file.isFile) localTrackFiles[trackId] = file
    }

    private val node: AuraConnectNode = AuraConnectNode(
        device = DeviceInfo(
            id = localDeviceId,
            name = DesktopStorage.deviceName,
            platform = if (isTvDevice) Platform.ANDROID_TV else detectDesktopPlatform(),
            role = NodeRole.CLIENT,
            capabilities = setOf("aura.amp", "amp.player"),
        ),
        storage = vault,
        listenPort = listenPort,
        handoff = createDefaultLocalHandoffProvider(
            packageId = if (isTvDevice) "no.aura.amp.tv" else "no.aura.amp",
            displayName = "AuraAmp",
        ),
    )

    private val syncModule: AuraSyncModule = node.register(
        AuraSyncModule(
            activeProfileIdProvider = { localBridge?.activeProfileId() ?: ProfileBundle.MAIN_PROFILE_ID },
            handoffProvider = node.handoff,
            onBundleApplied = { bundle ->
                bundle.deezerArl?.takeIf { it.length >= 32 }?.let { arl ->
                    localBridge?.onReceivedDeezerArl(arl)
                }
                if (bundle.playlists.isNotEmpty()) {
                    localBridge?.onReceivedPlaylists(
                        bundle.playlists.map { pl ->
                            UserPlaylist(
                                id = pl.id,
                                name = pl.title,
                                description = pl.description,
                                tracks = pl.tracks.mapIndexed { idx, ref -> fromSyncedTrack(ref, idx + 1) },
                            )
                        }
                    )
                }
            },
            onSnapshotApplied = { snap ->
                localBridge?.applyRemoteSnapshot(snap)
            },
        )
    )

    private val playModule: AuraPlayModule = node.register(
        AuraPlayModule(
            isReceiver = true,
            isController = true,
            localStateProvider = { buildLocalPlaybackState() },
            onCast = { _, req ->
                val tracks = req.items.mapIndexed { idx, item -> fromPlayItem(item, idx + 1) }
                localBridge?.handoffFromRemote(tracks, req.positionMs)
            },
            onCommand = { _, cmd -> handleIncomingCommand(cmd) },
        )
    )

    private val remoteModule: AuraRemoteModule = node.register(AuraRemoteModule())

    private val backupModule: AuraBackupModule = node.register(
        AuraBackupModule(
            snapshotSupplier = { syncModule.bundles.value.values.toList() },
            onRestoreBundles = { bundles -> bundles.count { syncModule.applyBundleLocally(it) } },
        )
    )

    private val speakerModule: AuraSpeakerModule = node.register(
        AuraSpeakerModule(isSink = false, isController = true)
    )

    private val musicModule: AuraMusicModule = node.register(
        AuraMusicModule(
            onResolveStream = { req ->
                val targetId = _connectedDevice.value?.deviceId
                val peerHost = targetId?.let { id ->
                    node.connectedPeers.value.firstOrNull { it.device.id == id }?.endpoint?.host
                        ?: node.pairedPeers.value.firstOrNull { it.device.id == id }?.lastEndpoint?.host
                } ?: node.connectedPeers.value.firstOrNull()?.endpoint?.host
                val file = localTrackFiles[req.trackId]
                if (file != null && !peerHost.isNullOrBlank()) {
                    localMediaStreamer.offer(file, peerHost)?.let { url ->
                        MusicStreamDescriptor(
                            trackId = req.trackId,
                            url = url,
                            mimeType = "audio/mpeg",
                            codec = file.extension.uppercase().ifBlank { "AUDIO" },
                            isLocalFile = true,
                        )
                    }
                } else null
            }
        )
    )

    private val _pairedDevices = MutableStateFlow<List<AuraPlayDevice>>(emptyList())
    override val pairedDevices: StateFlow<List<AuraPlayDevice>> = _pairedDevices.asStateFlow()

    private val _discoveredDevices = MutableStateFlow<List<AuraPlayDevice>>(emptyList())
    override val discoveredDevices: StateFlow<List<AuraPlayDevice>> = _discoveredDevices.asStateFlow()

    private val _connectedDevice = MutableStateFlow<AuraPlayDevice?>(null)
    override val connectedDevice: StateFlow<AuraPlayDevice?> = _connectedDevice.asStateFlow()

    private val _remoteState = MutableStateFlow<AuraPlayRemoteState?>(null)
    override val remoteState: StateFlow<AuraPlayRemoteState?> = _remoteState.asStateFlow()

    private val _phase = MutableStateFlow(AuraPlayPhase.IDLE)
    override val phase: StateFlow<AuraPlayPhase> = _phase.asStateFlow()

    private val _statusMessage = MutableStateFlow<String?>(null)
    override val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    private val _pendingSas = MutableStateFlow<PendingSasPrompt?>(null)
    override val pendingSas: StateFlow<PendingSasPrompt?> = _pendingSas.asStateFlow()

    private val _receiverReady = MutableStateFlow(false)
    override val receiverReady: StateFlow<Boolean> = _receiverReady.asStateFlow()

    private val _pairingCode = MutableStateFlow<String?>(null)
    override val pairingCode: StateFlow<String?> = _pairingCode.asStateFlow()

    private val _localEndpoint = MutableStateFlow<String?>(null)
    override val localEndpoint: StateFlow<String?> = _localEndpoint.asStateFlow()

    private val _availableSpeakers = MutableStateFlow<List<SpeakerStatus>>(emptyList())
    override val availableSpeakers: StateFlow<List<SpeakerStatus>> = _availableSpeakers.asStateFlow()

    private val _sonosSpeakers = MutableStateFlow<List<OutputDevice>>(emptyList())
    override val sonosSpeakers: StateFlow<List<OutputDevice>> = _sonosSpeakers.asStateFlow()

    @Volatile
    private var started = false

    override fun start() {
        if (started) return
        started = true
        scope.launch {
            runCatching {
                node.startAndAwaitReady()
                _receiverReady.value = true
                val ip = localLanIpv4() ?: "127.0.0.1"
                _localEndpoint.value = "$ip:$listenPort"
                _statusMessage.value = "AuraConnect klar ($ip:$listenPort)"
            }.onFailure { err ->
                _statusMessage.value = "AuraConnect start feilet: ${err.message}"
            }
        }
        observeNodeFlows()
    }

    private fun refreshPairedDevicesList() {
        val peers = node.pairedPeers.value
        val connectedIds = node.connectedPeers.value.map { it.device.id }.toSet()
        val deduped = LinkedHashMap<String, AuraPlayDevice>()
        for (p in peers) {
            if (p.device.id == localDeviceId) continue
            val ep = p.lastEndpoint
            val cand = AuraPlayDevice(
                deviceId = p.device.id,
                name = p.device.name,
                host = ep?.host.orEmpty(),
                port = ep?.port ?: NodeEndpoint.DEFAULT_PORT,
                type = p.device.platform.name,
                isPaired = true,
                isConnected = p.device.id in connectedIds,
            )
            val prev = deduped[p.device.id]
            if (prev == null || preferDevice(cand, prev)) deduped[p.device.id] = cand
        }
        _pairedDevices.value = deduped.values.toList()
    }

    private fun observeNodeFlows() {
        scope.launch {
            node.pairedPeers.collect { refreshPairedDevicesList() }
        }
        scope.launch {
            node.connectedPeers.collect { refreshPairedDevicesList() }
        }
        scope.launch {
            node.discoveredNodes.collect { found ->
                val pairedIds = node.pairedPeers.value.map { it.device.id }.toSet()
                val connectedIds = node.connectedPeers.value.map { it.device.id }.toSet()
                val deduped = LinkedHashMap<String, AuraPlayDevice>()
                for (d in found) {
                    if (d.deviceId == localDeviceId) continue
                    val cand = AuraPlayDevice(
                        deviceId = d.deviceId,
                        name = d.name,
                        host = d.endpoint.host,
                        port = d.endpoint.port,
                        type = d.platform.name,
                        isPaired = d.deviceId in pairedIds,
                        isConnected = d.deviceId in connectedIds,
                    )
                    val prev = deduped[d.deviceId]
                    if (prev == null || preferDevice(cand, prev)) deduped[d.deviceId] = cand
                }
                _discoveredDevices.value = deduped.values.toList()
            }
        }
        scope.launch {
            playModule.remoteStates.collect { map ->
                val activeId = _connectedDevice.value?.deviceId ?: return@collect
                val st = map[activeId] ?: return@collect
                _remoteState.value = toRemotePlayState(st, _connectedDevice.value?.name.orEmpty())
            }
        }
        scope.launch {
            speakerModule.speakers.collect { map ->
                _availableSpeakers.value = map.values.toList()
            }
        }
        scope.launch {
            SonosLanBridge.speakers.collect { list ->
                _sonosSpeakers.value = list.map { sp ->
                    OutputDevice(
                        id = "sonos:${sp.coordinator}",
                        name = sp.name,
                        transport = "Sonos UPnP • ${sp.ip}",
                        spec = "Lokal LAN-strøm • UPnP/SOAP",
                        active = false,
                        isSonos = true,
                        deviceId = sp.coordinator,
                        host = sp.ip,
                        port = sp.port,
                    )
                }
            }
        }
        // Start Sonos SSDP discovery and HTTP stream server
        scope.launch {
            SonosLanBridge.startHttpStreamServer()
            SonosLanBridge.discoverSpeakers()
        }
        scope.launch {
            node.incomingPairPrompt.collect { prompt ->
                if (prompt != null) {
                    _pairingCode.value = prompt.pin
                    _pendingSas.value = PendingSasPrompt(
                        deviceName = prompt.requesterName,
                        sasCode = prompt.pin,
                        isIncoming = true,
                    )
                } else {
                    _pendingSas.value = null
                }
            }
        }
    }

    override fun openPairingWindow() {
        val session = node.startPairingSession()
        _pairingCode.value = session.pin
        val ep = _localEndpoint.value.orEmpty()
        _statusMessage.value = "Paringskode: ${session.pin}${if (ep.isNotBlank()) " • $ep" else ""}"
    }

    override fun closePairingWindow() {
        _pairingCode.value = null
    }

    override fun attachLocalPlaybackBridge(bridge: LocalAuraPlaybackBridge, arlSupplier: () -> String) {
        this.localBridge = bridge
        this.arlSupplier = arlSupplier
    }

    override fun notifyLocalPlaybackChanged() {
        val st = buildLocalPlaybackState() ?: return
        scope.launch {
            playModule.publishState(st)
        }
    }

    override fun pushSnapshotToPeers(snapshot: AuraSnapshot) {
        scope.launch {
            syncModule.pushSnapshot(snapshot)
        }
    }

    override fun syncSnapshotsWithAllPeers() {
        scope.launch {
            syncSnapshotsWithAllPeersResult()
        }
    }

    override suspend fun syncSnapshotsWithAllPeersResult(): Result<Int> {
        val peers = node.pairedPeers.value.filter { it.device.id != localDeviceId }
        if (peers.isEmpty()) return Result.success(0)
        val localSnap = localBridge?.exportSnapshot()
        var syncedCount = 0
        var lastError: Throwable? = null
        for (peer in peers) {
            val connected = node.connectedPeers.value.any { it.device.id == peer.device.id } ||
                node.connectToPairedPeer(peer.device.id).onFailure { lastError = it }.isSuccess
            if (!connected) continue
            if (localSnap != null) {
                syncModule.pushSnapshot(localSnap)
            }
            val pulled = syncModule.pullSnapshot(peer.device.id)
            if (pulled != null || localSnap != null) {
                syncedCount++
            }
        }
        return if (syncedCount > 0 || lastError == null) {
            Result.success(syncedCount)
        } else {
            Result.failure(lastError ?: IllegalStateException("Ingen paret enhet svarte"))
        }
    }

    override suspend fun discoverLocalHandoffApps(): List<InstalledAuraApp> =
        node.handoff.discoverLocalApps()

    override suspend fun importFromLocalApp(packageId: String): Result<AuraSnapshot> =
        node.handoff.importFromApp(packageId).onSuccess { snap ->
            node.applyImportedPairing(snap)
            syncModule.applySnapshotLocally(snap, publishToHandoff = true)
        }

    override fun castToSpeakerGroup(deviceIds: List<String>, groupId: String, tracks: List<TrackItem>, startIndex: Int) {
        if (deviceIds.isEmpty() || tracks.isEmpty()) return
        scope.launch {
            val items = tracks.map(::toPlayItem)
            val sent = playModule.castToGroup(
                targetDeviceIds = deviceIds,
                groupId = groupId,
                items = items,
                startIndex = startIndex.coerceIn(0, items.lastIndex),
            )
            _statusMessage.value = if (sent > 0) "Spiller synkronisert på $sent høyttalere" else "Ingen høyttalere svarte"
        }
    }

    override fun scan() {
        _phase.value = AuraPlayPhase.SCANNING
        _statusMessage.value = "Søker etter AuraConnect-enheter på LAN & Tailscale…"
        node.triggerDiscoveryScan()
        scope.launch {
            speakerModule.listSpeakers()
            SonosLanBridge.discoverSpeakers()
            _phase.value = if (_connectedDevice.value != null) AuraPlayPhase.CONNECTED else AuraPlayPhase.IDLE
        }
    }

    override fun pairDevice(device: AuraPlayDevice, code: String, onConnected: () -> Unit) {
        val pin = code.filter { it.isDigit() }
        if (pin.length != 6) {
            scope.launch {
                val ep = NodeEndpoint(host = device.host, port = device.port)
                val res = node.requestPairingPrompt(ep)
                _statusMessage.value = res.fold(
                    onSuccess = { "Enter the 6-digit code shown on ${device.name}" },
                    onFailure = { "Enter the 6-digit PIN code from ${device.name}" },
                )
            }
            return
        }
        scope.launch {
            explicitDisconnect.set(false)
            _phase.value = AuraPlayPhase.CONNECTING
            val ep = NodeEndpoint(host = device.host, port = device.port)
            node.pairWithPin(ep, pin).fold(
                onSuccess = { paired ->
                    val connected = AuraPlayDevice(
                        deviceId = paired.device.id,
                        name = paired.device.name,
                        host = ep.host,
                        port = ep.port,
                        type = paired.device.platform.name,
                        isPaired = true,
                        isConnected = true,
                    )
                    _connectedDevice.value = connected
                    _phase.value = AuraPlayPhase.CONNECTED
                    _statusMessage.value = "Paret og tilkoblet ${paired.device.name} (kryptert)"
                    localBridge?.exportSnapshot()?.let { syncModule.pushSnapshot(it) }
                    onConnected()
                },
                onFailure = { err ->
                    _phase.value = AuraPlayPhase.FAILED
                    _statusMessage.value = err.message ?: "Paring feilet"
                },
            )
        }
    }

    override fun pairManualAddress(hostPort: String, code: String, onConnected: () -> Unit) {
        val clean = hostPort.trim().removePrefix("http://").removePrefix("https://").removePrefix("ws://")
        val host = clean.substringBefore(":").trim()
        val port = clean.substringAfter(":", "").toIntOrNull() ?: NodeEndpoint.DEFAULT_PORT
        if (host.isBlank()) {
            _statusMessage.value = "Skriv inn IP-adresse eller Tailscale-navn"
            return
        }
        node.addManualEndpoint(host, port)
        pairDevice(
            AuraPlayDevice(deviceId = "$host:$port", name = host, host = host, port = port),
            code = code,
            onConnected = onConnected,
        )
    }

    override fun confirmSas(matches: Boolean) {
        if (!matches) {
            node.dismissIncomingPairPrompt()
            _pairingCode.value = null
        }
        _pendingSas.value = null
    }

    override fun connectPaired(deviceId: String, onConnected: () -> Unit) {
        scope.launch {
            explicitDisconnect.set(false)
            _phase.value = AuraPlayPhase.CONNECTING
            node.connectToPairedPeer(deviceId).fold(
                onSuccess = { peer ->
                    val dev = AuraPlayDevice(
                        deviceId = peer.device.id,
                        name = peer.device.name,
                        host = peer.endpoint?.host.orEmpty(),
                        port = peer.endpoint?.port ?: NodeEndpoint.DEFAULT_PORT,
                        type = peer.device.platform.name,
                        isPaired = true,
                        isConnected = true,
                    )
                    _connectedDevice.value = dev
                    _phase.value = AuraPlayPhase.CONNECTED
                    _statusMessage.value = "Tilkoblet ${peer.device.name} via AuraConnect"
                    playModule.requestState(peer.device.id)?.let { st ->
                        _remoteState.value = toRemotePlayState(st, peer.device.name)
                    }
                    onConnected()
                },
                onFailure = { err ->
                    _phase.value = AuraPlayPhase.FAILED
                    _statusMessage.value = err.message ?: "Kunne ikke koble til enhet"
                },
            )
        }
    }

    override fun disconnectRemote(pauseRemote: Boolean) {
        explicitDisconnect.set(true)
        val target = _connectedDevice.value?.deviceId
        if (pauseRemote && target != null) {
            scope.launch { playModule.sendCommand(target, PlayCommand(PlayAction.PAUSE)) }
        }
        localMediaStreamer.stop()
        _connectedDevice.value = null
        _remoteState.value = null
        _phase.value = AuraPlayPhase.IDLE
        _statusMessage.value = "Koblet fra ekstern enhet"
    }

    override fun forgetDevice(deviceId: String) {
        if (_connectedDevice.value?.deviceId == deviceId) {
            explicitDisconnect.set(true)
            localMediaStreamer.stop()
        }
        scope.launch {
            node.unpairPeer(deviceId)
            if (_connectedDevice.value?.deviceId == deviceId) {
                _connectedDevice.value = null
                _remoteState.value = null
            }
        }
    }

    /** Single-flight bounded reconnect that restores remote playback state without duplicate loops. */
    suspend fun recoverRemoteSession(maxAttempts: Int = 4): Boolean {
        val target = _connectedDevice.value?.deviceId ?: return false
        if (explicitDisconnect.get()) return false
        if (!reconnectLock.tryLock()) return false
        return try {
            for (attempt in 0 until maxAttempts) {
                if (explicitDisconnect.get() || _connectedDevice.value?.deviceId != target) return false
                val res = node.connectToPairedPeer(target)
                if (res.isSuccess) {
                    playModule.requestState(target)?.let { st ->
                        _remoteState.value = toRemotePlayState(st, _connectedDevice.value?.name.orEmpty())
                    }
                    _phase.value = AuraPlayPhase.CONNECTED
                    return true
                }
                delay(AuraSdkBridge.nextReconnectDelayMs(attempt, 500L, 15_000L))
            }
            false
        } finally {
            reconnectLock.unlock()
        }
    }

    private fun preferDevice(candidate: AuraPlayDevice, current: AuraPlayDevice): Boolean {
        if (candidate.host.isBlank()) return false
        if (current.host.isBlank()) return true
        val candUrl = "https://${candidate.host}:${candidate.port}"
        val curUrl = "https://${current.host}:${current.port}"
        return AuraSdkBridge.prioritizeEndpoints(listOf(curUrl, candUrl)).firstOrNull() == candUrl
    }

    override fun playTrackOnSonos(speakerId: String, track: TrackItem, streamUrl: String) {
        val coord = speakerId.removePrefix("sonos:")
        val speaker = SonosLanBridge.speakers.value.firstOrNull { it.coordinator == coord || it.coordinator == speakerId }
            ?: return
        scope.launch {
            val url = if (streamUrl.startsWith("http://") && !streamUrl.contains("127.0.0.1")) {
                streamUrl
            } else {
                SonosLanBridge.startHttpStreamServer() ?: return@launch
            }
            SonosLanBridge.playStreamOnSpeaker(speaker, url, title = track.title)
        }
    }

    override fun pauseSonos(speakerId: String) {
        val coord = speakerId.removePrefix("sonos:")
        val speaker = SonosLanBridge.speakers.value.firstOrNull { it.coordinator == coord || it.coordinator == speakerId }
            ?: return
        scope.launch { SonosLanBridge.pauseSpeaker(speaker) }
    }

    override fun resumeSonos(speakerId: String) {
        val coord = speakerId.removePrefix("sonos:")
        val speaker = SonosLanBridge.speakers.value.firstOrNull { it.coordinator == coord || it.coordinator == speakerId }
            ?: return
        scope.launch {
            SonosLanBridge.sendSoapAction(speaker.ip, speaker.port, "AVTransport", "Play", SonosLanBridge.buildPlayArgs("1"))
        }
    }

    override fun stopSonos(speakerId: String) {
        val coord = speakerId.removePrefix("sonos:")
        val speaker = SonosLanBridge.speakers.value.firstOrNull { it.coordinator == coord || it.coordinator == speakerId }
            ?: return
        scope.launch { SonosLanBridge.stopSpeaker(speaker) }
    }

    override fun setSonosVolume(speakerId: String, volume: Int) {
        val coord = speakerId.removePrefix("sonos:")
        val speaker = SonosLanBridge.speakers.value.firstOrNull { it.coordinator == coord || it.coordinator == speakerId }
            ?: return
        scope.launch { SonosLanBridge.setSpeakerVolume(speaker, volume) }
    }

    override fun seekSonos(speakerId: String, positionMs: Long) {
        val coord = speakerId.removePrefix("sonos:")
        val speaker = SonosLanBridge.speakers.value.firstOrNull { it.coordinator == coord || it.coordinator == speakerId }
            ?: return
        scope.launch { SonosLanBridge.seekSpeaker(speaker, positionMs) }
    }

    override fun handoffQueue(tracks: List<TrackItem>, startIndex: Int, positionMs: Long) {
        val target = _connectedDevice.value?.deviceId ?: return
        if (tracks.isEmpty()) return
        scope.launch {
            val items = tracks.map(::toPlayItem)
            playModule.cast(
                targetId = target,
                request = CastRequest(
                    items = items,
                    startIndex = startIndex.coerceIn(0, items.lastIndex),
                    positionMs = positionMs.coerceAtLeast(0L),
                    autoPlay = true,
                ),
            )
        }
    }

    override fun sendPlaylists(playlists: List<UserPlaylist>, likedTracks: List<TrackItem>) {
        val snap = localBridge?.exportSnapshot()
        if (snap != null) {
            pushSnapshotToPeers(snap)
        } else {
            scope.launch {
                val bundle = ProfileBundle(
                    profileId = localBridge?.activeProfileId() ?: ProfileBundle.MAIN_PROFILE_ID,
                    name = DesktopStorage.deviceName,
                    playlists = playlists.map { pl ->
                        SyncedPlaylist(
                            id = pl.id,
                            title = pl.name,
                            description = pl.description,
                            tracks = pl.tracks.map(::toSyncedTrack),
                        )
                    },
                    likedTracks = likedTracks.map(::toSyncedTrack),
                )
                syncModule.pushBundle(bundle)
            }
        }
    }

    override fun sendDeezerArl(arl: String) {
        val clean = arl.trim()
        if (clean.length < 32) return
        val snap = localBridge?.exportSnapshot()
        if (snap != null) {
            pushSnapshotToPeers(snap)
        } else {
            scope.launch {
                val pid = localBridge?.activeProfileId() ?: ProfileBundle.MAIN_PROFILE_ID
                val cur = syncModule.getBundle(pid) ?: ProfileBundle(profileId = pid, name = "Hovedprofil")
                syncModule.pushBundle(cur.withDeezerArl(clean))
            }
        }
    }

    override fun play() = sendRemoteCommand(PlayCommand(PlayAction.PLAY))
    override fun pause() = sendRemoteCommand(PlayCommand(PlayAction.PAUSE))
    override fun togglePlay() = sendRemoteCommand(PlayCommand(PlayAction.TOGGLE))
    override fun next() = sendRemoteCommand(PlayCommand(PlayAction.NEXT))
    override fun previous() = sendRemoteCommand(PlayCommand(PlayAction.PREVIOUS))
    override fun seekTo(positionMs: Long) = sendRemoteCommand(PlayCommand(PlayAction.SEEK, positionMs = positionMs))
    override fun setShuffle(enabled: Boolean) = sendRemoteCommand(PlayCommand(PlayAction.SET_SHUFFLE, shuffle = enabled))
    override fun setRepeatMode(mode: RepeatMode) = sendRemoteCommand(
        PlayCommand(
            PlayAction.SET_REPEAT,
            repeatMode = when (mode) {
                RepeatMode.OFF -> RepeatModeWire.OFF
                RepeatMode.ALL -> RepeatModeWire.ALL
                RepeatMode.ONE -> RepeatModeWire.ONE
            },
        )
    )
    override fun addToQueue(track: TrackItem, playNext: Boolean) =
        sendRemoteCommand(PlayCommand(PlayAction.QUEUE_ADD, item = toPlayItem(track), playNext = playNext))
    override fun removeFromQueue(index: Int) = sendRemoteCommand(PlayCommand(PlayAction.QUEUE_REMOVE, fromIndex = index))
    override fun moveInQueue(fromIndex: Int, toIndex: Int) =
        sendRemoteCommand(PlayCommand(PlayAction.QUEUE_MOVE, fromIndex = fromIndex, toIndex = toIndex))

    override fun stop() {
        explicitDisconnect.set(true)
        localMediaStreamer.stop()
        scope.launch { node.stop() }
        started = false
    }

    private fun sendRemoteCommand(command: PlayCommand) {
        val target = _connectedDevice.value?.deviceId ?: return
        scope.launch { playModule.sendCommand(target, command) }
    }

    private fun handleIncomingCommand(cmd: PlayCommand) {
        val bridge = localBridge ?: return
        when (cmd.action) {
            PlayAction.PLAY -> bridge.resume()
            PlayAction.PAUSE -> bridge.pause()
            PlayAction.TOGGLE -> {
                val playing = bridge.snapshot()["playing"] as? Boolean ?: false
                if (playing) bridge.pause() else bridge.resume()
            }
            PlayAction.NEXT -> bridge.next()
            PlayAction.PREVIOUS -> bridge.previous()
            PlayAction.SEEK -> cmd.positionMs?.let { bridge.seek(it) }
            PlayAction.SET_SHUFFLE -> bridge.setShuffle(cmd.shuffle)
            PlayAction.SET_REPEAT -> {
                val mode = when (cmd.repeatMode) {
                    RepeatModeWire.ONE -> RepeatMode.ONE
                    RepeatModeWire.ALL -> RepeatMode.ALL
                    else -> RepeatMode.OFF
                }
                bridge.setRepeatMode(mode)
            }
            PlayAction.QUEUE_ADD -> cmd.item?.let { bridge.addToQueue(fromPlayItem(it, 1), cmd.playNext) }
            PlayAction.QUEUE_REMOVE -> cmd.fromIndex?.let { bridge.removeFromQueue(it) }
            PlayAction.QUEUE_MOVE -> {
                val from = cmd.fromIndex
                val to = cmd.toIndex
                if (from != null && to != null) bridge.moveInQueue(from, to)
            }
            PlayAction.QUEUE_CLEAR -> bridge.clearQueue()
            PlayAction.SET_VOLUME -> Unit
        }
    }

    private fun buildLocalPlaybackState(): PlaybackState? {
        val bridge = localBridge ?: return null
        val snap = bridge.snapshot()
        @Suppress("UNCHECKED_CAST")
        val rawQueue = (snap["queue"] as? List<Map<String, Any?>>).orEmpty()
        val queue = rawQueue.map { q ->
            PlayMediaItem(
                id = q["id"]?.toString().orEmpty(),
                title = q["title"]?.toString().orEmpty(),
                artist = q["artist"]?.toString().orEmpty(),
                coverUrl = q["cover"]?.toString()?.takeIf { it.isNotBlank() },
            )
        }
        val idx = (snap["index"] as? Number)?.toInt() ?: 0
        val current = queue.getOrNull(idx) ?: PlayMediaItem(
            id = "now",
            title = snap["title"]?.toString().orEmpty(),
            artist = snap["artist"]?.toString().orEmpty(),
            album = snap["album"]?.toString().orEmpty(),
            coverUrl = snap["cover"]?.toString()?.takeIf { it.isNotBlank() },
        )
        val rep = when (snap["repeatMode"]?.toString()?.lowercase()) {
            "one" -> RepeatModeWire.ONE
            "all" -> RepeatModeWire.ALL
            else -> RepeatModeWire.OFF
        }
        return PlaybackState(
            deviceId = localDeviceId,
            playing = snap["playing"] as? Boolean ?: false,
            currentItem = current,
            queue = queue,
            currentIndex = idx,
            positionMs = (snap["positionMs"] as? Number)?.toLong() ?: 0L,
            durationMs = (snap["durationMs"] as? Number)?.toLong() ?: 0L,
            shuffle = snap["shuffle"] as? Boolean ?: false,
            repeatMode = rep,
        )
    }

    private fun toRemotePlayState(st: PlaybackState, name: String): AuraPlayRemoteState = AuraPlayRemoteState(
        deviceId = st.deviceId,
        deviceName = name.ifBlank { st.deviceId },
        title = st.currentItem?.title.orEmpty(),
        artist = st.currentItem?.artist.orEmpty(),
        album = st.currentItem?.album.orEmpty(),
        coverUrl = st.currentItem?.coverUrl.orEmpty(),
        positionMs = st.positionMs,
        durationMs = st.durationMs,
        playing = st.playing,
        active = st.currentItem != null,
        shuffle = st.shuffle,
        repeatMode = when (st.repeatMode) {
            RepeatModeWire.ONE -> RepeatMode.ONE
            RepeatModeWire.ALL -> RepeatMode.ALL
            RepeatModeWire.OFF -> RepeatMode.OFF
        },
        index = st.currentIndex,
        queueItems = st.queue.map { AuraPlayQueueItem(it.id, it.title, it.artist, it.coverUrl.orEmpty()) },
        auraplayVersion = 3,
        updatedAtMs = st.updatedAtMs,
    )

    private fun toPlayItem(t: TrackItem): PlayMediaItem = PlayMediaItem(
        id = t.id,
        title = t.title,
        artist = t.artist,
        album = t.album,
        durationMs = t.durationSec * 1000L,
        coverUrl = t.coverUrl.takeIf { it.startsWith("http") },
        streamUrl = t.streamUrl.takeIf { it.startsWith("http") },
        source = t.origin.ifBlank { "catalog" },
        sourceRef = t.sourceRef.ifBlank { null },
    )

    private fun fromPlayItem(item: PlayMediaItem, num: Int): TrackItem = TrackItem(
        id = item.id.ifBlank { "ap_$num" },
        number = num,
        title = item.title.ifBlank { "Ukjent spor" },
        artist = item.artist.ifBlank { "Ukjent artist" },
        album = item.album,
        durationSec = (item.durationMs / 1000L).toInt().coerceAtLeast(180),
        qualityLabel = "AuraConnect",
        artwork = paletteForKey("${item.artist}|${item.album}"),
        coverUrl = item.coverUrl.orEmpty(),
        streamUrl = item.streamUrl.orEmpty(),
        origin = item.source,
        sourceRef = item.sourceRef.orEmpty(),
    )

    private fun toSyncedTrack(t: TrackItem): SyncedTrackRef = SyncedTrackRef(
        id = t.id,
        title = t.title,
        artist = t.artist,
        album = t.album,
        durationMs = t.durationSec * 1000L,
        coverUrl = t.coverUrl.takeIf { it.startsWith("http") },
        source = t.origin.ifBlank { "catalog" },
        sourceRef = t.sourceRef.ifBlank { null },
    )

    private fun fromSyncedTrack(ref: SyncedTrackRef, num: Int): TrackItem = TrackItem(
        id = ref.id,
        number = num,
        title = ref.title.ifBlank { "Ukjent spor" },
        artist = ref.artist.ifBlank { "Ukjent artist" },
        album = ref.album,
        durationSec = (ref.durationMs / 1000L).toInt().coerceAtLeast(180),
        qualityLabel = "AuraSync",
        artwork = paletteForKey("${ref.artist}|${ref.album}"),
        coverUrl = ref.coverUrl.orEmpty(),
        origin = ref.source,
        sourceRef = ref.sourceRef.orEmpty(),
    )

    private fun detectDesktopPlatform(): Platform {
        val os = System.getProperty("os.name").orEmpty().lowercase()
        return when {
            "mac" in os -> Platform.DESKTOP_MACOS
            "win" in os -> Platform.DESKTOP_WINDOWS
            else -> Platform.DESKTOP_LINUX
        }
    }

    private fun localLanIpv4(): String? = runCatching {
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            .filter { it.isUp && !it.isLoopback && !it.isVirtual }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .firstOrNull { !it.isLoopbackAddress && !it.isLinkLocalAddress }
            ?.hostAddress
    }.getOrNull()
}
