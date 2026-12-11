package no.aura.connect

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonElement
import no.aura.connect.handoff.LocalHandoffProvider
import no.aura.connect.handoff.createDefaultLocalHandoffProvider
import no.aura.connect.model.AuraJson
import no.aura.connect.model.AuraSnapshot
import no.aura.connect.model.ConnectedPeer
import no.aura.connect.model.DeviceInfo
import no.aura.connect.model.Envelope
import no.aura.connect.model.NodeEndpoint
import no.aura.connect.model.NodeRole
import no.aura.connect.model.PairedPeer
import no.aura.connect.model.Platform
import no.aura.connect.model.SessionState
import no.aura.connect.registry.AuraModule
import no.aura.connect.registry.AuraModuleContext
import no.aura.connect.storage.LocalSecureStorage
import no.aura.connect.storage.SecureStorage
import no.aura.connect.transport.AuraCrypto
import no.aura.connect.transport.DiscoveredNode
import no.aura.connect.transport.DiscoveryProvider
import no.aura.connect.transport.EcKeyPairMaterial
import no.aura.connect.transport.EncryptedChannel
import no.aura.connect.transport.IncomingPairPrompt
import no.aura.connect.transport.NodeTransport
import no.aura.connect.transport.PairingEngine
import no.aura.connect.transport.PairingPromptRequest
import no.aura.connect.transport.PairingPromptResponse
import no.aura.connect.transport.PairingSession
import no.aura.connect.transport.createPlatformDiscoveryProvider
import no.aura.connect.transport.createPlatformNodeTransport
import no.aura.connect.util.currentTimeMillis

@Serializable
private data class SystemHelloPayload(
    val device: DeviceInfo,
    val capabilities: Set<String>,
)

/**
 * Primary entrypoint for every Aura application (`AuraAmp`, `AuraBox`, `AuraCore`, `AuraHome`).
 *
 * Manages:
 *  - Single mDNS (`_auraconnect._tcp`) + Tailscale/manual discovery
 *  - 6-digit one-time PIN + P-256 ECDH pairing persisted once in [SecureStorage]
 *  - Single persistent AES-256-GCM encrypted WebSocket channel per connected peer
 *  - Capability-advertised `system.hello` handshake & hub relay routing (when [NodeRole.CORE])
 *  - Pluggable [AuraModule] registry (`sync`, `play`, `remote`, `backup`, `music`, `media`, …)
 */
