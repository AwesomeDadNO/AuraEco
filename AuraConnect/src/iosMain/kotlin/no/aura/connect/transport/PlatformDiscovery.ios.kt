package no.aura.connect.transport

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import no.aura.connect.model.DeviceInfo
import no.aura.connect.model.NodeEndpoint
import no.aura.connect.model.NodeRole
import no.aura.connect.model.Platform

/** iOS discovery provider supporting manual LAN/Tailscale endpoints (extensible with NSNetServiceBrowser). */
class IosDiscoveryProvider : DiscoveryProvider {
    private val _discovered = MutableStateFlow<List<DiscoveredNode>>(emptyList())
    override val discovered: StateFlow<List<DiscoveredNode>> = _discovered.asStateFlow()

    private val nodes = LinkedHashMap<String, DiscoveredNode>()

    override suspend fun startAdvertising(device: DeviceInfo, port: Int) {
        // Advertising on iOS is optional for CLIENT nodes.
    }

    override suspend fun startBrowsing() {
        // Ready for manual & Tailscale registrations.
    }

    override fun registerManualEndpoint(endpoint: NodeEndpoint, hintName: String, role: NodeRole) {
        val normalized = endpoint.copy(isTailscale = DiscoveryProvider.isTailscaleHost(endpoint.host))
        val key = "${normalized.host}:${normalized.port}"
        nodes[key] = DiscoveredNode(
            deviceId = key,
            name = hintName,
            platform = Platform.SERVER,
            role = role,
            endpoint = normalized,
        )
        _discovered.value = nodes.values.toList()
    }

    override suspend fun stop() {
        nodes.clear()
        _discovered.value = emptyList()
    }
}

actual fun createPlatformDiscoveryProvider(): DiscoveryProvider = IosDiscoveryProvider()
