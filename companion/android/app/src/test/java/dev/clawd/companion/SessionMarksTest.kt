package dev.clawd.companion

import org.junit.Assert.*
import org.junit.Test

class SessionMarksTest {
    private val a = SessionRow("bc", "a", "Studio", "Codex", "Atlas", "Review", 12, "done")
    private val b = a.copy(deviceId = "ab", updatedAtMillis = 5, activity = "running")
    private val urgent = b.copy(id = "other", activity = "attention", updatedAtMillis = 1)

    @Test fun marksUseOnlyExactSourceAndSession() {
        assertNotEquals(markKey(a), markKey(b))
        assertNotEquals(markKey(a), markKey(b.copy(id = "c")))
        assertEquals(markKey(a), markKey(a.copy(title = "Changed", device = "New", updatedAtMillis = 14)))
        assertTrue(markKey(a).matches(Regex("[a-f0-9]{64}:[a-f0-9]{64}")))
    }

    @Test fun favoritesOnlyIntersectCurrentAuthorizedSearchResults() {
        val marks = MarkSet(setOf(markKey(b)), setOf(markKey(a)))
        assertEquals(listOf(b), marks.ordered(listOf(a, b, urgent), true, SessionSort.Activity))
        assertTrue(marks.ordered(listOf(a), true, SessionSort.Status).isEmpty())
        assertTrue(marks.ordered(emptyList(), false, SessionSort.Activity).isEmpty())
        assertTrue(marks.ordered(matchingSessions(listOf(a, b, urgent), "Review", true), true,
            SessionSort.Status).isEmpty())
    }

    @Test fun pinsCannotHideAttentionAndDoNotBecomeFavorites() {
        val marks = MarkSet(pins = setOf(markKey(b)))
        for (sort in SessionSort.entries) {
            assertEquals(listOf(urgent, b, a), marks.ordered(listOf(a, urgent, b), false, sort))
            assertTrue(marks.ordered(listOf(a, urgent, b), true, sort).isEmpty())
        }
    }

    @Test fun activityMatchesDefaultAndStatusSortUsesTimeWithinEachBucket() {
        val stopped = a.copy(id = "s", activity = "interrupted")
        val older = b.copy(id = "old", updatedAtMillis = 0)
        val unknown = a.copy(id = "u", activity = null, updatedAtMillis = 100)
        val idle = a.copy(id = "i", activity = "idle")
        val rows = listOf(unknown, a, b, urgent, older, stopped, idle)
        assertEquals(matchingSessions(rows, ""), MarkSet().ordered(rows, false, SessionSort.Activity))
        assertEquals(listOf(urgent, stopped, b, older, a, idle, unknown),
            MarkSet().ordered(rows, false, SessionSort.Status))
    }

    @Test fun revocationClearsBothMarksOnlyForAffectedDevice() {
        val both = setOf(markKey(a), markKey(b))
        val retained = setOf(markKey(b))
        val after = MarkSet(both, both).withoutDevice(a.deviceId)
        assertEquals(MarkSet(retained, retained), after)
        assertEquals(after, after.withoutDevice(a.deviceId))
        assertEquals(listOf(b), after.ordered(listOf(a, b), true, SessionSort.Activity))
    }

    @Test fun temporaryConnectionLossIsNotAnExplicitRevocation() {
        val device = LanDevice("a", "Studio", "192.168.1.2")
        for (status in LanStatus.entries) {
            assertEquals(status == LanStatus.Online || status == LanStatus.Revoked,
                shouldClearMarks(device.copy(status = status, allowed = false)))
        }
        assertFalse(shouldClearMarks(device.copy(status = LanStatus.Online, allowed = true)))
    }
}
