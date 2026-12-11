package no.aura.connect.transport

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import no.aura.connect.model.DeviceInfo
import no.aura.connect.model.NodeEndpoint
import no.aura.connect.model.NodeRole
import no.aura.connect.model.Platform

/** Node discovered via mDNS (`_auraconnect._tcp`) or registered via Tailscale/manual IP. */
@Serializable
data class DiscoveredNode(
    val deviceId: String,
    val name: String,
    val platform: Platform,
    val role: NodeRole,
    val endpoint: NodeEndpoint,
    val capabilities: Set<String> = emptySet(),
)

/**
 * Single discovery abstraction for AuraConnect:
 *  - Local LAN discovery via `_auraconnect._tcp` (mDNS / multicast DNS-SD)
 *  - Direct IP and Tailscale (`100.64.0.0/10`, `*.ts.net`) manual/saved endpoints
 */
interface DiscoveryProvider {
    val discovered: StateFlow<List<DiscoveredNode>>

    suspend fun startAdvertising(device: DeviceInfo, port: Int)
    suspend fun startBrowsing()
    fun triggerAnnounce() {}
    fun registerManualEndpoint(endpoint: NodeEndpoint, hintName: String = endpoint.host, role: NodeRole = NodeRole.CORE)
    suspend fun stop()

    companion object {
        const val MDNS_SERVICE_TYPE: String = "_auraconnect._tcp"
        const val MDNS_MULTICAST_GROUP: String = "224.0.0.251"
        const val MDNS_PORT: Int = 5353
        const val LAN_ANNOUNCE_PORT: Int = 47291

        /** Returns true if [host] belongs to Tailscale CGNAT (`100.64.0.0/10`) or MagicDNS (`*.ts.net`). */
        fun isTailscaleHost(host: String): Boolean {
            val clean = host.trim().lowercase()
            if (clean.endsWith(".ts.net")) return true
            val parts = clean.split('.')
            if (parts.size == 4) {
                val a = parts[0].toIntOrNull() ?: return false
                val b = parts[1].toIntOrNull() ?: return false
                return a == 100 && b in 64..127
            }
            return false
        }
    }
}

/** Shared in-memory discovery bus for tests or local process meshes. */
class InMemoryDiscoveryBus {
    private val advertised = LinkedHashMap<String, DiscoveredNode>()
    private val listeners = mutableListOf<InMemoryDiscoveryProvider>()

    internal fun attach(provider: InMemoryDiscoveryProvider) {
        listeners += provider
        provider.updateSnapshot(advertised.values.toList())
    }

    internal fun detach(provider: InMemoryDiscoveryProvider) {
        listeners -= provider
    }

    internal fun advertise(node: DiscoveredNode) {
        advertised[node.deviceId] = node
        val snap = advertised.values.toList()
        listeners.forEach { it.updateSnapshot(snap) }
    }

    internal fun unadvertise(deviceId: String) {
        advertised.remove(deviceId)
        val snap = advertised.values.toList()
        listeners.forEach { it.updateSnapshot(snap) }
    }
}

class InMemoryDiscoveryProvider(
    private val bus: InMemoryDiscoveryBus = InMemoryDiscoveryBus(),
) : DiscoveryProvider {
    private val _discovered = MutableStateFlow<List<DiscoveredNode>>(emptyList())
    override val discovered: StateFlow<List<DiscoveredNode>> = _discovered.asStateFlow()

    private val manualNodes = LinkedHashMap<String, DiscoveredNode>()
    private var busSnapshot: List<DiscoveredNode> = emptyList()
    private var localDeviceId: String? = null

    override suspend fun startAdvertising(device: DeviceInfo, port: Int) {
        localDeviceId = device.id
        bus.advertise(
            DiscoveredNode(
                deviceId = device.id,
                name = device.name,
                platform = device.platform,
                role = device.role,
                endpoint = NodeEndpoint(host = "mem://${device.id}", port = port),
                capabilities = device.capabilities,
            )
        )
    }

    override suspend fun startBrowsing() {
        bus.attach(this)
    }

    override fun registerManualEndpoint(endpoint: NodeEndpoint, hintName: String, role: NodeRole) {
        val key = "${endpoint.host}:${endpoint.port}"
        manualNodes[key] = DiscoveredNode(
            deviceId = key,
            name = hintName,
            platform = Platform.SERVER,
            role = role,
            endpoint = endpoint.copy(isTailscale = DiscoveryProvider.isTailscaleHost(endpoint.host)),
        )
        publish()
    }

    override suspend fun stop() {
        localDeviceId?.let { bus.unadvertise(it) }
        bus.detach(this)
    }

    internal fun updateSnapshot(nodes: List<DiscoveredNode>) {
        busSnapshot = nodes
        publish()
    }

    private fun publish() {
        val merged = LinkedHashMap<String, DiscoveredNode>()
        busSnapshot.forEach { if (it.deviceId != localDeviceId) merged[it.deviceId] = it }
        manualNodes.values.forEach { if (!merged.containsKey(it.deviceId)) merged[it.deviceId] = it }
        _discovered.value = merged.values.toList()
    }
}

/** Platform-native discovery provider (`_auraconnect._tcp` mDNS + manual/Tailscale endpoints). */
expect fun createPlatformDiscoveryProvider(): DiscoveryProvider
