package dev.clawd.companion

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingRetryTest {
    @Test fun onlyCodeFailuresOfferAnotherWayToEnterAnInvitation() {
        for (error in listOf("expired", "invalid")) assertTrue(error, canRetryPairingCode(error))
        for (error in listOf("untrusted", "revoked", "denied", "offline", "forgetOffline",
            "busy", "storage", "version", "unavailable", "", "Expired", "invalid ")) {
            assertFalse(error, canRetryPairingCode(error))
        }
    }
}
