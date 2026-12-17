package dev.clawd.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionBrowserTest {
    private val first = SessionRow("1", "a", "Desk", "Codex", "lib", "修复", 1)
    private val second = first.copy(id = "2", updatedAtMillis = 5, title = "Build")
    private val other = first.copy(deviceId = "b", agent = "Claude", project = "app")
    private val rows = listOf(first, second, other)

    @Test fun emptySourceNeverCreatesAnyGroupsOrRows() {
        assertTrue(matchingSessions(emptyList(), "").isEmpty())
        assertTrue(sessionGroups(emptyList()).isEmpty())
        assertTrue(matchingSessions(rows, "absent").isEmpty())
    }

    @Test fun searchMatchesEveryLevelAndKeepsNewestFirst() {
        assertEquals(listOf(second, first, other), matchingSessions(rows, " desk "))
        assertEquals(listOf(other), matchingSessions(rows, "CLAUDE"))
        assertEquals(listOf(second, first), matchingSessions(rows, "lib"))
        assertEquals(listOf(first, other), matchingSessions(rows, "修复"))
        assertEquals(listOf(second, first, other), matchingSessions(rows, " "))
    }

    @Test fun sameDeviceNameAndSessionIdStayInSeparateBranches() {
        val groups = sessionGroups(matchingSessions(rows, ""))
        assertEquals(listOf("a", "b"), groups.map { it.path.single() })
        val project = groups.first().children.single().children.single()
        assertEquals(listOf("a", "Codex", "lib"), project.path)
        assertEquals(listOf(second, first), project.rows)
        assertTrue(project.children.isEmpty())
        assertEquals(listOf(other), groups.last().rows)
    }

    @Test fun projectsAreScopedToAgentsEvenWhenNamesContainDelimiters() {
        val groups = sessionGroups(listOf(first, first.copy(agent = "x:y"),
            first.copy(project = "y:lib", agent = "x")))
        val paths = groups.single().children.map { it.children.single().path }
        assertEquals(3, paths.toSet().size)
    }

    @Test fun eventsMoveBetweenPriorityAndRecentWithoutCrossingDevices() {
        val alert = other.copy(activity = "attention")
        val stopped = first.copy(activity = "interrupted", updatedAtMillis = 2)
        val active = second.copy(activity = "running")
        val list = listOf(active, alert, stopped)
        assertEquals(listOf(stopped, alert, active), matchingSessions(list, ""))
        assertEquals(listOf(stopped, alert), matchingSessions(list, "", true))
        assertEquals(listOf(alert), matchingSessions(list, "claude", true))
        assertEquals(listOf("a", "b"), sessionGroups(matchingSessions(list, "")).map { it.path.single() })
        assertTrue(matchingSessions(list, "build", true).isEmpty())
        val next = listOf(active, alert, stopped.copy(activity = "done", updatedAtMillis = 6))
        assertEquals(listOf("b", "a"), sessionGroups(matchingSessions(next, "")).map { it.path.single() })
        assertEquals(listOf(alert), matchingSessions(next, "", true))
        assertTrue(matchingSessions(listOf(first, other.copy(activity = "unknown")), "", true).isEmpty())
    }

    @Test fun emptyStateDistinguishesPairingFromPermissionAndConnectivity() {
        val offline = LanDevice("a", "PC", "192.168.1.2", LanStatus.Offline)
        val connected = offline.copy(status = LanStatus.Online)
        assertEquals(R.string.browser_unpaired, emptySessionHint(emptyList()))
        assertEquals(R.string.browser_offline, emptySessionHint(listOf(offline)))
        assertEquals(R.string.browser_no_permission, emptySessionHint(listOf(connected)))
        assertEquals(R.string.browser_no_active, emptySessionHint(listOf(connected.copy(allowed = true))))
    }
}
