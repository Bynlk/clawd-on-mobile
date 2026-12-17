package dev.clawd.companion

import org.junit.Assert.*
import org.junit.Test

class SessionActivityFilterTest {
    private val a = SessionRow("same", "a", "Studio", "Codex", "Atlas", "Review", 10, "running")
    private val b = a.copy(deviceId = "b", activity = "attention", updatedAtMillis = 3)
    private val stopped = b.copy(id = "other", activity = "interrupted", updatedAtMillis = 7)

    @Test fun everyCodeBelongsToExactlyOneSpecificFilter() {
        val cases = listOf(
            "running" to ActivityFilter.Running, "done" to ActivityFilter.Done,
            "idle" to ActivityFilter.Idle, "attention" to ActivityFilter.Attention,
            "interrupted" to ActivityFilter.Interrupted, null to ActivityFilter.Unavailable,
            "" to ActivityFilter.Unavailable, "Running" to ActivityFilter.Unavailable,
            "approval" to ActivityFilter.Unavailable, "offline" to ActivityFilter.Unavailable,
        )
        for ((value, expected) in cases) {
            assertEquals(listOf(ActivityFilter.All, expected), ActivityFilter.entries.filter { it.matches(value) })
            val row = a.copy(activity = value)
            assertEquals(if (row.needsAttention) listOf(row) else emptyList<SessionRow>(),
                matchingSessions(listOf(row), "", true, expected))
        }
    }

    @Test fun attentionFavoritesAndSearchOnlyNarrowTheSelectedStatus() {
        val rows = listOf(a, b, stopped)
        assertEquals(listOf(stopped, b, a), matchingSessions(rows, ""))
        assertTrue(matchingSessions(rows, "Review", true, ActivityFilter.Running).isEmpty())
        assertTrue(matchingSessions(rows, "missing", false, ActivityFilter.Attention).isEmpty())
        val marks = MarkSet(favorites = setOf(markKey(b)), pins = setOf(markKey(a)))
        for (sort in SessionSort.entries) {
            val selected = matchingSessions(rows, " aTLAs ", true, ActivityFilter.Attention)
            assertSame(b, marks.ordered(selected, true, sort).single())
            val conflict = matchingSessions(rows, "", true, ActivityFilter.Interrupted)
            assertTrue(marks.ordered(conflict, true, sort).isEmpty())
        }
    }

    @Test fun everyGroupOrderUsesOnlyTheExactCurrentSource() {
        for (order in GroupOrder.entries) {
            val rows = matchingSessions(listOf(a, b), "review", activityFilter = ActivityFilter.Running)
            var group = sessionGroups(rows, order = order).single()
            repeat(2) { group = group.children.single() }
            assertSame(a, group.rows.single())
            assertTrue("a" in group.path)
            assertFalse("b" in group.path)
            val updated = matchingSessions(listOf(a.copy(activity = "idle"), b), "",
                activityFilter = ActivityFilter.Running)
            assertTrue(sessionGroups(updated, order = order).isEmpty())
        }
    }

    @Test fun unavailableNeverInfersStateFromChatTitleOrSharedReply() {
        val unknown = a.copy(activity = null, chat = "write", hasSharedReply = true, title = "attention")
        assertEquals(listOf(unknown), matchingSessions(listOf(unknown, b), "",
            activityFilter = ActivityFilter.Unavailable))
        assertTrue(matchingSessions(listOf(unknown), "attention", true).isEmpty())
        assertTrue(matchingSessions(listOf(unknown), "", activityFilter = ActivityFilter.Idle).isEmpty())
    }
}
