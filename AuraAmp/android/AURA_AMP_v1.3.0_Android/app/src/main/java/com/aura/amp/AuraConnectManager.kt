package com.aura.amp

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.aura.amp.data.AndroidSecureVault
import com.aura.amp.data.LocalAudioManager
import com.aura.amp.data.UserPreferences
import com.aura.amp.i18n.tr
import com.aura.amp.player.AudioPlayerManager
import com.aura.amp.player.RepeatMode
import com.aura.amp.ui.model.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import no.aura.connect.AuraConnectNode
import no.aura.connect.handoff.AndroidLocalHandoffProvider
import no.aura.connect.handoff.LocalHandoffProvider
import no.aura.connect.model.AuraJson
import no.aura.connect.model.DeviceInfo
import no.aura.connect.model.NodeEndpoint
import no.aura.connect.model.NodeRole
import no.aura.connect.model.Platform
import no.aura.connect.modules.backup.AuraBackupModule
import no.aura.connect.modules.bundles.AuraAmpBundle
import no.aura.connect.modules.media.AuraMediaModule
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
import no.aura.connect.modules.sync.AuraSyncModule
import no.aura.connect.modules.sync.ProfileBundle
import no.aura.connect.storage.LocalSecureStorage
import no.aura.connect.storage.SecureStorage
import no.aura.connect.transport.DiscoveryProvider
import no.aura.sdk.AuraSdkBridge
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Unified AuraConnect controller & receiver hub for AuraAmp Android.
 *
 * Uses the single KMP [AuraConnectNode] (`_auraconnect._tcp`, 6-digit PIN + P-256 ECDH pairing,
 * AES-256-GCM encrypted WebSocket channel) for AuraPlay casting/queue control, AuraRemote TV
 * navigation, atomic Profile + ARL sync (`sync.*`), AuraSpeaker multi-room casting, and local
 * on-device app handoff.
 */
object AuraConnectManager {
    data class Device(
        val name: String,
        val host: String,
        val port: Int,
        val deviceId: String = "",
        val platform: Platform = Platform.ANDROID_TV,
    )

    data class QueueItem(val id: String, val title: String, val artist: String, val cover: String = "")

    data class RemoteState(
        val title: String = "",
        val artist: String = "",
        val album: String = "",
        val artwork: String = "",
        val positionMs: Long = 0,
        val durationMs: Long = 0,
        val playing: Boolean = false,
        val active: Boolean = false,
        val shuffle: Boolean = false,
        val repeat: Boolean = false,
        val index: Int = -1,
        val queueOffset: Int = 0,
        val queueItems: List<QueueItem> = emptyList(),
        val message: String? = null,
        val auraplay: Int = 2,
        val updatedAt: Long = 0,
        val repeatMode: RepeatMode = if (repeat) RepeatMode.ALL else RepeatMode.OFF,
    ) {
        val queue: List<Pair<String, String>> get() = queueItems.map { it.title to it.artist }
    }

    enum class Phase { IDLE, SCANNING, CONNECTING, CONFIRM_SAS, AWAITING_APPROVAL, CONNECTED, FAILED }

    data class IncomingRequest(val name: String, val sas: String)

    data class PairedTv(
        val deviceId: String,
        val name: String,
        val device: Device,
        val type: String = Platform.ANDROID_TV.name,
        val isConnected: Boolean = false,
    )

    private const val PREFS = "aura_connect_v1"
    private const val KEY_DEVICE_ID = "auraconnect_device_id"
    private const val KEY_LAST_TV = "last_tv"
    private const val KEY_ACTIVE_TV = "active_tv"
    const val TV_QUEUE_LIMIT = 200

    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var app: Context? = null
    @Volatile private var connectedDeviceId: String? = null
    private val mediaServer = AuraPlayMediaServer()

    @Volatile var node: AuraConnectNode? = null
        private set
    @Volatile var playModule: AuraPlayModule? = null
        private set
    @Volatile var remoteModule: AuraRemoteModule? = null
        private set
    @Volatile var syncModule: AuraSyncModule? = null
        private set
    @Volatile var backupModule: AuraBackupModule? = null
        private set
    @Volatile var musicModule: AuraMusicModule? = null
        private set
    @Volatile var speakerModule: AuraSpeakerModule? = null
        private set
    @Volatile var handoffProvider: LocalHandoffProvider? = null
        private set

    private val _devices = MutableStateFlow<List<Device>>(emptyList())
    val devices: StateFlow<List<Device>> = _devices.asStateFlow()

    private val _selected = MutableStateFlow<Device?>(null)
    val selected: StateFlow<Device?> = _selected.asStateFlow()

    private val _phase = MutableStateFlow(Phase.IDLE)
    val phase: StateFlow<Phase> = _phase.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    private val _connectedTo = MutableStateFlow<Device?>(null)
    val connectedTo: StateFlow<Device?> = _connectedTo.asStateFlow()

    private val _remote = MutableStateFlow<RemoteState?>(null)
    val remote: StateFlow<RemoteState?> = _remote.asStateFlow()

    private val _sas = MutableStateFlow<String?>(null)
    val sas: StateFlow<String?> = _sas.asStateFlow()