class AuraConnectNode(
    private val device: DeviceInfo,
    private val storage: SecureStorage = LocalSecureStorage(namespace = "auraconnect_${device.id}"),
    private val listenPort: Int = NodeEndpoint.DEFAULT_PORT,
    private val discovery: DiscoveryProvider = createPlatformDiscoveryProvider(),
    private val transport: NodeTransport = createPlatformNodeTransport(),
    val handoff: LocalHandoffProvider = createDefaultLocalHandoffProvider(
        packageId = "no.aura.${device.id}",
        displayName = device.name,
    ),
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val modules = LinkedHashMap<String, AuraModule>()
    private val channels = LinkedHashMap<String, EncryptedChannel>()
    private val channelJobs = LinkedHashMap<String, Job>()
    private val pendingReplies = LinkedHashMap<String, CompletableDeferred<Envelope>>()
    private val pairedMap = LinkedHashMap<String, PairedPeer>()
    private val connectedMap = LinkedHashMap<String, ConnectedPeer>()
    private var cachedKeyPair: EcKeyPairMaterial? = null

    private val _sessionState = MutableStateFlow<SessionState>(SessionState.Disconnected)
    val sessionState: StateFlow<SessionState> = _sessionState.asStateFlow()

    private val _pairedPeers = MutableStateFlow<List<PairedPeer>>(emptyList())
    val pairedPeers: StateFlow<List<PairedPeer>> = _pairedPeers.asStateFlow()

    private val _connectedPeers = MutableStateFlow<List<ConnectedPeer>>(emptyList())
    val connectedPeers: StateFlow<List<ConnectedPeer>> = _connectedPeers.asStateFlow()

    private val _incomingPairPrompt = MutableStateFlow<IncomingPairPrompt?>(null)
    val incomingPairPrompt: StateFlow<IncomingPairPrompt?> = _incomingPairPrompt.asStateFlow()

    private val requesterEndpoints = LinkedHashMap<String, NodeEndpoint>()

    val discoveredNodes: StateFlow<List<DiscoveredNode>> get() = discovery.discovered

    private val pairingEngine = PairingEngine(
        localDeviceProvider = ::currentDeviceInfo,
        localKeyPairProvider = ::getOrCreateIdentityKeyPair,
        onPeerPaired = ::savePairedPeer,
    )

    private val moduleContext = object : AuraModuleContext {
        override val localDevice: DeviceInfo get() = currentDeviceInfo()
        override val connectedPeers: StateFlow<List<ConnectedPeer>> get() = _connectedPeers.asStateFlow()
        override val scope: CoroutineScope get() = this@AuraConnectNode.scope

        override suspend fun send(envelope: Envelope): Boolean = this@AuraConnectNode.send(envelope)

        override suspend fun request(envelope: Envelope, timeoutMs: Long): Envelope? =
            this@AuraConnectNode.request(envelope, timeoutMs)

        override suspend fun broadcast(module: String, action: String, payload: JsonElement): Int =
            this@AuraConnectNode.broadcast(module, action, payload)
    }

    init {
        loadPersistedPeers()
    }

    /** Current local [DeviceInfo] enriched with all registered module capabilities. */
    fun currentDeviceInfo(): DeviceInfo = device.copy(
        capabilities = device.capabilities + modules.values.flatMap { it.capabilities }.toSet(),
    )

    /** Register a feature module (`AuraSyncModule`, `AuraPlayModule`, `AuraRemoteModule`, etc.). */
    fun <T : AuraModule> register(module: T): T {
        modules[module.id] = module
        module.onAttach(moduleContext)
        return module
    }

    /** Retrieve a previously registered module by its namespace ID. */
    @Suppress("UNCHECKED_CAST")
    fun <T : AuraModule> module(id: String): T? = modules[id] as? T

    /** Start the node asynchronously (returns startup [Job]). */
    fun start(): Job = scope.launch {
        startAndAwaitReady()
    }

    /** Start server listening, mDNS advertising/browsing, and auto-connect to known paired peers. */
    suspend fun startAndAwaitReady() {
        getOrCreateIdentityKeyPair()
        _sessionState.value = SessionState.Discovering

        runCatching {
            transport.startServer(
                port = listenPort,
                localDeviceId = device.id,
                pairingEngine = pairingEngine,
                resolvePeerKey = { peerId -> pairedMap[peerId]?.sharedKeyBase64 },
                onChannelAccepted = { channel -> attachChannel(channel, initiateHello = true) },
                onPairingRequested = { req, remoteHost ->
                    handleIncomingPairingPrompt(req, remoteHost)
                },
            )
        }

        val advertisedPort = transport.actualPort.takeIf { it > 0 } ?: listenPort
        discovery.startAdvertising(currentDeviceInfo(), advertisedPort)
        discovery.startBrowsing()

        // Automatically reconnect to previously paired nodes (preferring CORE)
        for (peer in pairedMap.values.sortedByDescending { it.device.role == NodeRole.CORE }) {
            val ep = peer.lastEndpoint ?: continue
            if (channels[peer.device.id]?.isOpen != true) {
                scope.launch {
                    connectToPairedPeer(peer.device.id, ep)
                }
            }
        }
        refreshSessionState()
    }

    /** Stop all channels, discovery, and server listeners cleanly. */
    suspend fun stop() {
        pairingEngine.cancelPairingSession()
        channelJobs.values.forEach { it.cancel() }
        channelJobs.clear()
        channels.values.forEach { it.close() }
        channels.clear()
        connectedMap.clear()
        _connectedPeers.value = emptyList()
        modules.values.forEach { it.onDetach() }
        discovery.stop()
        transport.stop()
        _sessionState.value = SessionState.Disconnected
        scope.cancel()
    }

    /**
     * Quick onboarding helper: wait up to [timeoutMs] (default 1.5s) for a `CORE` (AuraCore) server
     * to appear via mDNS (`_auraconnect._tcp`) or registered Tailscale/manual endpoints.
     */
    suspend fun discoverCoreServer(timeoutMs: Long = 1_500L): DiscoveredNode? {
        discovery.discovered.value.firstOrNull { it.role == NodeRole.CORE }?.let { return it }
        return withTimeoutOrNull(timeoutMs) {
            discovery.discovered.first { list -> list.any { it.role == NodeRole.CORE } }
                .first { it.role == NodeRole.CORE }
        }
    }

    /**
     * Adopt AuraCore pairing credentials and trusted peers from an imported [AuraSnapshot]
     * (e.g. via `handoff.importFromApp("no.aura.amp")`) so this app is immediately paired with
     * AuraCore without asking the user for a new PIN.
     */
    fun applyImportedPairing(snapshot: AuraSnapshot): PairedPeer? {
        val coreCreds = snapshot.core.pairedCore
        var corePeer: PairedPeer? = null
        if (coreCreds != null) {
            val endpoint = parseEndpoint(coreCreds.lanUrl) ?: coreCreds.tailscaleUrl?.let(::parseEndpoint)
            val derivedShared = snapshot.core.trustedPeers
                .firstOrNull { it.deviceId == coreCreds.coreDeviceId }
                ?.sharedSecretBase64
                ?: coreCreds.clientPrivateKeyBase64
            corePeer = PairedPeer(
                device = DeviceInfo(
                    id = coreCreds.coreDeviceId,
                    name = coreCreds.coreName,
                    platform = Platform.SERVER,
                    role = NodeRole.CORE,
                ),
                publicKeyBase64 = coreCreds.corePublicKeyBase64,
                sharedKeyBase64 = derivedShared,
                lastEndpoint = endpoint,
                pairedAtMs = snapshot.createdAt,
            )
            savePairedPeer(corePeer)
        }
        for (trusted in snapshot.core.trustedPeers) {
            if (trusted.deviceId == device.id || trusted.deviceId == coreCreds?.coreDeviceId) continue
            val platform = Platform.entries.firstOrNull { it.name.equals(trusted.platform, ignoreCase = true) }
                ?: Platform.ANDROID
            val ep = trusted.host.trim().takeIf { it.isNotEmpty() }?.let { h ->
                NodeEndpoint(
                    host = h,
                    port = trusted.port.takeIf { it > 0 } ?: NodeEndpoint.DEFAULT_PORT,
                    isTailscale = DiscoveryProvider.isTailscaleHost(h),
                )
            }
            savePairedPeer(
                PairedPeer(
                    device = DeviceInfo(
                        id = trusted.deviceId,
                        name = trusted.name,
                        platform = platform,
                        role = NodeRole.CLIENT,
                    ),
                    publicKeyBase64 = "",
                    sharedKeyBase64 = trusted.sharedSecretBase64,
                    lastEndpoint = ep,
                    pairedAtMs = snapshot.createdAt,
                )
            )
        }
        return corePeer
    }

    private fun parseEndpoint(rawUrl: String): NodeEndpoint? {
        val stripped = rawUrl.trim()
            .removePrefix("https://")
            .removePrefix("http://")
            .removePrefix("wss://")
            .removePrefix("ws://")
            .substringBefore("/")
        if (stripped.isBlank()) return null
        val host = stripped.substringBefore(":")
        val port = stripped.substringAfter(":", "").toIntOrNull() ?: NodeEndpoint.DEFAULT_PORT
        return NodeEndpoint(
            host = host,
            port = port,
            isTailscale = DiscoveryProvider.isTailscaleHost(host),
        )
    }

    /** Add a manual LAN IP or Tailscale (`100.x.x.x` / `*.ts.net`) endpoint for discovery and pairing. */
    fun addManualEndpoint(host: String, port: Int = NodeEndpoint.DEFAULT_PORT, name: String = host, role: NodeRole = NodeRole.CORE) {
        discovery.registerManualEndpoint(
            endpoint = NodeEndpoint(
                host = host.trim(),
                port = port,
                isTailscale = DiscoveryProvider.isTailscaleHost(host),
            ),
            hintName = name,
            role = role,
        )
    }

    /** Immediately emit an active LAN discovery burst so nearby devices respond right away. */
    fun triggerDiscoveryScan() {
        discovery.triggerAnnounce()
    }

    /** Open a one-time 6-digit PIN pairing window so another Aura device can pair with this node. */
    fun startPairingSession(ttlMs: Long = 5 * 60_000L): PairingSession {
        val session = pairingEngine.openPairingSession(ttlMs)
        _sessionState.value = SessionState.Pairing(pin = session.pin, peerName = null)
        return session
    }

    /** Dismiss an active incoming pairing prompt on this device (cancelling the PIN window). */
    fun dismissIncomingPairPrompt() {
        _incomingPairPrompt.value = null
        pairingEngine.cancelPairingSession()
        refreshSessionState()
    }

    /**
     * Push-triggered pairing: ask a remote Aura device to open a 6-digit PIN popup on its screen
     * so the user can type that code here to link the two devices immediately.
     */
    suspend fun requestPairingPrompt(endpoint: NodeEndpoint): Result<PairingPromptResponse> {
        val local = currentDeviceInfo()
        val ownPort = transport.actualPort.takeIf { it > 0 } ?: listenPort
        return transport.pairPrompt(
            endpoint = endpoint,
            request = PairingPromptRequest(
                requesterId = local.id,
                requesterName = local.name,
                platform = local.platform.name,
                requesterPort = ownPort,
            ),
        )
    }

    private fun handleIncomingPairingPrompt(req: PairingPromptRequest, remoteHost: String?): PairingPromptResponse {
        val session = pairingEngine.getOrOpenPairingSession()
        val cleanHost = remoteHost?.removePrefix("::ffff:")?.substringBefore('%')?.trim().orEmpty()
        if (cleanHost.isNotEmpty() && req.requesterId.isNotBlank()) {
            val port = req.requesterPort.takeIf { it > 0 } ?: NodeEndpoint.DEFAULT_PORT
            requesterEndpoints[req.requesterId] = NodeEndpoint(
                host = cleanHost,
                port = port,
                isTailscale = DiscoveryProvider.isTailscaleHost(cleanHost),
            )
        }
        val name = req.requesterName.trim().ifBlank { "Aura Device" }
        _sessionState.value = SessionState.Pairing(pin = session.pin, peerName = name)
        _incomingPairPrompt.value = IncomingPairPrompt(
            requesterId = req.requesterId,
            requesterName = name,
            pin = session.pin,
            expiresAtMs = session.expiresAtMs,
        )
        return PairingPromptResponse(
            ok = true,
            hostName = device.name,
            expiresAtMs = session.expiresAtMs,
        )
    }

    /** Pair with a remote node using its 6-digit one-time PIN, then immediately connect encrypted. */
    suspend fun pairWithPin(endpoint: NodeEndpoint, pin: String): Result<PairedPeer> {
        _sessionState.value = SessionState.Pairing(pin = pin, peerName = endpoint.host)
        val result = pairingEngine.performClientPairing(
            pin = pin,
            hostEndpoint = endpoint,
            sendInit = { req -> transport.pairInit(endpoint, req) },
            sendConfirm = { req -> transport.pairConfirm(endpoint, req) },
        )
        result.onSuccess { paired ->
            connectToPairedPeer(paired.device.id, endpoint)
        }.onFailure {
            refreshSessionState()
        }
        return result
    }

    /** Open an encrypted channel to an already-paired peer (no re-pairing required). */
    suspend fun connectToPairedPeer(
        peerId: String,
        endpointOverride: NodeEndpoint? = null,
    ): Result<ConnectedPeer> {
        val peer = pairedMap[peerId]
            ?: return Result.failure(IllegalStateException("Peer $peerId is not paired"))
        val endpoint = endpointOverride ?: peer.lastEndpoint
            ?: return Result.failure(IllegalStateException("No endpoint known for peer $peerId"))

        val channelResult = transport.connectToPeer(
            localDeviceId = device.id,
            peer = peer,
            endpoint = endpoint,
            scope = scope,
            onDisconnected = { lostId -> onChannelClosed(lostId) },
        )
        return channelResult.map { channel ->
            attachChannel(channel, initiateHello = true)
            connectedMap[peerId] ?: ConnectedPeer(
                device = peer.device,
                endpoint = endpoint,
                capabilities = peer.device.capabilities,
                connectedAtMs = currentTimeMillis(),
                lastSeenMs = currentTimeMillis(),
            )
        }
    }

    /** Unpair a peer permanently and close its active channel. */
    suspend fun unpairPeer(peerId: String) {
        pairedMap.remove(peerId)
        persistPeers()
        channelJobs.remove(peerId)?.cancel()
        channels.remove(peerId)?.close()
        connectedMap.remove(peerId)
        _connectedPeers.value = connectedMap.values.toList()
        refreshSessionState()
    }

    /** Send an encrypted [Envelope] directly, to `"core"`, or `"broadcast"`. */
    suspend fun send(envelope: Envelope): Boolean {
        return when (envelope.targetId) {
            Envelope.TARGET_BROADCAST -> {
                var sentAny = false
                for (ch in channels.values.toList()) {
                    if (ch.send(envelope)) sentAny = true
                }
                sentAny
            }

            Envelope.TARGET_CORE -> {
                val corePeer = connectedMap.values.firstOrNull { it.device.role == NodeRole.CORE }
                    ?: pairedMap.values.firstOrNull { it.device.role == NodeRole.CORE && channels.containsKey(it.device.id) }
                        ?.let { ConnectedPeer(it.device) }
                    ?: return false
                channels[corePeer.device.id]?.send(envelope) ?: false
            }

            else -> {
                val direct = channels[envelope.targetId]
                if (direct != null) {
                    direct.send(envelope)
                } else {
                    // Not directly connected: route via CORE hub if connected!
                    val coreId = connectedMap.values.firstOrNull { it.device.role == NodeRole.CORE }?.device?.id
                        ?: return false
                    channels[coreId]?.send(envelope) ?: false
                }
            }
        }
    }

    /** Send a request [Envelope] and suspend until the matching reply arrives or [timeoutMs] elapses. */
    suspend fun request(envelope: Envelope, timeoutMs: Long = 10_000L): Envelope? {
        val deferred = CompletableDeferred<Envelope>()
        pendingReplies[envelope.id] = deferred
        return try {
            if (!send(envelope)) return null
            withTimeoutOrNull(timeoutMs) { deferred.await() }
        } finally {
            pendingReplies.remove(envelope.id)
        }
    }

    /** Broadcast a module message to every connected peer and return how many received it. */
    suspend fun broadcast(module: String, action: String, payload: JsonElement): Int {
        val env = Envelope(
            senderId = device.id,
            targetId = Envelope.TARGET_BROADCAST,
            module = module,
            action = action,
            payload = payload,
        )
        var count = 0
        for (ch in channels.values.toList()) {
            if (ch.send(env)) count++
        }
        return count
    }

    private suspend fun attachChannel(channel: EncryptedChannel, initiateHello: Boolean) {
        channelJobs.remove(channel.peerId)?.cancel()
        channels[channel.peerId] = channel

        val paired = pairedMap[channel.peerId]
        val now = currentTimeMillis()
        if (paired != null) {
            connectedMap[channel.peerId] = ConnectedPeer(
                device = paired.device,
                endpoint = channel.endpoint ?: paired.lastEndpoint,
                capabilities = paired.device.capabilities,
                connectedAtMs = now,
                lastSeenMs = now,
            )
            _connectedPeers.value = connectedMap.values.toList()
            refreshSessionState()
        }

        channelJobs[channel.peerId] = scope.launch {
            channel.incoming.collect { envelope ->
                handleIncomingEnvelope(channel, envelope)
            }
        }

        if (initiateHello) {
            sendHello(channel)
        }
    }

    private suspend fun sendHello(channel: EncryptedChannel) {
        val info = currentDeviceInfo()
        channel.send(
            Envelope.create(
                senderId = info.id,
                targetId = channel.peerId,
                module = Envelope.MODULE_SYSTEM,
                action = ACTION_HELLO,
                payload = SystemHelloPayload(
                    device = info,
                    capabilities = info.capabilities,
                ),
            )
        )
    }

    private suspend fun handleIncomingEnvelope(channel: EncryptedChannel, envelope: Envelope) {
        // Update peer lastSeen timestamp
        connectedMap[channel.peerId]?.let { existing ->
            connectedMap[channel.peerId] = existing.copy(lastSeenMs = currentTimeMillis())
        }

        // 1. Check system messages (hello / ping / pong)
        if (envelope.module == Envelope.MODULE_SYSTEM) {
            when (envelope.action) {
                ACTION_HELLO -> {
                    val hello = runCatching { envelope.decodePayload<SystemHelloPayload>() }.getOrNull() ?: return
                    val now = currentTimeMillis()
                    val peer = ConnectedPeer(
                        device = hello.device.copy(capabilities = hello.capabilities),
                        endpoint = channel.endpoint ?: pairedMap[hello.device.id]?.lastEndpoint,
                        capabilities = hello.capabilities,
                        connectedAtMs = connectedMap[hello.device.id]?.connectedAtMs ?: now,
                        lastSeenMs = now,
                    )
                    connectedMap[hello.device.id] = peer
                    _connectedPeers.value = connectedMap.values.toList()
                    refreshSessionState()
                    // Notify all registered modules asynchronously so request/reply inside onPeerConnected never blocks the reader
                    for (mod in modules.values) {
                        scope.launch { mod.onPeerConnected(peer) }
                    }
                }

                ACTION_PING -> {
                    channel.send(
                        envelope.reply(
                            fromDeviceId = device.id,
                            action = ACTION_PONG,
                        )
                    )
                }
            }
            return
        }

        // 2. If CORE hub received an envelope addressed to ANOTHER peer, relay it encrypted!
        if (device.role == NodeRole.CORE) {
            val target = envelope.targetId
            if (target != device.id && target != Envelope.TARGET_CORE && target != Envelope.TARGET_BROADCAST) {
                channels[target]?.send(envelope)
                return
            }
            if (target == Envelope.TARGET_BROADCAST) {
                for ((peerId, ch) in channels.toMap()) {
                    if (peerId != channel.peerId) {
                        ch.send(envelope)
                    }
                }
            }
        }

        // 3. Complete correlated pending request if this is a reply
        envelope.replyTo?.let { corrId ->
            pendingReplies[corrId]?.complete(envelope)
        }

        // 4. Route to registered AuraModule asynchronously so module handlers can issue nested requests safely
        val mod = modules[envelope.module] ?: return
        scope.launch {
            val reply = mod.handle(envelope)
            if (reply != null) {
                send(reply)
            }
        }
    }

    private fun onChannelClosed(peerId: String) {
        connectedMap.remove(peerId)
        _connectedPeers.value = connectedMap.values.toList()
        refreshSessionState()
    }

    private fun refreshSessionState() {
        val list = connectedMap.values.toList()
        _sessionState.value = if (list.isNotEmpty()) {
            SessionState.Connected(
                corePeer = list.firstOrNull { it.device.role == NodeRole.CORE },
                connectedPeerCount = list.size,
            )
        } else {
            SessionState.Discovering
        }
    }

    private suspend fun getOrCreateIdentityKeyPair(): EcKeyPairMaterial {
        cachedKeyPair?.let { return it }
        val pub = storage.get(KEY_NODE_PUB)
        val priv = storage.get(KEY_NODE_PRIV)
        if (!pub.isNullOrBlank() && !priv.isNullOrBlank()) {
            return EcKeyPairMaterial(pub, priv).also { cachedKeyPair = it }
        }
        return AuraCrypto.generateP256KeyPair().also { kp ->
            storage.put(KEY_NODE_PUB, kp.publicKeyDerBase64)
            storage.put(KEY_NODE_PRIV, kp.privateKeyPkcs8Base64)
            cachedKeyPair = kp
        }
    }

    private fun savePairedPeer(peer: PairedPeer) {
        val rememberedEp = requesterEndpoints.remove(peer.device.id)
        val mergedEp = when {
            rememberedEp != null && peer.lastEndpoint != null -> peer.lastEndpoint.copy(port = rememberedEp.port)
            rememberedEp != null -> rememberedEp
            else -> peer.lastEndpoint
        }
        val enriched = if (mergedEp != peer.lastEndpoint) peer.copy(lastEndpoint = mergedEp) else peer
        pairedMap[enriched.device.id] = enriched
        _incomingPairPrompt.value = null
        persistPeers()
    }

    private fun loadPersistedPeers() {
        val raw = storage.get(KEY_PAIRED_PEERS) ?: return
        val list = runCatching { AuraJson.decodeFromString<List<PairedPeer>>(raw) }.getOrDefault(emptyList())
        pairedMap.clear()
        list.forEach { pairedMap[it.device.id] = it }
        _pairedPeers.value = pairedMap.values.toList()
    }

    private fun persistPeers() {
        val list = pairedMap.values.toList()
        _pairedPeers.value = list
        storage.put(KEY_PAIRED_PEERS, AuraJson.encodeToString(list))
    }

    companion object {
        private const val KEY_NODE_PUB = "node.ecdh.public"
        private const val KEY_NODE_PRIV = "node.ecdh.private"
        private const val KEY_PAIRED_PEERS = "node.paired.peers"
        private const val ACTION_HELLO = "hello"
        private const val ACTION_PING = "ping"
        private const val ACTION_PONG = "pong"
    }
}
