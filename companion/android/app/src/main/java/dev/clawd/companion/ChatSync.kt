package dev.clawd.companion

import java.io.IOException
import java.nio.charset.CharacterCodingException
import javax.net.ssl.SSLException

/** Metadata only. Each dialog owns one state for its current grant. */
internal class ChatSync(val lastSuccess: Long? = null, val offline: Boolean = false) {
    fun success(now: Long) = ChatSync(lastSuccess = now)

    fun failed(error: Throwable) = if (transportLost(error)) ChatSync(lastSuccess, offline = true) else ChatSync()
}

// Offline is also the device list fallback for invalid responses. Only network failures
// can keep the last success timestamp when the selected session disappears.
private fun transportLost(error: Throwable) = when (error) {
    is LanFailure -> error.reason == "offline"
    is SSLException, is CharacterCodingException, is RelayIdentityFailure -> false
    else -> error is IOException
}

internal fun LanCredentials.failedSync(error: Throwable): LanDevice {
    val status = when ((error as? LanFailure)?.reason) {
        "revoked" -> LanStatus.Revoked
        "untrusted" -> LanStatus.Untrusted
        else -> LanStatus.Offline
    }
    return device(status).copy(transportLost = transportLost(error))
}
