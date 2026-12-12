package no.aura.connect.transport

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import no.aura.connect.model.AuraJson
import no.aura.connect.model.DeviceInfo
import no.aura.connect.model.NodeEndpoint
import no.aura.connect.model.NodeRole
import no.aura.connect.model.Platform
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface

@Serializable
private data class LanBeaconPacket(
    val service: String = DiscoveryProvider.MDNS_SERVICE_TYPE,
    val deviceId: String,
    val name: String,
    val platform: Platform,
    val role: NodeRole,
    val port: Int,
    val capabilities: Set<String> = emptySet(),
)

/**
 * Pure JVM/Android LAN discovery for `_auraconnect._tcp` using multicast beacons + manual/Tailscale endpoints
 * (zero Apple Bonjour or Google Play Services dependencies).
 */
class JvmDiscoveryProvider : DiscoveryProvider {
    private val _discovered = MutableStateFlow<List<DiscoveredNode>>(emptyList())
    override val discovered: StateFlow<List<DiscoveredNode>> = _discovered.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val found = LinkedHashMap<String, DiscoveredNode>()
    private var localDeviceId: String? = null
    private var advertiseJob: Job? = null
    private var browseJob: Job? = null
    @Volatile private var lastPayload: ByteArray? = null

    private fun collectBroadcastTargets(): List<InetAddress> = buildList {
        runCatching { InetAddress.getByName(DiscoveryProvider.MDNS_MULTICAST_GROUP) }.getOrNull()?.let(::add)
        runCatching {
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().forEach { ni ->
                if (ni.isUp && !ni.isLoopback) {
                    ni.interfaceAddresses.forEach { ia ->
                        val bcast = ia.broadcast
                        if (bcast is Inet4Address) add(bcast)
                    }
                }
            }
        }
        runCatching { InetAddress.getByName("255.255.255.255") }.getOrNull()?.let(::add)
    }.distinctBy { it.hostAddress }

    private fun sendAnnounceBurst(payload: ByteArray) {
        val targets = collectBroadcastTargets()
        runCatching {
            DatagramSocket().use { sock ->
                sock.broadcast = true
                for (target in targets) {
                    runCatching {
                        sock.send(DatagramPacket(payload, payload.size, target, DiscoveryProvider.LAN_ANNOUNCE_PORT))
                    }
                }
            }
        }
    }

    override fun triggerAnnounce() {
        val payload = lastPayload ?: return
        scope.launch {
            sendAnnounceBurst(payload)
        }
    }

    override suspend fun startAdvertising(device: DeviceInfo, port: Int) {
        localDeviceId = device.id
        advertiseJob?.cancel()
        advertiseJob = scope.launch {
            val payload = AuraJson.encodeToString(
                LanBeaconPacket(
                    deviceId = device.id,
                    name = device.name,
                    platform = device.platform,
                    role = device.role,
                    port = port,
                    capabilities = device.capabilities,
                )
            ).encodeToByteArray()
            lastPayload = payload

            while (isActive) {
                sendAnnounceBurst(payload)
                delay(3_000L)
            }
        }
    }

    override suspend fun startBrowsing() {
        browseJob?.cancel()
        browseJob = scope.launch {
            runCatching {
                val socket = MulticastSocket(null).apply {
                    reuseAddress = true
                    bind(InetSocketAddress(DiscoveryProvider.LAN_ANNOUNCE_PORT))
                    soTimeout = 1_500
                }
                runCatching {
                    val group = InetAddress.getByName(DiscoveryProvider.MDNS_MULTICAST_GROUP)
                    val ifaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
                        .filter { it.isUp && !it.isLoopback && it.supportsMulticast() }
                    if (ifaces.isEmpty()) {
                        @Suppress("DEPRECATION")
                        socket.joinGroup(group)
                    } else {
                        for (nif in ifaces) {
                            runCatching {
                                socket.joinGroup(InetSocketAddress(group, DiscoveryProvider.LAN_ANNOUNCE_PORT), nif)
                            }
                        }
                    }
                }
                socket.use { sock ->
                    val buf = ByteArray(4096)
                    while (isActive) {
                        val packet = DatagramPacket(buf, buf.size)
                        val received = runCatching {
                            sock.receive(packet)
                            true
                        }.getOrDefault(false)
                        if (!received) continue
                        val text = packet.data.copyOf(packet.length).decodeToString()
                        val beacon = runCatching { AuraJson.decodeFromString<LanBeaconPacket>(text) }.getOrNull()
                            ?: continue
                        if (beacon.service != DiscoveryProvider.MDNS_SERVICE_TYPE) continue
                        if (beacon.deviceId == localDeviceId) continue
                        val host = (packet.address as? Inet4Address)?.hostAddress
                            ?: packet.address.hostAddress
                            ?: continue
                        val node = DiscoveredNode(
                            deviceId = beacon.deviceId,
                            name = beacon.name,
                            platform = beacon.platform,
                            role = beacon.role,
                            endpoint = NodeEndpoint(
                                host = host,
                                port = beacon.port,
                                isTailscale = DiscoveryProvider.isTailscaleHost(host),
                            ),
                            capabilities = beacon.capabilities,
                        )
                        synchronized(found) {
                            val isNew = !found.containsKey(node.deviceId)
                            found[node.deviceId] = node
                            _discovered.value = found.values.toList()
                            if (isNew) {
                                lastPayload?.let { ownPayload ->
                                    scope.launch {
                                        runCatching {
                                            DatagramSocket().use { replySock ->
                                                replySock.send(
                                                    DatagramPacket(
                                                        ownPayload,
                                                        ownPayload.size,
                                                        packet.address,
                                                        DiscoveryProvider.LAN_ANNOUNCE_PORT,
                                                    )
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    override fun registerManualEndpoint(endpoint: NodeEndpoint, hintName: String, role: NodeRole) {
        val normalized = endpoint.copy(isTailscale = DiscoveryProvider.isTailscaleHost(endpoint.host))
        val key = "${normalized.host}:${normalized.port}"
        synchronized(found) {
            found[key] = DiscoveredNode(
                deviceId = key,
                name = hintName,
                platform = Platform.SERVER,
                role = role,
                endpoint = normalized,
            )
            _discovered.value = found.values.toList()
        }
    }

    override suspend fun stop() {
        advertiseJob?.cancel()
        browseJob?.cancel()
        advertiseJob = null
        browseJob = null
    }
}

actual fun createPlatformDiscoveryProvider(): DiscoveryProvider = JvmDiscoveryProvider()
