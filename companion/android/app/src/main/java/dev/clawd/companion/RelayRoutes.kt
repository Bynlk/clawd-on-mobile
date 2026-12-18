package dev.clawd.companion

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal class RelayPath(private val pairing: LanCredentials, private val endpoint: RelayEndpoint) {
    fun matches(peer: LanCredentials): Boolean = pairing.pin == peer.pin && pairing.key == peer.key

    fun endpointFor(peer: LanCredentials): RelayEndpoint {
        if (!matches(peer)) throw RelayIdentityFailure()
        return endpoint
    }
}

/** Main-thread state. Services use a snapshot bound to their current pairing revision. */
internal class RelayRoutes {
    private val routes = MutableStateFlow(emptyMap<String, RelayPath>())
    val changes = routes.asStateFlow()
    val current get() = routes.value

    fun enable(peer: LanCredentials, endpoint: RelayEndpoint) {
        routes.value = current + (peer.pin to RelayPath(peer, endpoint))
    }

    fun disable(id: String) {
        routes.value = current - id
    }

    fun retain(peers: List<LanCredentials>) {
        routes.value = current.filter { (id, path) -> peers.any { it.pin == id && path.matches(it) } }
    }
}
