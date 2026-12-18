package dev.clawd.companion

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class DecisionRoute(val path: RelayPath, val epoch: String) {
    init { require(questionId.matches(epoch)) }
}

internal class RelayPath(
    private val pairing: LanCredentials, private val endpoint: RelayEndpoint, val temporary: Boolean = true,
) {
    fun matches(peer: LanCredentials): Boolean = pairing.samePairing(peer)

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
        val existing = current
        routes.value = peers.mapNotNull { peer ->
            val persisted = peer.rememberedRelay
            val path = if (persisted != null) RelayPath(peer, persisted, temporary = false)
                else existing[peer.pin]?.takeIf { it.temporary && it.matches(peer) }
            path?.let { peer.pin to it }
        }.toMap()
    }
}

internal fun backgroundRelay(peer: LanCredentials, routes: Map<String, RelayPath>): RelayPath? =
    peer.rememberedRelay?.let { RelayPath(peer, it, temporary = false) } ?:
        routes[peer.pin]?.takeIf { it.temporary }

internal fun List<LanCredentials>.rememberRelay(expected: LanCredentials, endpoint: RelayEndpoint?): List<LanCredentials> {
    val target = singleOrNull { it.samePairing(expected) } ?: throw LanFailure("untrusted")
    endpoint?.validate()
    return map { if (it === target) it.withRelay(endpoint) else it }
}
