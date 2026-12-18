package dev.clawd.companion

internal fun canRetryPairingCode(error: String): Boolean =
    error == "expired" || error == "invalid"