    private val _incoming = MutableStateFlow<IncomingRequest?>(null)
    val incoming: StateFlow<IncomingRequest?> = _incoming.asStateFlow()

    private val _pairedTvs = MutableStateFlow<List<PairedTv>>(emptyList())
    val pairedTvs: StateFlow<List<PairedTv>> = _pairedTvs.asStateFlow()

    private val _pairingCode = MutableStateFlow<String?>(null)
    val pairingCode: StateFlow<String?> = _pairingCode.asStateFlow()

    private val _localEndpoint = MutableStateFlow<String?>(null)
    val localEndpoint: StateFlow<String?> = _localEndpoint.asStateFlow()

    private val _showRemote = MutableStateFlow(false)
    val showRemote: StateFlow<Boolean> = _showRemote.asStateFlow()
    fun openRemote() { _showRemote.value = true }
    fun closeRemote() { _showRemote.value = false }

    val isCasting: Boolean get() = _connectedTo.value != null && connectedDeviceId != null

    private val _sendProgress = MutableStateFlow<Pair<Int, Int>?>(null)
    val sendProgress: StateFlow<Pair<Int, Int>?> = _sendProgress.asStateFlow()

    val canSendPlaylists: Boolean get() = connectedDeviceId != null

    var onConnected: (() -> Unit)? = null

    private val manualDevices = ConcurrentHashMap<String, Device>()
    private val castTracks = ConcurrentHashMap<String, Track>()
    @Volatile private var keepScanning = false
    private var networkCallbackRegistered = false
    private val reconnectLock = Mutex()
    private val userDisconnected = AtomicBoolean(false)

    private class AndroidVaultSecureStorage(
        private val context: Context,
        private val legacy: LocalSecureStorage,
    ) : SecureStorage {
        private val keyPrefix = "ac_amp_node:"
        private val indexKey = "${keyPrefix}__keys__"
        private val lock = Any()

        init {
            // Migrate any pre-P2.2 plaintext LocalSecureStorage keys into AndroidKeyStore-backed vault.
            synchronized(lock) {
                val legacyKeys = legacy.keys()
                if (legacyKeys.isNotEmpty()) {
                    val existing = loadIndex().toMutableSet()
                    for (k in legacyKeys) {
                        val v = legacy.get(k) ?: continue
                        if (AndroidSecureVault.get(context, keyPrefix + k) == null) {
                            AndroidSecureVault.put(context, keyPrefix + k, v)
                        }
                        existing.add(k)
                    }
                    saveIndex(existing)
                }
            }
        }

        private fun loadIndex(): Set<String> =
            AndroidSecureVault.get(context, indexKey)
                ?.split('\n')
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                ?.toSet()
                ?: emptySet()

        private fun saveIndex(keys: Set<String>) {
            AndroidSecureVault.put(context, indexKey, keys.joinToString("\n"))
        }

        override fun get(key: String): String? = synchronized(lock) {
            AndroidSecureVault.get(context, keyPrefix + key)
        }

        override fun put(key: String, value: String) = synchronized(lock) {
            AndroidSecureVault.put(context, keyPrefix + key, value)
            val updated = loadIndex() + key
            saveIndex(updated)
        }

        override fun remove(key: String) = synchronized(lock) {
            AndroidSecureVault.remove(context, keyPrefix + key)
            saveIndex(loadIndex() - key)
        }

        override fun keys(): Set<String> = synchronized(lock) { loadIndex() }
    }

