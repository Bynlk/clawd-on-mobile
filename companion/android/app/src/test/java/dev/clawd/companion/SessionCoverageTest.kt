package dev.clawd.companion

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SessionCoverageTest {
    private val online = LanDevice("a", "Studio", "same", LanStatus.Online, allowed = true)
    private val joining = LanDevice("b", "Studio", "same")
    private val lost = joining.copy(id = "c", status = LanStatus.Offline, transportLost = true)

    @Test fun delayedSummaryRequiresAnAuthorizedUniqueOnlineSource() {
        val old = online.copy(summaryReadAtMillis = 3000)
        assertNull(sessionCoverage(listOf(old), 62_999))
        assertEquals(SessionCoverage(0, 0, 1), sessionCoverage(listOf(old), 63_000))
        assertEquals(SessionCoverage(1, 1, 1), sessionCoverage(listOf(old, joining, lost), 63_000))
        assertNull(sessionCoverage(listOf(old), 2999))
        assertNull(sessionCoverage(listOf(old, old), 63_000))
        assertNull(sessionCoverage(listOf(old.copy(allowed = false)), 63_000))
        assertNull(sessionCoverage(listOf(old.copy(summaryReadAtMillis = 62_999)), 63_000))
    }

    @Test fun rescanConsumesDenialBeforeAddressWriteAndPreservesItAcrossEitherOutcome() = runBlocking {
        val old = LanCredentials("old", 1, "b", "Studio", "test")
        val next = LanCredentials("new", 1, "b", "Studio", "test")
        for (success in listOf(false, true)) {
            var b = old.device(LanStatus.Online).copy(allowed = true, summaryReadAtMillis = 123L)
            val write = CompletableDeferred<Boolean>()
            val pending = async(start = CoroutineStart.UNDISPATCHED) {
                LanReconnect(next, false).persistAddress(old, { b = it }) { write.await() }
            }
            try {
                assertEquals(old.device().copy(summaryDenied = true), b)
                assertNull(sessionCoverage(listOf(online, b)))
            } finally {
                write.complete(success)
            }
            assertEquals(success, pending.await())
            assertEquals(if (success) "new" else "old", b.host)
            val peer = if (success) next else old
            val loss = peer.failedSync(LanFailure("offline"))
            repeat(2) {
                b = b.acceptSummary(loss) { error("No read") }
                assertNull(sessionCoverage(listOf(online, b)))
            }
            b = b.acceptSummary(peer.device(LanStatus.Online).copy(allowed = true)) { 100L }
            assertEquals(SessionCoverage(0, 1), sessionCoverage(listOf(online, b.acceptSummary(loss) { 0L })))
            assertNull(sessionCoverage(listOf(online, b)))
        }
        var b = old.device()
        LanReconnect(next, true).persistAddress(old, { b = it }) { true }
        assertEquals(SessionCoverage(1, 0), sessionCoverage(listOf(online, b)))
    }

    @Test fun countsIndependentSourcesEvenWhenAuthorizedSummaryIsEmpty() {
        assertEquals(SessionCoverage(1, 2), sessionCoverage(listOf(lost, online, joining, lost.copy(id = "d"))))
        assertEquals(SessionCoverage(1, 0), sessionCoverage(listOf(online, joining)))
        assertEquals(SessionCoverage(0, 1), sessionCoverage(listOf(lost, online)))
    }

    @Test fun requiresCurrentlyReadableSource() {
        assertNull(sessionCoverage(emptyList()))
        assertNull(sessionCoverage(listOf(lost)))
        assertNull(sessionCoverage(listOf(joining, lost)))
        assertNull(sessionCoverage(listOf(online.copy(allowed = false), lost)))
        assertNull(sessionCoverage(listOf(online.copy(status = LanStatus.Revoked), joining)))
    }

    @Test fun recoveryRemovalAndNonTransportFailuresDoNotLeaveAWarning() {
        for (next in listOf(online.copy(id = lost.id), lost.copy(transportLost = false),
            lost.copy(status = LanStatus.Revoked), lost.copy(status = LanStatus.Untrusted),
            online.copy(id = lost.id, allowed = false))) {
            assertNull(sessionCoverage(listOf(online, next)))
        }
        assertNull(sessionCoverage(listOf(online)))
    }

    @Test fun excludesEveryOccurrenceOfAmbiguousAndBlankIdentities() {
        assertNull(sessionCoverage(listOf(online, joining.copy(id = " "), lost, lost)))
        assertNull(sessionCoverage(listOf(online, online.copy(allowed = false), joining)))
        assertNull(sessionCoverage(listOf(online.copy(id = ""), lost)))
        assertEquals(SessionCoverage(1, 0), sessionCoverage(listOf(online, joining, lost, lost)))
    }
}
