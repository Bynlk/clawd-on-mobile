package dev.clawd.companion

import org.junit.Assert.*
import org.junit.Test

class SummaryReadTest {
    private val device = LanDevice("a", "Studio", "192.168.1.1")
    private val accepted = device.copy(status = LanStatus.Online, allowed = true, summaryReadAtMillis = 9876)
    private val lost = device.copy(status = LanStatus.Offline, transportLost = true, summaryReadAtMillis = 999)

    @Test fun emptyAuthorizedSummaryUsesLocalAcceptanceTimeNotPayload() {
        assertEquals(123L, device.acceptSummary(accepted) { 123L }.summaryReadAtMillis)
        val row = LanSession("id", "Codex", "project", "title", 888L, chat = "write")
        assertEquals(321L, accepted.acceptSummary(accepted.copy(sessions = listOf(row))) { 321L }.summaryReadAtMillis)
    }

    @Test fun transportLossCanOnlyRetainThePreviousReceipt() {
        assertNull(device.acceptSummary(lost) { error("unexpected stamp") }.summaryReadAtMillis)
        val prior = accepted.acceptSummary(lost) { error("unexpected stamp") }
        assertEquals(9876L, prior.acceptSummary(lost) { error("unexpected stamp") }.summaryReadAtMillis)
        assertEquals(10L, prior.acceptSummary(accepted) { 10L }.summaryReadAtMillis)
    }

    @Test fun lossOfTrustOrConsentCannotBeReversedByAnotherTimeout() {
        for (next in listOf(accepted.copy(allowed = false), device, lost.copy(transportLost = false),
            lost.copy(status = LanStatus.Untrusted), lost.copy(status = LanStatus.Revoked))) {
            val cleared = accepted.acceptSummary(next) { error("unexpected stamp") }
            assertNull(cleared.summaryReadAtMillis)
            assertNull(cleared.acceptSummary(lost) { error("unexpected stamp") }.summaryReadAtMillis)
        }
    }

    @Test fun failedAddressChangeClearsOnlyTheAffectedTimeBeforeTheNextOutage() {
        val peer = LanCredentials(device.host, 3333, device.id, device.name, "b".repeat(64))
        val other = accepted.copy(id = "b", summaryReadAtMillis = 555L)
        val both = listOf(accepted, other)
        assertSame(both, both.afterReconnectFailure(peer, java.io.IOException()))
        for (error in listOf(LanFailure("untrusted"), LanFailure("invalid"), LanFailure("revoked"),
            javax.net.ssl.SSLException("test"), IllegalArgumentException())) {
            val (a, b) = both.afterReconnectFailure(peer, error)
            assertSame(other, b)
            assertNull(a.summaryReadAtMillis)
            assertNull(a.acceptSummary(lost) { error("unexpected stamp") }.summaryReadAtMillis)
            if (error is LanFailure && error.reason == "revoked") assertEquals(LanStatus.Revoked, a.status)
        }
    }

    @Test fun otherTargetsCannotRefreshOrInheritTheTime() {
        for (other in listOf(accepted.copy(id = "b"), lost.copy(host = "192.168.1.2"))) {
            assertThrows(IllegalArgumentException::class.java) {
                accepted.acceptSummary(other) { error("unexpected stamp") }
            }
        }
    }
}