    fun init(context: Context) {
        if (app != null) return
        val appCtx = context.applicationContext
        app = appCtx

        val prefs = appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val deviceId = prefs.getString(KEY_DEVICE_ID, null)?.takeIf { it.isNotBlank() }
            ?: "amp-android-${UUID.randomUUID().toString().take(8)}".also {
                prefs.edit().putString(KEY_DEVICE_ID, it).apply()
            }
        val deviceName = Build.MODEL?.takeIf { it.isNotBlank() }?.let { "AuraAmp ($it)" } ?: "AuraAmp Phone"

        val legacyStorage = LocalSecureStorage(namespace = "auraconnect_amp_phone")
        val storage: SecureStorage = AndroidVaultSecureStorage(appCtx, legacyStorage)
        val handoff = AndroidLocalHandoffProvider(
            context = appCtx,
            displayNameOverride = "AuraAmp",
        )
        handoffProvider = handoff
        no.aura.connect.handoff.AndroidHandoffRegistry.liveSnapshotSupplier = {
            com.aura.amp.repository.AuraSyncManager.buildLocalHandoffSnapshot(appCtx)
        }

        val connectNode = AuraConnectNode(
            device = DeviceInfo(
                id = deviceId,
                name = deviceName,
                platform = Platform.ANDROID,
                role = NodeRole.CLIENT,
                capabilities = setOf("aura.amp", "amp.player"),
            ),
            storage = storage,
            handoff = handoff,
        )

        val sync = AuraSyncModule(
            activeProfileIdProvider = {
                UserPreferences.getAuraCoreProfileId(appCtx).ifBlank { "p_admin" }
            },
            handoffProvider = handoff,
            onBundleApplied = { bundle ->
                scope.launch {
                    com.aura.amp.repository.AuraSyncManager.applyPeerBundle(appCtx, bundle)
                }
            },
            onSnapshotApplied = { snap ->
                scope.launch {
                    com.aura.amp.repository.AuraSyncManager.applyPeerSnapshot(appCtx, snap)
                }
            },
        )
        val play = AuraPlayModule(
            isReceiver = true,
            isController = true,
            localStateProvider = { AuraPlayReceiver.currentPlaybackState(deviceId) },
        )
        val remote = AuraRemoteModule()
        val backup = AuraBackupModule()
        val music = AuraMusicModule(
            onResolveStream = { req ->
                val targetId = connectedDeviceId
                val peerHost = targetId?.let { id ->
                    connectNode.connectedPeers.value.firstOrNull { it.device.id == id }?.endpoint?.host
                        ?: connectNode.pairedPeers.value.firstOrNull { it.device.id == id }?.lastEndpoint?.host
                }
                val file = LocalAudioManager.localFile(appCtx, req.trackId)
                if (file != null && !peerHost.isNullOrBlank()) {
                    val url = mediaServer.offer(file, peerHost)
                    if (url != null) {
                        MusicStreamDescriptor(
                            trackId = req.trackId,
                            url = url,
                            mimeType = "audio/mpeg",
                            codec = file.extension.uppercase().ifBlank { "AUDIO" },
                            isLocalFile = true,
                        )
                    } else null
                } else null
            },
        )
        val media = AuraMediaModule()
        val speaker = AuraSpeakerModule()

        connectNode.register(sync)
        connectNode.register(play)
        connectNode.register(remote)
        connectNode.register(backup)
        connectNode.register(music)
        connectNode.register(media)
        connectNode.register(speaker)

        node = connectNode
        syncModule = sync
        playModule = play
        remoteModule = remote
        backupModule = backup
        musicModule = music
        speakerModule = speaker

        AuraPlayReceiver.start(deviceId, play)

        connectNode.start()
        scope.launch {
            runCatching {
                connectNode.sessionState.collect {
                    if (_localEndpoint.value == null) {
                        localLanIpv4()?.let { ip ->
                            _localEndpoint.value = "$ip:${NodeEndpoint.DEFAULT_PORT}"
                        }
                    }
                }
            }
        }
        acquireMulticastLock(appCtx)

        // Observe discovered LAN/Tailscale nodes
        scope.launch {
            connectNode.discoveredNodes.collect { nodes ->
                val discovered = nodes
                    .filter { it.deviceId != deviceId && it.role != NodeRole.CORE }
                    .map {
                        Device(
                            name = it.name,
                            host = it.endpoint.host,
                            port = it.endpoint.port,
                            deviceId = it.deviceId,
                            platform = it.platform,
                        )
                    }
                val merged = LinkedHashMap<String, Device>()
                fun putPreferred(dev: Device) {
                    val key = dev.deviceId?.takeIf { it.isNotBlank() } ?: "${dev.host}:${dev.port}"
                    val existing = merged[key]
                    if (existing == null) {
                        merged[key] = dev
                    } else {
                        val curUrl = "https://${existing.host}:${existing.port}"
                        val candUrl = "https://${dev.host}:${dev.port}"
                        if (AuraSdkBridge.prioritizeEndpoints(listOf(curUrl, candUrl)).firstOrNull() == candUrl) {
                            merged[key] = dev
                        }
                    }
                }
                discovered.forEach(::putPreferred)
                manualDevices.values.forEach(::putPreferred)
                main.post {
                    _devices.value = merged.values.toList()
                    autoSelect()
                }
            }
        }

        // Observe paired & live connected peers
        suspend fun updatePairedPeersUi(peers: List<no.aura.connect.model.PairedPeer>) {
            val connectedIds = connectNode.connectedPeers.value.map { it.device.id }.toSet()
            val list = peers
                .filter { it.device.role != NodeRole.CORE && it.device.id != deviceId }
                .map { peer ->
                    val ep = peer.lastEndpoint
                    val host = ep?.host.orEmpty()
                    val port = ep?.port ?: NodeEndpoint.DEFAULT_PORT
                    PairedTv(
                        deviceId = peer.device.id,
                        name = peer.device.name,
                        device = Device(peer.device.name, host, port, peer.device.id, peer.device.platform),
                        type = peer.device.platform.name,
                        isConnected = peer.device.id in connectedIds,
                    )
                }
            main.post { _pairedTvs.value = list }
            runCatching {
                handoff.publishLocalSnapshot(com.aura.amp.repository.AuraSyncManager.buildLocalHandoffSnapshot(appCtx))
            }
        }
        scope.launch {
            connectNode.pairedPeers.collect { peers -> updatePairedPeersUi(peers) }
        }
        scope.launch {
            connectNode.connectedPeers.collect { updatePairedPeersUi(connectNode.pairedPeers.value) }
        }
        scope.launch {
            runCatching {
                handoff.publishLocalSnapshot(com.aura.amp.repository.AuraSyncManager.buildLocalHandoffSnapshot(appCtx))
            }
        }

        // Observe live playback state pushed over play.state
        scope.launch {
            play.remoteStates.collect { states ->
                val targetId = connectedDeviceId ?: return@collect
                val remotePlay = states[targetId] ?: return@collect
                main.post { applyPlaybackState(remotePlay) }
            }
        }

        // Observe push-triggered incoming pairing requests
        scope.launch {
            connectNode.incomingPairPrompt.collect { prompt ->
                main.post {
                    _incoming.value = prompt?.let { IncomingRequest(name = it.requesterName, sas = it.pin) }
                }
            }
        }

        // Resume casting if the previously active TV is online
        scope.launch {
            val lastActive = prefs.getString(KEY_ACTIVE_TV, null) ?: return@launch
            val peer = connectNode.pairedPeers.value.firstOrNull { it.device.id == lastActive } ?: return@launch
            if (connectNode.connectToPairedPeer(peer.device.id).isSuccess) {
                val state = play.requestState(peer.device.id)
                if (state != null && connectedDeviceId == null) {
                    val ep = peer.lastEndpoint
                    val tv = PairedTv(
                        deviceId = peer.device.id,
                        name = peer.device.name,
                        device = Device(peer.device.name, ep?.host.orEmpty(), ep?.port ?: NodeEndpoint.DEFAULT_PORT, peer.device.id, peer.device.platform),
                        type = peer.device.platform.name,
                    )
                    main.post {
                        activate(tv)
                        applyPlaybackState(state)
                    }
                }
            }
        }

        registerNetworkWatcher(appCtx)
        scan()
    }

