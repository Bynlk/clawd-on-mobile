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
}
