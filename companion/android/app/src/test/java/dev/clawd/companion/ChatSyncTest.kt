package dev.clawd.companion

import java.io.IOException
import java.net.SocketTimeoutException
import java.nio.charset.MalformedInputException
import javax.net.ssl.SSLHandshakeException
import org.junit.Assert.*
import org.junit.Test

class ChatSyncTest {
    private fun page(ids: IntRange, before: String? = "older") = LanHistory(
        ids.map { LanMessage(it.toString(), "assistant", "answer $it", it.toLong(), false) }, before
    )

    private fun full(before: String? = "another"): ChatReading {
        var result = ChatReading().receive(page(451..500), older = false, follow = true)
        for (end in 450 downTo 50 step 50) {
            result = result.receive(page(end - 49..end, if (end == 50) before else "older"), true, false)
        }
        return result
    }

    @Test fun disconnectNeverInventsOrRefreshesSuccessTime() {
        val initial = ChatSync().failed(SocketTimeoutException())
        assertTrue(initial.offline)
        assertNull(initial.lastSuccess)
        val connected = initial.success(1234L)
        assertFalse(connected.offline)
        val interrupted = connected.failed(IOException()).failed(LanFailure("offline"))
        assertTrue(interrupted.offline)
        assertEquals(1234L, interrupted.lastSuccess)
        assertEquals(2345L, interrupted.success(2345L).lastSuccess)
    }

    @Test fun identityProtocolAndUnknownFailuresDropPreviousTime() {
        val interrupted = ChatSync().success(1234L).failed(IOException())
        for (failure in listOf(LanFailure("denied"), LanFailure("revoked"), LanFailure("untrusted"),
            LanFailure("expired"), LanFailure("invalid"), LanFailure("unavailable"), SSLHandshakeException("bad"),
            MalformedInputException(1), IllegalStateException())) {
            val cleared = interrupted.failed(failure)
            assertFalse(cleared.offline)
            assertNull(cleared.lastSuccess)
        }
    }

    @Test fun onlyNetworkLossAllowsADeviceOfflinePlaceholder() {
        val peer = LanCredentials("localhost", 1234, "fake-id", "Fake", "unused")
        for (error in listOf(SocketTimeoutException(), LanFailure("offline"))) {
            val device = peer.failedSync(error)
            assertEquals(LanStatus.Offline, device.status)
            assertTrue(device.transportLost)
            assertTrue(device.sessions.isEmpty())
            assertFalse(device.allowed)
        }
        for (reason in listOf("revoked", "untrusted", "denied", "invalid", "expired", "unavailable")) {
            assertFalse(peer.failedSync(LanFailure(reason)).transportLost)
        }
        assertEquals(LanStatus.Revoked, peer.failedSync(LanFailure("revoked")).status)
        assertEquals(LanStatus.Untrusted, peer.failedSync(LanFailure("untrusted")).status)
    }

    @Test fun exactLimitOnlyIndicatesClippingWhenMoreExists() {
        assertFalse(full(null).limited)
        val result = full()
        assertTrue(result.limited)
        assertNull(result.history!!.before)
        assertEquals(500, result.history.messages.size)
        assertSame(result, result.receive(page(-49..0), true, false))
    }

    @Test fun olderPageExceedingBudgetCannotEvictNewerRows() {
        val initial = page(36..510)
        val result = ChatReading(initial).receive(page(1..40, null), true, false)
        assertTrue(result.limited)
        assertNull(result.history!!.before)
        assertEquals((11..510).toList(), result.history.messages.map { it.id.toInt() })
    }

    @Test fun deferredUpdateRetainsLimitAndOnlyMostRecentPage() {
        val capped = full()
        val pending = capped.receive(page(452..501), false, false).receive(page(461..510), false, false)
        assertSame(capped.history, pending.history)
        assertTrue(pending.limited)
        assertEquals(50, pending.pending!!.messages.size)
        val latest = pending.latest()
        assertTrue(latest.limited)
        assertNull(latest.pending)
        assertEquals((11..510).toList(), latest.history!!.messages.map { it.id.toInt() })
        assertTrue(latest.receive(page(461..510), false, true).limited)
    }

    @Test fun freshCursorAfterGapOrCompleteReplacementResetsLimit() {
        val capped = full()
        val fresh = capped.receive(page(800..849, "fresh"), false, false).latest()
        assertFalse(fresh.limited)
        assertEquals("fresh", fresh.history!!.before)
        assertEquals(100, fresh.receive(page(750..799), true, false).history!!.messages.size)
        val reset = capped.receive(page(496..500, null), false, true)
        assertFalse(reset.limited)
        assertEquals(5, reset.history!!.messages.size)
    }
}