    private fun applyPlaybackState(state: PlaybackState) {
        val current = state.currentItem
        val repeatMode = when (state.repeatMode) {
            RepeatModeWire.OFF -> RepeatMode.OFF
            RepeatModeWire.ALL -> RepeatMode.ALL
            RepeatModeWire.ONE -> RepeatMode.ONE
        }
        val upcoming = state.queue.map {
            QueueItem(id = it.id, title = it.title, artist = it.artist, cover = it.coverUrl.orEmpty())
        }
        _remote.value = RemoteState(
            title = current?.title.orEmpty(),
            artist = current?.artist.orEmpty(),
            album = current?.album.orEmpty(),
            artwork = current?.coverUrl.orEmpty(),
            positionMs = state.positionMs,
            durationMs = state.durationMs,
            playing = state.playing,
            active = true,
            shuffle = state.shuffle,
            repeat = repeatMode != RepeatMode.OFF,
            index = state.currentIndex,
            queueOffset = 0,
            queueItems = upcoming,
            auraplay = 2,
            updatedAt = state.updatedAtMs,
            repeatMode = repeatMode,
        )
    }

    private fun registerNetworkWatcher(context: Context) {
        if (networkCallbackRegistered) return
        networkCallbackRegistered = true
        runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            val req = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build()
            cm.registerNetworkCallback(req, object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = recoverConnection()
                override fun onLinkPropertiesChanged(network: Network, linkProperties: android.net.LinkProperties) = recoverConnection()
            })
        }
    }

    private fun recoverConnection() {
        val id = connectedDeviceId ?: return
        if (userDisconnected.get()) return
        scope.launch {
            if (!reconnectLock.tryLock()) return@launch
            try {
                runCatching { mediaServer.restart() }
                for (attempt in 0 until 3) {
                    if (userDisconnected.get() || connectedDeviceId != id) return@launch
                    val res = node?.connectToPairedPeer(id)
                    if (res?.isSuccess == true) {
                        playModule?.requestState(id)?.let { st -> main.post { applyPlaybackState(st) } }
                        return@launch
                    }
                    delay(AuraSdkBridge.nextReconnectDelayMs(attempt, 500L, 15_000L))
                }
            } finally {
                reconnectLock.unlock()
            }
        }
    }

    fun answerIncoming(allow: Boolean) {
        _incoming.value = null
        if (!allow) {
            node?.dismissIncomingPairPrompt()
        }
    }

    fun confirmSas(matches: Boolean) {
        _sas.value = null
        _phase.value = if (matches) Phase.AWAITING_APPROVAL else Phase.FAILED
        _message.value = if (matches) tr("Approve on the TV…") else tr("Pairing stopped: the numbers didn't match.")
    }

    private fun activate(tv: PairedTv) {
        connectedDeviceId = tv.deviceId
        _connectedTo.value = tv.device
        _phase.value = Phase.CONNECTED
        _message.value = tr("Playing on %s", tv.name)
        keepScanning = false
        app?.let { AuraPlayCastService.start(it) }
        app?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.edit()?.putString(KEY_ACTIVE_TV, tv.deviceId)?.apply()
        scope.launch {
            playModule?.requestState(tv.deviceId)?.let { st -> main.post { applyPlaybackState(st) } }
        }
    }

    fun playOn(tv: PairedTv) {
        if (connectedDeviceId == tv.deviceId) return
        userDisconnected.set(false)
        if (connectedDeviceId != null) playOnPhone(handBack = false)
        _message.value = tr("Connecting to %s …", tv.name)
        scope.launch {
            val connectNode = node ?: return@launch
            val direct = connectNode.connectToPairedPeer(tv.deviceId)
            var ok = direct.isSuccess
            if (!ok) {
                val context = app
                if (context != null) {
                    val tailnetAddrs = com.aura.amp.ui.components.tailnetAddresses(context, tv.name, tv.type)
                    for (addr in tailnetAddrs) {
                        val ep = parseEndpoint(addr) ?: continue
                        if (connectNode.connectToPairedPeer(tv.deviceId, ep).isSuccess) {
                            ok = true
                            break
                        }
                    }
                }
            }
            main.post {
                if (ok) {
                    activate(tv)
                    onConnected?.invoke()
                } else {
                    _phase.value = Phase.FAILED
                    _message.value = tr("%s didn't answer — playing on this phone", tv.name)
                }
            }
        }
    }

    fun playOnPhone(handBack: Boolean = true) {
        val id = connectedDeviceId ?: return
        userDisconnected.set(true)
        val state = _remote.value
        val handOver = if (handBack && state != null) handBackQueue(state) else null
        if (handBack) {
            scope.launch { playModule?.sendCommand(id, PlayCommand(action = PlayAction.PAUSE)) }
        }
        mediaServer.stop()
        connectedDeviceId = null
        _connectedTo.value = null
        _remote.value = null
        _phase.value = Phase.IDLE
        _message.value = tr("Playing on this phone")
        app?.let { AuraPlayCastService.stop(it) }
        app?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.edit()?.remove(KEY_ACTIVE_TV)?.apply()
        handOver?.let { (tracks, positionMs) ->
            AudioPlayerManager.endMirror()
            if (state?.playing == true) AudioPlayerManager.playQueue(tracks, 0, app, positionMs)
            else AudioPlayerManager.loadQueue(tracks, positionMs)
        }
    }

    fun forget(tv: PairedTv) {
        if (connectedDeviceId == tv.deviceId) playOnPhone(handBack = false)
        scope.launch { node?.unpairPeer(tv.deviceId) }
        _message.value = tr("Forgot %s", tv.name)
    }

    fun openPairingWindow() {
        val connectNode = node ?: return
        val session = connectNode.startPairingSession()
        val ip = localLanIpv4()
        if (!ip.isNullOrBlank()) {
            _localEndpoint.value = "$ip:${NodeEndpoint.DEFAULT_PORT}"
        }
        _pairingCode.value = session.pin
        val ep = _localEndpoint.value.orEmpty()
        _message.value = if (ep.isNotBlank()) tr("Pairing code: %s • %s", session.pin, ep) else tr("Pairing code: %s", session.pin)
    }

    fun closePairingWindow() {
        _pairingCode.value = null
    }

    suspend fun syncWithPairedPeers(): Result<Int> {
        val ctx = app ?: return Result.failure(IllegalStateException("AuraConnect not initialized"))
        val connectNode = node ?: return Result.failure(IllegalStateException("AuraConnect not initialized"))
        val mod = syncModule ?: return Result.failure(IllegalStateException("AuraSync module missing"))
        val peers = _pairedTvs.value
        if (peers.isEmpty()) return Result.success(0)
        val snap = com.aura.amp.repository.AuraSyncManager.buildLocalHandoffSnapshot(ctx)
        var syncedCount = 0
        var lastError: Throwable? = null
        for (peer in peers) {
            val connected = connectNode.connectedPeers.value.any { it.device.id == peer.deviceId } ||
                connectNode.connectToPairedPeer(peer.deviceId).onFailure { lastError = it }.isSuccess
            if (!connected) continue
            mod.pushSnapshot(snap)
            val pulled = mod.pullSnapshot(peer.deviceId)
            if (pulled != null) {
                com.aura.amp.repository.AuraSyncManager.applyPeerSnapshot(ctx, pulled)
            }
            syncedCount++
        }
        return if (syncedCount > 0 || lastError == null) {
            Result.success(syncedCount)
        } else {
            Result.failure(lastError ?: IllegalStateException("No paired device responded"))
        }
    }

    @Volatile private var multicastLock: android.net.wifi.WifiManager.MulticastLock? = null

    private fun acquireMulticastLock(context: Context) {
        if (multicastLock?.isHeld == true) return
        runCatching {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? android.net.wifi.WifiManager
            multicastLock = wm?.createMulticastLock("AuraAmpConnect")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }
    }

    private fun localLanIpv4(): String? = runCatching {
        java.net.NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            .filter { it.isUp && !it.isLoopback && !it.isVirtual }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<java.net.Inet4Address>()
            .firstOrNull { !it.isLoopbackAddress && !it.isLinkLocalAddress }
            ?.hostAddress
    }.getOrNull()

    fun scan(forceFromSettings: Boolean = false) {
        app?.let(::acquireMulticastLock)
        node?.triggerDiscoveryScan()
        if (_connectedTo.value != null && !forceFromSettings) return
        _phase.value = Phase.SCANNING
        _message.value = tr("Searching for AURA devices…")
        autoSelect()
    }

    fun setConnectScreenVisible(visible: Boolean) {
        if (_connectedTo.value != null) return
        keepScanning = visible
        if (visible) scan()
        else if (_phase.value == Phase.SCANNING) _phase.value = Phase.IDLE
    }

    fun select(device: Device) {
        _selected.value = device
        val connectNode = node
        if (connectNode != null && device.host.isNotBlank()) {
            scope.launch {
                val ep = NodeEndpoint(
                    host = device.host,
                    port = device.port,
                    isTailscale = DiscoveryProvider.isTailscaleHost(device.host),
                )
                val res = connectNode.requestPairingPrompt(ep)
                if (res.isSuccess) {
                    main.post {
                        _message.value = tr("Enter the 6-digit code shown on %s", device.name)
                    }
                }
            }
        }
    }

    fun addManual(hostPort: String): Device? {
        val ep = parseEndpoint(hostPort) ?: return null
        val d = Device("TV ${ep.host}", ep.host, ep.port)
        manualDevices["${d.host}:${d.port}"] = d
        node?.addManualEndpoint(ep.host, ep.port, d.name, NodeRole.CLIENT)
        _devices.value = (_devices.value.filterNot { it.host == d.host && it.port == d.port }) + d
        _selected.value = d
        return d
    }

    fun savedArl(): String? = app?.let { UserPreferences.getDeezerArlToken(it) }
        ?.trim()
        ?.takeIf { it.matches(Regex("[a-fA-F0-9]{100,256}")) }

    fun connect(device: Device, code: String, sendArl: Boolean) {
        val pin = code.filter { it.isDigit() }
        if (pin.length != 6) {
            _message.value = tr("The code from the TV has 6 digits.")
            _phase.value = Phase.FAILED
            return
        }
        keepScanning = false
        userDisconnected.set(false)
        _selected.value = device
        _phase.value = Phase.CONNECTING
        _message.value = tr("Connecting to %s…", device.name)

        scope.launch {
            val connectNode = node
            if (connectNode == null) {
                main.post {
                    _phase.value = Phase.FAILED
                    _message.value = tr("AuraConnect is not initialized")
                }
                return@launch
            }
            val endpoint = NodeEndpoint(
                host = device.host,
                port = device.port,
                isTailscale = DiscoveryProvider.isTailscaleHost(device.host),
            )
            val result = connectNode.pairWithPin(endpoint, pin)
            main.post {
                _sas.value = null
                result.onSuccess { paired ->
                    val pairedDevice = device.copy(
                        name = paired.device.name.ifBlank { device.name },
                        deviceId = paired.device.id,
                        platform = paired.device.platform,
                    )
                    val tv = PairedTv(paired.device.id, pairedDevice.name, pairedDevice, paired.device.platform.name)
                    activate(tv)
                    app?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.edit()
                        ?.putString(KEY_LAST_TV, pairedDevice.name)
                        ?.putString(KEY_ACTIVE_TV, paired.device.id)
                        ?.apply()
                    onConnected?.invoke()
                    if (sendArl) {
                        val arl = savedArl()
                        val ctx = app
                        if (!arl.isNullOrBlank() && ctx != null) {
                            scope.launch {
                                val profileId = UserPreferences.getAuraCoreProfileId(ctx).ifBlank { "p_admin" }
                                val profileName = UserPreferences.getAuraCoreProfileName(ctx).ifBlank { "Hovedprofil" }
                                syncModule?.pushBundle(
                                    ProfileBundle(
                                        profileId = profileId,
                                        name = profileName,
                                        updatedAt = System.currentTimeMillis(),
                                    ).withDeezerArl(arl)
                                )
                            }
                        }
                    }
                }.onFailure { err ->
                    _phase.value = Phase.FAILED
                    _message.value = err.message ?: tr("Pairing failed (check the code and that the TV is on)")
                }
            }
        }
    }

    fun disconnect() = playOnPhone()

    // ---- Remote control (`play.command`) ----

    fun pause() = sendPlayCommand(PlayCommand(action = PlayAction.PAUSE))
    fun resume() = sendPlayCommand(PlayCommand(action = PlayAction.PLAY))
    fun next() = sendPlayCommand(PlayCommand(action = PlayAction.NEXT))
    fun previous() = sendPlayCommand(PlayCommand(action = PlayAction.PREVIOUS))
    fun togglePlay() = if (_remote.value?.playing == true) pause() else resume()
    fun seek(positionMs: Long) = sendPlayCommand(PlayCommand(action = PlayAction.SEEK, positionMs = positionMs.coerceAtLeast(0L)))
    fun setShuffle(on: Boolean) = sendPlayCommand(PlayCommand(action = PlayAction.SET_SHUFFLE, shuffle = on))
    fun setRepeat(on: Boolean) = setRepeatMode(if (on) RepeatMode.ALL else RepeatMode.OFF)

    fun setRepeatMode(mode: RepeatMode): Boolean {
        _remote.value = _remote.value?.copy(repeat = mode != RepeatMode.OFF, repeatMode = mode)
        val wire = when (mode) {
            RepeatMode.OFF -> RepeatModeWire.OFF
            RepeatMode.ALL -> RepeatModeWire.ALL
            RepeatMode.ONE -> RepeatModeWire.ONE
        }
        return sendPlayCommand(PlayCommand(action = PlayAction.SET_REPEAT, repeatMode = wire))
    }

    fun cycleRepeat() {
        val current = _remote.value?.repeatMode ?: RepeatMode.OFF
        val next = when (current) {
            RepeatMode.OFF -> RepeatMode.ALL
            RepeatMode.ALL -> RepeatMode.ONE
            RepeatMode.ONE -> RepeatMode.OFF
        }
        setRepeatMode(next)
    }

    fun removeFromQueue(index: Int) = sendPlayCommand(PlayCommand(action = PlayAction.QUEUE_REMOVE, fromIndex = index))
    fun moveInQueue(fromIndex: Int, toIndex: Int) =
        sendPlayCommand(PlayCommand(action = PlayAction.QUEUE_MOVE, fromIndex = fromIndex, toIndex = toIndex))
    fun clearUpcoming() = sendPlayCommand(PlayCommand(action = PlayAction.QUEUE_CLEAR))

    private fun sendPlayCommand(cmd: PlayCommand): Boolean {
        val id = connectedDeviceId ?: return false.also { _message.value = tr("Not connected to a TV") }
        scope.launch {
            val sent = playModule?.sendCommand(id, cmd) == true
            if (!sent) {
                // Attempt reconnect and single retry
                node?.connectToPairedPeer(id)
                val retry = playModule?.sendCommand(id, cmd) == true
                if (!retry) {
                    main.post { _message.value = tr("Command failed") }
                }
            }
        }
        return true
    }

    fun queue(track: Track, next: Boolean = false): Boolean {
        val id = connectedDeviceId ?: return false
        if (track.isAlbum || track.title.isBlank()) {
            queueError("Select a playable song to add it to the TV queue.")
            return true
        }
        rememberCast(listOf(track))
        val item = toPlayMediaItem(track)
        scope.launch {
            val ok = playModule?.sendCommand(id, PlayCommand(action = PlayAction.QUEUE_ADD, item = item, playNext = next)) == true
            if (!ok) {
                node?.connectToPairedPeer(id)
                val retry = playModule?.sendCommand(id, PlayCommand(action = PlayAction.QUEUE_ADD, item = item, playNext = next)) == true
                if (!retry) {
                    val deviceName = _connectedTo.value?.name ?: tr("The TV")
                    main.post { queueError(tr("%s did not accept the queue change.", deviceName)) }
                }
            }
        }
        return true
    }

    fun castQueue(tracks: List<Track>, startIndex: Int = 0, positionMs: Long = 0L): String {
        val id = connectedDeviceId ?: return "Not connected to TV".also { _message.value = it }
        val playable = tracks.filter { !it.isAlbum && it.title.isNotBlank() }
        if (playable.isEmpty()) return "Couldn't send to the TV".also { _message.value = it }
        val start = tracks.getOrNull(startIndex)?.let { playable.indexOf(it) }?.takeIf { it >= 0 } ?: 0
        val ordered = (playable.drop(start) + playable.take(start)).take(TV_QUEUE_LIMIT + 1)
        rememberCast(ordered)
        val items = ordered.map(::toPlayMediaItem)
        val targetName = _connectedTo.value?.name ?: "TV"
        scope.launch {
            val req = CastRequest(items = items, startIndex = 0, positionMs = positionMs.coerceAtLeast(0L), autoPlay = true)
            var sent = playModule?.cast(id, req) == true
            if (!sent) {
                node?.connectToPairedPeer(id)
                sent = playModule?.cast(id, req) == true
            }
            main.post {
                if (sent) {
                    _message.value = "Playing on $targetName"
                } else {
                    fallBackToPhone { AudioPlayerManager.playQueue(ordered, 0, app, positionMs) }
                }
            }
        }
        return "Playing on $targetName"
    }

    /** Push local playlists & liked tracks inside an atomic `AuraSnapshot` over `sync.*` to the connected peer. */
    fun sendPlaylists(playlists: List<Triple<String, String, List<Track>>>, liked: List<Track>?): Boolean {
        val id = connectedDeviceId ?: return false.also { _message.value = tr("Not connected to TV") }
        _message.value = tr("Sending to the TV…")
        scope.launch {
            val likedIds = liked.orEmpty().filter { !it.isAlbum }.map { it.id }
            val ampBundle = AuraAmpBundle(
                likedTrackIds = likedIds,
                updatedAt = System.currentTimeMillis(),
            )
            val playlistsJson = kotlinx.serialization.json.buildJsonObject {
                put("updatedAt", kotlinx.serialization.json.JsonPrimitive(System.currentTimeMillis()))
                put(
                    "playlists",
                    kotlinx.serialization.json.buildJsonArray {
                        for ((pid, title, tracks) in playlists) {
                            add(
                                kotlinx.serialization.json.buildJsonObject {
                                    put("id", kotlinx.serialization.json.JsonPrimitive(pid))
                                    put("name", kotlinx.serialization.json.JsonPrimitive(title))
                                    put(
                                        "tracks",
                                        kotlinx.serialization.json.buildJsonArray {
                                            for (t in tracks.filter { !it.isAlbum }) {
                                                add(
                                                    kotlinx.serialization.json.buildJsonObject {
                                                        put("id", kotlinx.serialization.json.JsonPrimitive(t.id))
                                                        put("title", kotlinx.serialization.json.JsonPrimitive(t.title))
                                                        put("artist", kotlinx.serialization.json.JsonPrimitive(t.artist))
                                                        put("album", kotlinx.serialization.json.JsonPrimitive(t.album))
                                                        put("coverUrl", kotlinx.serialization.json.JsonPrimitive(t.coverUrl))
                                                        put("durationMs", kotlinx.serialization.json.JsonPrimitive(t.durationSeconds * 1000L))
                                                        put("origin", kotlinx.serialization.json.JsonPrimitive(t.origin))
                                                    }
                                                )
                                            }
                                        },
                                    )
                                }
                            )
                        }
                    },
                )
            }
            val now = System.currentTimeMillis()
            val current = syncModule?.snapshot?.value ?: no.aura.connect.model.AuraSnapshot(
                snapshotId = "amp-$now",
                createdAt = now,
                sourceApp = "AuraAmp",
                sourceDeviceId = node?.currentDeviceInfo()?.id ?: "amp-android",
                core = no.aura.connect.model.CoreBundle(
                    activeProfileId = app?.let { UserPreferences.getAuraCoreProfileId(it) }.orEmpty().ifBlank { "p_admin" },
                    profiles = emptyList(),
                ),
            )
            val updated = current
                .withModule(AuraAmpBundle.MODULE_KEY, ampBundle)
                .copy(modules = current.modules + (AuraAmpBundle.MODULE_KEY to AuraJson.encodeToJsonElement(AuraAmpBundle.serializer(), ampBundle)) + ("amp_playlists" to playlistsJson))
            val sent = syncModule?.pushSnapshot(updated) == true
            main.post {
                _message.value = if (sent) tr("Sent to the TV") else tr("Couldn't send the playlists")
            }
        }
        return true
    }

    private fun toPlayMediaItem(t: Track): PlayMediaItem {
        val sourceRef = when (t.origin) {
            "deezer" -> t.id.removePrefix("deezer:").takeIf { it.all(Char::isDigit) }
            "local" -> t.id
            "plex" -> t.id.removePrefix("plex:")
            "jellyfin" -> t.id.removePrefix("jellyfin:")
            "emby" -> t.id.removePrefix("emby:")
            "amc" -> t.id.removePrefix("amc:")
            else -> null
        }
        return PlayMediaItem(
            id = t.id,
            title = t.title,
            artist = t.artist,
            album = t.album,
            durationMs = t.durationSeconds * 1000L,
            coverUrl = t.coverUrl.takeIf { it.startsWith("https://") },
            streamUrl = null,
            source = t.origin.ifBlank { "catalog" },
            sourceRef = sourceRef,
        )
    }

    private fun rememberCast(tracks: List<Track>) {
        tracks.forEach { t ->
            castTracks[t.id] = t
            if (t.origin == "deezer" && t.id.all(Char::isDigit)) {
                castTracks["deezer:${t.id}"] = t
            }
        }
        if (castTracks.size > 2_000) castTracks.clear()
    }

    private fun handBackQueue(state: RemoteState): Pair<List<Track>, Long>? {
        val tracks = state.queueItems.map { item ->
            castTracks[item.id] ?: Track(
                id = "tv:${item.title}|${item.artist}",
                title = item.title,
                artist = item.artist,
                coverUrl = item.cover,
                origin = "deezer",
            )
        }.filter { it.title.isNotBlank() }
        if (tracks.isEmpty()) return null
        val elapsed = if (state.playing) System.currentTimeMillis() - state.updatedAt else 0L
        return tracks to (state.positionMs + elapsed).coerceAtLeast(0L)
    }

    private fun queueError(message: String) {
        _message.value = message
        app?.let { Toast.makeText(it, message, Toast.LENGTH_LONG).show() }
    }

    private fun fallBackToPhone(then: () -> Unit) {
        val name = _connectedTo.value?.name ?: tr("The TV")
        playOnPhone(handBack = false)
        _message.value = tr("%s didn't answer — playing on this phone", name)
        app?.let { Toast.makeText(it, tr("%s didn't answer — playing on this phone", name), Toast.LENGTH_LONG).show() }
        then()
    }

    private fun parseEndpoint(raw: String): NodeEndpoint? {
        val trimmed = raw.trim()
            .removePrefix("https://")
            .removePrefix("http://")
            .removePrefix("wss://")
            .removePrefix("ws://")
            .substringBefore("/")
        if (trimmed.isBlank()) return null
        val host = when {
            trimmed.startsWith("[") -> trimmed.substring(1).substringBefore("]")
            trimmed.count { it == ':' } == 1 -> trimmed.substringBefore(':')
            else -> trimmed
        }
        val port = when {
            trimmed.startsWith("[") -> trimmed.substringAfter("]", "").removePrefix(":").toIntOrNull()
            trimmed.count { it == ':' } == 1 -> trimmed.substringAfter(':').toIntOrNull()
            else -> null
        } ?: NodeEndpoint.DEFAULT_PORT
        if (host.isBlank()) return null
        return NodeEndpoint(host = host, port = port, isTailscale = DiscoveryProvider.isTailscaleHost(host))
    }

    private fun autoSelect() {
        val current = _selected.value
        if (current != null && _devices.value.any { it.host == current.host && it.port == current.port }) return
        val last = app?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.getString(KEY_LAST_TV, null)
        _selected.value = _devices.value.firstOrNull { it.name == last } ?: _devices.value.singleOrNull() ?: current
    }
}
