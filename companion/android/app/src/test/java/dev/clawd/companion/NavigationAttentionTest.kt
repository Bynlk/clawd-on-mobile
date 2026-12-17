package dev.clawd.companion

import org.junit.Assert.assertEquals
import org.junit.Test

class NavigationAttentionTest {
    private val report = LanSession("bc", "Codex", "same", "same", 1, activity = "attention")
    private val device = LanDevice("a", "Studio", "same", LanStatus.Online, true, listOf(report))
    private fun count(vararg peers: LanDevice) = navigationAttentionCount(peers.toList())

    @Test fun countsOnlyExplicitVisibleAttentionAndInterruption() {
        val states = listOf("running", null, "idle", "done", "unknown", "approval", "attention", "interrupted")
        val sessions = states.mapIndexed { i, state -> report.copy(id = i.toString(), activity = state) }
        assertEquals(2, count(device.copy(sessions = sessions)))
        assertEquals(0, count())
        assertEquals(0, count(device.copy(allowed = false)))
        for (status in LanStatus.values().filterNot { it == LanStatus.Online }) {
            assertEquals(0, count(device.copy(status = status)))
        }
    }

    @Test fun countsCurrentRowsNotEventsAndNeverJoinsNamesOrConcatenatedIds() {
        val b = device.copy(id = "ab", sessions = listOf(report.copy(id = "c")))
        val c = device.copy(id = "c")
        assertEquals(3, count(device, b, c))
        assertEquals(3, count(c, b, device.copy(sessions = listOf(report.copy(updatedAtMillis = 99)))))
        assertEquals(2, count(device.copy(allowed = false), b, c))
        assertEquals(1, count(b.copy(sessions = listOf(report.copy(activity = "done"))), c))
        assertEquals(0, count(c.copy(sessions = emptyList())))
    }

    @Test fun conflictingIdentityCannotInflateOrHideOtherSources() {
        val other = device.copy(id = "b")
        assertEquals(1, count(other, device, device.copy(status = LanStatus.Revoked)))
        assertEquals(1, count(other, device.copy(id = " ")))
        val sessions = listOf(report, report.copy(activity = "idle"), report.copy(id = ""), report.copy(id = "valid"))
        assertEquals(2, count(other, device.copy(sessions = sessions)))
    }

    @Test fun exactCountDoesNotStopAtVisualBadgeLimit() {
        val full = device.copy(sessions = List(64) { report.copy(id = it.toString()) })
        assertEquals(128, count(full, full.copy(id = "b")))
    }
}
